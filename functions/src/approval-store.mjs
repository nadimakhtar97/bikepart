import { createHash } from 'node:crypto'
import { approvalActor,approvalNow,approvalRef,requireApprovalMember,requireStoredApproval } from './approval-auth.mjs'
import { approvalError,mayReviewApproval,mayReadOwnApproval,verifiedPendingApplicant,parseApprovalScope,applicantApprovalView } from './approval-policy.mjs'
import { parseApprovalCommand } from './approval-command.mjs'
import { approvalConflictKey,assertSameApprovalRequest,cancelApproval,createApproval,decideApproval,expireApproval,invalidateApproval } from './approval-state.mjs'
import { verifyApprovalCreateProof } from './approval-device-proof.mjs'
import { requireAuthorityScope,requireCheckoutMember } from './primary-checkout-authority.mjs'
import { applyApprovedEffect } from './approval-effect.mjs'
import {permissionChangeTarget} from './approval-permission-change-policy.mjs'

function lockRef(shop,record){return shop.collection('approvalConflictKeys').doc(approvalConflictKey(record))}
function exactLock(lock,record){
  if(lock?.schemaVersion!==1||lock.requestId!==record.requestId||lock.revision!==record.revision)approvalError('conflict')
}
function eventRef(shop,collection,record){return shop.collection(collection).doc(record.requestId+'-'+record.revision)}
// Record the exact terminal command even when a stale or expired attempt
// produces a non-decision state. The same authorized actor can recover it
// after response loss; another actor or changed command cannot.
function receipt(action,uid,command){
  return {action,actorUid:uid,digest:createHash('sha256').update(JSON.stringify(command)).digest('hex')}
}
function matchesReceipt(record,expected){
  const actual=record.lastCommand
  return actual?.action===expected.action&&actual.actorUid===expected.actorUid&&actual.digest===expected.digest
}


// Event and delivery intent exist iff the corresponding state commits. No
// notification dispatch, token lookup or external network inside a transaction.
function writeEvent(tx,shop,record,actorUid){
  tx.create(eventRef(shop,'approvalEvents',record),{
    schemaVersion:1,requestId:record.requestId,revision:record.revision,type:record.type,
    status:record.status,actorUid,at:record.updatedAt,effectState:record.effect.state
  })
  tx.create(eventRef(shop,'approvalNotificationOutbox',record),{
    schemaVersion:1,requestId:record.requestId,revision:record.revision,type:record.type,
    status:record.status,requesterUid:record.requesterUid,audience:record.status==='PENDING'?'reviewers':'requester',
    createdAt:record.updatedAt,deliveryState:'PENDING',nextAttemptAt:record.updatedAt,
    pageAttempts:0,cursor:null,acceptedCount:0,leaseId:null,leaseUntil:0
  })
}
function writeTransition(tx,shop,ref,lock,next,actorUid){
  tx.set(ref,next)
  if(next.status==='APPROVED'&&next.effect.state==='EXECUTION_PENDING')
    tx.set(lock,{schemaVersion:1,requestId:next.requestId,revision:next.revision})
  else tx.delete(lock)
  writeEvent(tx,shop,next,actorUid)
}
function writeCreate(tx,shop,ref,lock,record){
  tx.create(ref,record)
  tx.set(lock,{schemaVersion:1,requestId:record.requestId,revision:record.revision})
  writeEvent(tx,shop,record,record.requesterUid)
}
function requestScope(options,request){
  if(request.scope.projectId!==options.config.projectId||request.scope.shopId!==options.config.shopId)approvalError('denied')
}
function readContext(tx,shop,request,actor,requester){
  const base=[shop.collection('members').doc(actor),shop.collection('members').doc(requester),shop.collection('sync').doc('live')]
  return tx.getAll(...base,...(['SHOP_ACCESS','PERMISSION_CHANGE'].includes(request.type)?[]:[shop.collection('checkoutInstallations').doc(request.target.installationId),shop.collection('checkoutAuthority').doc('current')]))
}
function contextFrom(options,actor,reads,identity={}){
  const [member,requester,live,enrollment,authority]=reads
  return {actorUid:actor,actorMember:member.data(),requesterMember:requester.data(),
    live:live.data(),enrollment:enrollment?.data(),authority:authority?.data(),actorEmail:identity.email,actorEmailVerified:identity.emailVerified,
    config:options.config,now:approvalNow(options),allowRevisionlessTransition:options.allowRevisionlessTransition===true}
}

