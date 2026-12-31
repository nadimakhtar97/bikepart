// Server-only, authenticated registration; no hosted trigger is exported.
// Does not enroll checkout or issue any stock/permission grant.
import { randomUUID,randomBytes,verify } from 'node:crypto'
import { Timestamp } from 'firebase-admin/firestore'
import { approvalActor,approvalNow,requireApprovalMember } from './approval-auth.mjs'
import { approvalError,approvalId } from './approval-policy.mjs'
import { readDeviceKey,requireAuthorityScope } from './primary-checkout-authority.mjs'
import { notificationBindingProofBytes,notificationHash,notificationTokenHash,validNotificationToken,
  parseNotificationBindingCommand } from './approval-notification-contract.mjs'
export { notificationBindingProofBytes } from './approval-notification-contract.mjs'

const CHALLENGE_TTL=300000
const BINDING_TTL=30*86400000
const RATE_WINDOW=300000
const RATE_MAX=20
const CLEANUP_DELAY=86400000
const uidPattern=uid=>typeof uid==='string'&&/^[A-Za-z0-9_-]{1,128}$/.test(uid)
function requireScope(options,live,scope){
  try{requireAuthorityScope(options.config,live,scope)}
  catch(error){approvalError(error?.message==='authority-session-changed'?'stale':'denied')}
}
function checkedBinding(binding,installationId){
  if(binding===undefined)return null
  if(binding.schemaVersion!==1||binding.installationId!==installationId||!approvalId(binding.bindingId)||
    !uidPattern(binding.uid)||!validNotificationToken(binding.token)||!Number.isSafeInteger(binding.expiresAt))
    approvalError('conflict')
  try{if(readDeviceKey(binding.publicKeySpki).installationId!==installationId)approvalError('conflict')}
  catch{approvalError('conflict')}
  return binding
}
function checkedClaim(claim){
  if(claim===undefined)return null
  if(claim.schemaVersion!==1||!notificationHash(claim.installationId)||!approvalId(claim.bindingId))approvalError('conflict')
  return claim
}
function tokenClaimRef(shop,hash){return shop.collection('approvalNotificationTokenClaims').doc(hash)}
function sameClaim(claim,binding){
  return claim?.installationId===binding.installationId&&claim.bindingId===binding.bindingId
}
function validSignature(challenge,saved,signature){
  try{
    const bytes=Buffer.from(signature,'base64url')
    if(bytes.length<1||bytes.length>72||bytes.toString('base64url')!==signature)return false
    const {installationId,publicKey}=readDeviceKey(saved.publicKeySpki)
    return installationId===challenge.installationId&&
      verify('sha256',notificationBindingProofBytes(challenge),{key:publicKey,dsaEncoding:'der'},bytes)
  }catch{return false}
}
function checkUnbind(binding,uid,tokenHash){
  if(!binding||binding.uid!==uid||notificationTokenHash(binding.token)!==tokenHash)approvalError('denied')
}

// A per-actor window bounds challenge issuance; the future cleanup policy
// must enable retention for cleanupAt before hosted activation.
export async function beginApprovalNotificationBinding(options,input){
  const request=parseNotificationBindingCommand('bindNotificationBegin',input)
  const {uid,shop}=await approvalActor(options),{installationId}=readDeviceKey(request.publicKeySpki)
  const deviceRef=shop.collection('approvalNotificationDevices').doc(installationId)
  const rateRef=shop.collection('approvalNotificationRates').doc(uid)
  const challengeRef=shop.collection('approvalNotificationChallenges').doc(randomUUID())
  return options.db.runTransaction(async tx=>{
    const now=approvalNow(options)
    const [live,member,device,rate]=await tx.getAll(shop.collection('sync').doc('live'),
      shop.collection('members').doc(uid),deviceRef,rateRef)
    requireScope(options,live.data(),request.scope)
    requireApprovalMember(member.data())
    const existing=checkedBinding(device.data(),installationId)
    if(request.operation==='unbind')checkUnbind(existing,uid,request.tokenHash)
    const previous=rate.data()
    const sameWindow=previous!==undefined&&Number.isSafeInteger(previous.windowAt)&&now>=previous.windowAt&&
      now-previous.windowAt<RATE_WINDOW
    const count=sameWindow?previous.count:0
    if(!Number.isSafeInteger(count)||count<0||count>=RATE_MAX)approvalError('conflict')
    const windowAt=sameWindow?previous.windowAt:now
    const challenge={challengeId:challengeRef.id,scope:request.scope,actorUid:uid,installationId,
      tokenHash:request.tokenHash,operation:request.operation,expectedBindingId:existing?.bindingId??null,
      nonce:randomBytes(32).toString('hex'),expiresAt:now+CHALLENGE_TTL}
    tx.set(rateRef,{schemaVersion:1,windowAt,count:count+1,cleanupAt:Timestamp.fromMillis(windowAt+RATE_WINDOW+CLEANUP_DELAY)})
    tx.create(challengeRef,{schemaVersion:1,challenge,publicKeySpki:request.publicKeySpki,state:'pending',
      cleanupAt:Timestamp.fromMillis(challenge.expiresAt+CLEANUP_DELAY)})
    return challenge
  })
}

