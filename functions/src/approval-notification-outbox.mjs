// Server-only delivery worker, intentionally not wired to deployed triggers.
// The caller supplies a trusted fixed runtime and messaging adapter. Every
// push is an opaque, expiring hint; detail and authorization remain in the inbox.
import { randomUUID } from 'node:crypto'
import { FieldPath } from 'firebase-admin/firestore'
import { approvalNow,requireStoredApproval } from './approval-auth.mjs'
import { activeApprovalMember,approvalError,approvalId,mayReviewApproval } from './approval-policy.mjs'
import { readDeviceKey,requireAuthorityScope } from './primary-checkout-authority.mjs'
import { notificationTokenHash } from './approval-notification-contract.mjs'

const PAGE_SIZE=25
const LEASE_MS=120000
const WAIT_MS=900000
const HINT_TTL_MS=300000
const MAX_ATTEMPTS=5
const RESULT_LIFETIME_MS=86400000
const identifier=value=>typeof value==='string'&&/^[A-Za-z0-9_-]{1,128}$/.test(value)
const installation=value=>typeof value==='string'&&/^[a-f0-9]{64}$/.test(value)
const timestamp=value=>Number.isSafeInteger(value)&&value>=0
const terminalStates=new Set(['DISPATCHED','EXPIRED','SUPERSEDED','FAILED'])
const invalidToken='messaging/registration-token-not-registered'

function parseEventId(eventId){
  if(typeof eventId!=='string'||eventId.length>55)approvalError('invalid')
  const match=/^(.{36})-([1-9][0-9]*)$/.exec(eventId)
  if(!match||!approvalId(match[1])||!Number.isSafeInteger(Number(match[2])))approvalError('invalid')
  return {requestId:match[1],revision:Number(match[2])}
}
// Notification identity is independently registered by a future authenticated
// binding endpoint. It must not require Checkout permission: a user seeking
// a permission may not have it yet. No client is allowed to write this record.
function validBinding(binding,id,record,now){
  if(!(binding?.schemaVersion===1&&binding.installationId===id&&installation(id)&&identifier(binding.uid)&&
    typeof binding.token==='string'&&/^[!-~]{1,2048}$/.test(binding.token)&&approvalId(binding.bindingId)&&
    binding.datasetId===record.scope.datasetId&&binding.liveEpoch===record.scope.liveEpoch&&
    timestamp(binding.updatedAt)&&binding.updatedAt<=now&&timestamp(binding.expiresAt)&&now<binding.expiresAt))return false
  try{return readDeviceKey(binding.publicKeySpki).installationId===id}catch{return false}
}
function eligible(record,binding,member){
  return record.status==='PENDING'?mayReviewApproval(record,binding.uid,member):
    binding.uid===record.requesterUid&&activeApprovalMember(member)
}
function stateFields(event,patch){
  return {...event,leaseId:null,leaseUntil:0,...patch}
}

// Claim one bounded page in a transaction. Current role, bound device,
// scope and request revision are checked at claim time, not at event creation.
// A revocation racing an already in-flight push cannot be recalled: it has
// no sensitive details and cannot authorize anything.
async function claimPage(options,shop,ref,id,leaseId){
  return options.db.runTransaction(async tx=>{
    const now=approvalNow(options),snapshot=await tx.get(ref),event=snapshot.data()
    if(!event||terminalStates.has(event.deliveryState))return null
    if(event.schemaVersion!==1||event.requestId!==id.requestId||event.revision!==id.revision||
      !timestamp(event.createdAt)||!['PENDING','SENDING'].includes(event.deliveryState))approvalError('invalid')
    if((event.nextAttemptAt??0)>now||(event.deliveryState==='SENDING'&&event.leaseUntil>now))return null
    const [request,live]=await tx.getAll(shop.collection('approvals').doc(id.requestId),shop.collection('sync').doc('live'))
    const record=requireStoredApproval(request.data(),options.config,id.requestId)
    const end=record.status==='PENDING'?record.expiresAt:event.createdAt+RESULT_LIFETIME_MS
    const stop=deliveryState=>{tx.set(ref,stateFields(event,{deliveryState,nextAttemptAt:0}));return null}
    if(record.revision!==event.revision||record.status!==event.status||record.type!==event.type||
      record.requesterUid!==event.requesterUid||event.audience!==(record.status==='PENDING'?'reviewers':'requester'))
      return stop('SUPERSEDED')
    try{requireAuthorityScope(options.config,live.data(),record.scope)}catch{return stop('SUPERSEDED')}
    if(now>=end)return stop('EXPIRED')
    const attempts=event.pageAttempts??0
    if(attempts>=MAX_ATTEMPTS)return stop('FAILED')
    let query=shop.collection('approvalNotificationDevices').orderBy(FieldPath.documentId()).limit(PAGE_SIZE)
    if(event.cursor!=null)query=query.startAfter(event.cursor)
    const page=await tx.get(query)
    const candidates=page.docs.filter(s=>validBinding(s.data(),s.id,record,now))
    const refs=new Map()
    for(const snap of candidates){
      const candidate=shop.collection('members').doc(snap.data().uid)
      refs.set(candidate.path,candidate)
    }
    const reads=refs.size?await tx.getAll(...refs.values()):[]
    const byPath=new Map(reads.map(s=>[s.ref.path,s.data()]))
    const targets=candidates.filter(s=>{
      const b=s.data()
      return eligible(record,b,byPath.get(shop.collection('members').doc(b.uid).path))
    }).map(s=>({ref:s.ref,binding:s.data()}))
    const next=stateFields(event,{deliveryState:'SENDING',leaseId,leaseUntil:now+LEASE_MS,nextAttemptAt:now+LEASE_MS,pageAttempts:attempts+1})
    tx.set(ref,next)
    return {targets,last:page.docs.at(-1)?.id??null,more:page.size===PAGE_SIZE,end}
  })
}