/** Submit only a real authenticated, signed enrollment request. Exact retry
 * returns the existing record; a second pending request for the same subject
 * cannot replace it. A previously expired pending lock can be retired atomically.
 */
export async function submitApproval(options,command){
  command=parseApprovalCommand('create',command)
  const request=command.request,{uid,shop}=await approvalActor(options)
  requestScope(options,request)
  const ref=approvalRef(shop,request.requestId)
  return options.db.runTransaction(async tx=>{
    const reads=await readContext(tx,shop,request,uid,uid)
    const context=contextFrom(options,uid,reads)
    requireApprovalMember(context.actorMember)
    if(!verifyApprovalCreateProof(request,uid,context.enrollment,command.signature))approvalError('denied')
    context.deviceProofVerified=true
    const existing=(await tx.get(ref)).data()
    if(existing){
      try{requireAuthorityScope(options.config,context.live,request.scope);requireCheckoutMember(context.actorMember)}
      catch{approvalError('denied')}
      return assertSameApprovalRequest(requireStoredApproval(existing,options.config,request.requestId),request,uid)
    }
    return createPendingRecord(tx,shop,ref,request,context)
  })
}

// Reuse the same exclusive pending key, expiry and audit/outbox semantics for
// signed devices and pending onboarding. All reads precede writes.
async function createPendingRecord(tx,shop,ref,request,context){
    const record=createApproval(request,context),lock=lockRef(shop,record),priorLock=(await tx.get(lock)).data()
    let priorRef,prior,expired
    if(priorLock){
      priorRef=approvalRef(shop,priorLock.requestId)
      prior=requireStoredApproval((await tx.get(priorRef)).data(),context.config,priorLock.requestId)
      exactLock(priorLock,prior)
      if(approvalConflictKey(prior)!==approvalConflictKey(record)||prior.status!=='PENDING'||context.now<prior.expiresAt)
        approvalError('conflict')
      expired=expireApproval(prior,context.now)
    }
    if(expired){tx.set(priorRef,expired);writeEvent(tx,shop,expired,null)}
    writeCreate(tx,shop,ref,lock,record)
    return record
}

/** Pending applicant never supplies scope, actor, role or grant. The trusted
 * shop/active marker and verified current identity are resolved in a single
 * transaction; there is no read grant for private workspace data. */
export async function submitShopAccessApproval(options,command){
  command=parseApprovalCommand('createShopAccess',command)
  const actor=await approvalActor(options),{uid,shop}=actor,ref=approvalRef(shop,command.requestId)
  return options.db.runTransaction(async tx=>{
    const [shopDoc,member,live,existing]=await tx.getAll(shop,shop.collection('members').doc(uid),shop.collection('sync').doc('live'),ref)
    if(!shopDoc.exists)approvalError('denied')
    if(existing.exists){
      const record=requireStoredApproval(existing.data(),options.config,command.requestId)
      if(!mayReadOwnApproval(record,uid,member.data(),actor.email,actor.emailVerified))approvalError('denied')
      if(record.type!=='SHOP_ACCESS'||record.reason!==command.reason)approvalError('conflict')
      return applicantApprovalView(record)
    }
    if(!verifiedPendingApplicant(member.data(),actor.email,actor.emailVerified))approvalError('denied')
    const marker=live.data(),scope=parseApprovalScope({projectId:options.config.projectId,shopId:options.config.shopId,
      datasetId:marker?.datasetId,liveEpoch:marker?.epoch,checkoutFence:marker?.checkoutFence??0})
    const request={requestId:command.requestId,type:'SHOP_ACCESS',policyVersion:1,scope,target:{applicantUid:uid},reason:command.reason}
    const context={actorUid:uid,actorMember:member.data(),requesterMember:member.data(),actorEmail:actor.email,actorEmailVerified:actor.emailVerified,
      live:marker,config:options.config,now:approvalNow(options)}
    return applicantApprovalView(await createPendingRecord(tx,shop,ref,request,context))
  })
}