/** Exact current binding CAS plus unique token claim. Signing with the same
 * phone key permits a newly authenticated account on that phone to rebind.
 * A replay/unregister from the older account cannot remove the new binding. */
export async function finishApprovalNotificationBinding(options,input){
  const request=parseNotificationBindingCommand('bindNotificationFinish',input)
  const {uid,shop}=await approvalActor(options),challengeRef=shop.collection('approvalNotificationChallenges').doc(request.challengeId)
  return options.db.runTransaction(async tx=>{
    const now=approvalNow(options)
    const [live,member,snapshot]=await tx.getAll(shop.collection('sync').doc('live'),shop.collection('members').doc(uid),challengeRef)
    requireScope(options,live.data(),request.scope)
    requireApprovalMember(member.data())
    const saved=snapshot.data(),challenge=saved?.challenge
    if(saved?.schemaVersion!==1||!['pending','consumed'].includes(saved.state)||challenge?.actorUid!==uid||
      challenge.challengeId!==request.challengeId||challenge.expiresAt<=now||challenge.tokenHash!==notificationTokenHash(request.token)||
      !validSignature(challenge,saved,request.signature))approvalError('denied')
    if(!notificationBindingProofBytes(challenge).equals(notificationBindingProofBytes({...challenge,scope:request.scope})))
      approvalError('stale')
    const deviceRef=shop.collection('approvalNotificationDevices').doc(challenge.installationId)
    const claimRef=tokenClaimRef(shop,challenge.tokenHash)
    const [device,claimSnapshot]=await tx.getAll(deviceRef,claimRef)
    const current=checkedBinding(device.data(),challenge.installationId),claim=checkedClaim(claimSnapshot.data())
    if(saved.state==='consumed'){
      if(challenge.operation==='bind'){
        if(!current||current.uid!==uid||current.bindingId!==saved.result?.bindingId||
          current.token!==request.token||!sameClaim(claim,current))approvalError('stale')
      }else if(current||saved.result?.bindingId!==null)approvalError('stale')
      return saved.result
    }
    if((current?.bindingId??null)!==challenge.expectedBindingId)approvalError('stale')
    if(challenge.operation==='unbind'){
      checkUnbind(current,uid,challenge.tokenHash)
      if(claim&&!sameClaim(claim,current))approvalError('conflict')
      const result={installationId:challenge.installationId,bindingId:null,expiresAt:null}
      tx.delete(deviceRef)
      if(claim)tx.delete(claimRef)
      tx.update(challengeRef,{state:'consumed',result})
      return result
    }
    // A live claim owned by another device cannot be copied or reassigned.
    // An expired/orphan claim can be replaced after verifying its current doc.
    if(claim&&claim.installationId!==challenge.installationId){
      const other=checkedBinding((await tx.get(shop.collection('approvalNotificationDevices').doc(claim.installationId))).data(),claim.installationId)
      if(other&&sameClaim(claim,other)&&other.token===request.token&&other.expiresAt>now)approvalError('conflict')
    }
    let oldClaimRef,oldClaim
    if(current&&current.token!==request.token){
      oldClaimRef=tokenClaimRef(shop,notificationTokenHash(current.token))
      oldClaim=checkedClaim((await tx.get(oldClaimRef)).data())
    }
    const result={installationId:challenge.installationId,bindingId:randomUUID(),expiresAt:now+BINDING_TTL}
    const binding={schemaVersion:1,...result,publicKeySpki:saved.publicKeySpki,uid,token:request.token,
      datasetId:request.scope.datasetId,liveEpoch:request.scope.liveEpoch,updatedAt:now}
    if(oldClaimRef&&sameClaim(oldClaim,current))tx.delete(oldClaimRef)
    tx.set(deviceRef,binding)
    tx.set(claimRef,{schemaVersion:1,installationId:result.installationId,bindingId:result.bindingId,expiresAt:result.expiresAt})
    tx.update(challengeRef,{state:'consumed',result})
    return result
  })
}