// Commit delivery bookkeeping only for this still-owned lease. A rejected old
// token may have rotated after the claim; compare the binding before pruning.
// Transient failure retries the same bounded page, so duplicate hints are
// possible after lost responses. They never carry permissions or decisions.
async function finishPage(options,ref,leaseId,claim,responses){
  return options.db.runTransaction(async tx=>{
    const now=approvalNow(options),event=(await tx.get(ref)).data()
    if(event?.deliveryState!=='SENDING'||event.leaseId!==leaseId)return
    const failed=responses==null||responses.length!==claim.targets.length
    let sent=0,retry=failed
    const prune=[]
    if(!failed){
      for(let i=0;i<responses.length;i++){
        const response=responses[i],target=claim.targets[i]
        if(response?.success===true)sent++
        else if(response?.error?.code===invalidToken)prune.push(target)
        else retry=true
      }
    }
    const current=prune.length?await tx.getAll(...prune.map(target=>target.ref)):[]
    const claims=prune.length?await tx.getAll(...prune.map(target=>
      target.ref.parent.parent.collection('approvalNotificationTokenClaims').doc(notificationTokenHash(target.binding.token)))):[]
    for(let i=0;i<prune.length;i++){
      const old=prune[i].binding,latest=current[i].data()
      if(latest?.bindingId===old.bindingId&&latest.token===old.token&&latest.uid===old.uid&&latest.updatedAt===old.updatedAt){
        tx.delete(prune[i].ref)
        const claim=claims[i].data()
        if(claim?.installationId===old.installationId&&claim.bindingId===old.bindingId)tx.delete(claims[i].ref)
      }
    }
    const accepted=(event.acceptedCount??0)+sent
    let patch
    if(now>=claim.end)patch={deliveryState:'EXPIRED',nextAttemptAt:0,acceptedCount:accepted}
    else if(retry){
      patch={deliveryState:event.pageAttempts>=MAX_ATTEMPTS?'FAILED':'PENDING',
        nextAttemptAt:now+Math.min(WAIT_MS,30000*2**(event.pageAttempts-1)),acceptedCount:accepted}
    }else if(claim.more){
      patch={deliveryState:'PENDING',cursor:claim.last,nextAttemptAt:now,pageAttempts:0,acceptedCount:accepted}
    }else if(accepted>0){
      patch={deliveryState:'DISPATCHED',nextAttemptAt:0,pageAttempts:0,acceptedCount:accepted}
    }else{
      // No eligible token is not a lost request. Re-scan on a bounded cadence,
      // since membership and registration may change while a request is open.
      patch={deliveryState:'PENDING',cursor:null,nextAttemptAt:Math.min(claim.end,now+WAIT_MS),pageAttempts:0,acceptedCount:0}
    }
    tx.set(ref,stateFields(event,patch))
  })
}

/** Process one page of at most 25 bindings; never send inside Firestore retry.
 * No exported trigger or hosted messaging call is installed by this module.
 * Future scheduling must respect nextAttemptAt and the lease/expiry fields.
 */
export async function dispatchApprovalNotificationPage(options,eventId){
  const id=parseEventId(eventId),config=options.config
  if(!identifier(config?.projectId)||!identifier(config?.shopId)||typeof options.messaging?.sendEach!=='function')approvalError('invalid')
  const shop=options.db.doc('shops/'+config.shopId)
  const ref=shop.collection('approvalNotificationOutbox').doc(eventId),leaseId=randomUUID()
  const claim=await claimPage(options,shop,ref,id,leaseId)
  if(!claim)return
  let responses=[]
  if(claim.targets.length){
    try{
      const result=await options.messaging.sendEach(claim.targets.map(({binding})=>({
        token:binding.token,data:{type:'APPROVAL_HUB_CHANGED',eventId,bindingId:binding.bindingId},
        android:{priority:'high',ttl:HINT_TTL_MS}
      })))
      responses=result.responses
    }catch{responses=null}
  }
  await finishPage(options,ref,leaseId,claim,responses)
}

/** A scheduler may scan only due records, including abandoned expired leases.
 * The page limit bounds one scheduler request; each delivery claim rechecks
 * the exact event. No scheduler or deployed trigger is installed here.
 */
export async function listDueApprovalNotificationIds(options){
  const config=options.config
  if(!identifier(config?.projectId)||!identifier(config?.shopId))approvalError('invalid')
  const now=approvalNow(options)
  const page=await options.db.doc('shops/'+config.shopId).collection('approvalNotificationOutbox')
    .where('deliveryState','in',['PENDING','SENDING']).where('nextAttemptAt','<=',now)
    .orderBy('nextAttemptAt').orderBy(FieldPath.documentId()).limit(20).get()
  return page.docs.map(snapshot=>{parseEventId(snapshot.id);return snapshot.id})
}

/** At most 20 due events and one leased page per event per scheduler wake.
 * A bad event does not starve unrelated due work; provider failures remain
 * represented by the durable retry/expiry state. No IDs in returned metrics. */
export async function dispatchDueApprovalNotifications(options){
  const due=await listDueApprovalNotificationIds(options)
  let failed=0
  for(const id of due){
    try{await dispatchApprovalNotificationPage(options,id)}catch{failed++}
  }
  return {attempted:due.length,failed}
}