/** Only the authenticated active member may request their own missing grants.
 * Current role, grant revision and explicit permissions are read server-side.
 * The requester cannot nominate an actor, subject, grant snapshot or scope. */
export async function submitPermissionChangeApproval(options,command){
  command=parseApprovalCommand('createPermissionChange',command)
  const actor=await approvalActor(options),{uid,shop}=actor,ref=approvalRef(shop,command.requestId)
  return options.db.runTransaction(async tx=>{
    const [member,live,existing]=await tx.getAll(shop.collection('members').doc(uid),shop.collection('sync').doc('live'),ref)
    const current=member.data(),marker=live.data()
    if(existing.exists){
      const record=requireStoredApproval(existing.data(),options.config,command.requestId)
      if(!mayReadOwnApproval(record,uid,current,actor.email,actor.emailVerified))approvalError('denied')
      if(record.type!=='PERMISSION_CHANGE'||record.reason!==command.reason||
        JSON.stringify(record.target.permissionIds)!==JSON.stringify(command.permissionIds))approvalError('conflict')
      try{requireAuthorityScope(options.config,marker,record.scope)}catch{approvalError('stale')}
      return record
    }
    const allowRevisionlessTransition=options.allowRevisionlessTransition===true
    const target=permissionChangeTarget(current,uid,command.permissionIds,allowRevisionlessTransition)
    const scope=parseApprovalScope({projectId:options.config.projectId,shopId:options.config.shopId,
      datasetId:marker?.datasetId,liveEpoch:marker?.epoch,checkoutFence:marker?.checkoutFence??0})
    const request={requestId:command.requestId,type:'PERMISSION_CHANGE',policyVersion:1,scope,target,reason:command.reason}
    const context={actorUid:uid,actorMember:current,requesterMember:current,live:marker,config:options.config,
      now:approvalNow(options),allowRevisionlessTransition}
    return createPendingRecord(tx,shop,ref,request,context)
  })
}

/** One current authorized reviewer wins. Idempotent retry is only the same
 * decision, revision, reviewer and normalized reason. Primary selection is
 * prepared atomically while activation remains independently verified.
 */
export async function reviewApproval(options,command){
  command=parseApprovalCommand('decision',command)
  const reason=command.reason,{uid,shop}=await approvalActor(options),ref=approvalRef(shop,command.requestId),attempt=receipt('decision',uid,command)
  return options.db.runTransaction(async tx=>{
    const record=requireStoredApproval((await tx.get(ref)).data(),options.config,command.requestId)
    const reads=await readContext(tx,shop,record,uid,record.requesterUid),context=contextFrom(options,uid,reads)
    if(!mayReviewApproval(record,uid,context.actorMember))approvalError('denied')
    if(record.status!=='PENDING'){
      if(matchesReceipt(record,attempt))return record
      approvalError('conflict')
    }
    if(record.revision!==command.expectedRevision)approvalError('conflict')
    const lock=lockRef(shop,record)
    exactLock((await tx.get(lock)).data(),record)
    let next
    if(context.now>=record.expiresAt)next=expireApproval(record,context.now)
    else{
      try{
        if(record.type==='SHOP_ACCESS'){
          // Recheck the actual applicant's current verified Auth record; no
          // caller-supplied email or approval grant can impersonate them.
          let applicant
          try{applicant=await options.auth.getUser(record.requesterUid)}catch(error){if(error?.code==='auth/user-not-found')approvalError('denied');throw error}
          if(!(await tx.get(shop)).exists)approvalError('denied')
          if(applicant.disabled||!verifiedPendingApplicant(context.requesterMember,applicant.email,applicant.emailVerified))approvalError('denied')
          context.trustedApplicantEvidence={uid:record.requesterUid,email:applicant.email,emailVerified:applicant.emailVerified,disabled:applicant.disabled}
        }
        next=decideApproval(record,{expectedRevision:command.expectedRevision,decision:command.decision,reason,...(Object.hasOwn(command,'grant')?{grant:command.grant}:{})},context)
      }
      catch(error){
        if(!['approval-stale','approval-denied'].includes(error?.message))throw error
        // The approver was already checked; a changed requester/scope/authority
        // cannot authorize execution, and needs a durable explanation.
        next={...invalidateApproval(record,command.expectedRevision,context.now),
          invalidatedReason:error.message==='approval-stale'?'scope-or-authority-changed':'requester-or-enrollment-revoked'}
      }
    }
    if(next.status==='APPROVED')next=await applyApprovedEffect(tx,shop,options.config,next,uid,context)
    next={...next,lastCommand:attempt}
    writeTransition(tx,shop,ref,lock,next,uid)
    return next
  })
}

export async function withdrawApproval(options,command){
  command=parseApprovalCommand('cancel',command)
  const actor=await approvalActor(options),{uid,shop}=actor,ref=approvalRef(shop,command.requestId),attempt=receipt('cancel',uid,command)
  return options.db.runTransaction(async tx=>{
    const [snapshot,member]=await tx.getAll(ref,shop.collection('members').doc(uid))
    const record=requireStoredApproval(snapshot.data(),options.config,command.requestId),actorMember=member.data(),now=approvalNow(options)
    if(!mayReadOwnApproval(record,uid,actorMember,actor.email,actor.emailVerified))approvalError('denied')
    if(record.status!=='PENDING'&&matchesReceipt(record,attempt))return actorMember.active===false?applicantApprovalView(record):record
    if(record.status!=='PENDING'||record.revision!==command.expectedRevision)approvalError('conflict')
    const lock=lockRef(shop,record)
    exactLock((await tx.get(lock)).data(),record)
    const next={...(now>=record.expiresAt?expireApproval(record,now):cancelApproval(record,command.expectedRevision,{actorUid:uid,actorMember,actorEmail:actor.email,actorEmailVerified:actor.emailVerified,now})),lastCommand:attempt}
    writeTransition(tx,shop,ref,lock,next,uid)
    return actorMember.active===false?applicantApprovalView(next):next
  })
}

/** Internal, authenticated cleanup helper (not a callable). Time is always
 * server-owned, even if no scheduled expiry job has run. */
export async function expirePendingApproval(options,command){
  command=parseApprovalCommand('cancel',command)
  const actor=await approvalActor(options),{uid,shop}=actor,ref=approvalRef(shop,command.requestId)
  return options.db.runTransaction(async tx=>{
    const [snapshot,member]=await tx.getAll(ref,shop.collection('members').doc(uid))
    const record=requireStoredApproval(snapshot.data(),options.config,command.requestId),actorMember=member.data()
    if(!mayReadOwnApproval(record,uid,actorMember,actor.email,actor.emailVerified)&&!mayReviewApproval(record,uid,actorMember))approvalError('denied')
    if(record.status==='EXPIRED'&&record.revision===command.expectedRevision+1)return actorMember.active===false?applicantApprovalView(record):record
    if(record.status!=='PENDING'||record.revision!==command.expectedRevision)approvalError('conflict')
    const lock=lockRef(shop,record)
    exactLock((await tx.get(lock)).data(),record)
    const next=expireApproval(record,approvalNow(options))
    writeTransition(tx,shop,ref,lock,next,null)
    return actorMember.active===false?applicantApprovalView(next):next
  })
}
