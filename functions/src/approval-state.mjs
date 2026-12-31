// Pure transitions for transaction storage in the next phase. Returning a record
// does not grant access or execute a domain operation. Callers persist via CAS.
import { createHash } from 'node:crypto'
import { activeApprovalMember,approvalError,approvalText,exactApprovalShape,mayReviewApproval,mayReadOwnApproval,parseApprovalCreate,parseShopGrant,policyFor } from './approval-policy.mjs'

function checkedTime(now){
  if(!Number.isSafeInteger(now)||now<0)approvalError('invalid')
  return now
}
function requestFrom(record){
  return {requestId:record.requestId,type:record.type,policyVersion:record.policyVersion,
    scope:record.scope,target:record.target,reason:record.reason}
}
function pending(record,expectedRevision,now,{allowExpired=false}={}){
  checkedTime(now)
  policyFor(record.type,record.policyVersion)
  if(record.schemaVersion!==1||record.status!=='PENDING'||!Number.isSafeInteger(expectedRevision)||
    expectedRevision<1||record.revision!==expectedRevision||!Number.isSafeInteger(record.expiresAt)||
    !Number.isSafeInteger(record.createdAt)||now<record.createdAt)approvalError('conflict')
  if(!allowExpired&&now>=record.expiresAt)approvalError('expired')
}
function finish(record,status,now,decision=null,effect={state:'NOT_STARTED'}){
  return {...record,status,revision:record.revision+1,updatedAt:now,decision,effect}
}

export function createApproval(input,context){
  const request=parseApprovalCreate(input),policy=policyFor(request.type,request.policyVersion)
  const now=checkedTime(context.now)
  policy.requireCurrent(request,context,context.actorUid,context.actorMember,{requireProof:true})
  const expiresAt=checkedTime(now+policy.expiresAfterMs)
  return {schemaVersion:1,...request,requesterUid:context.actorUid,status:'PENDING',
    revision:1,createdAt:now,updatedAt:now,expiresAt,decision:null,effect:{state:'NOT_STARTED'}}
}

/** A retried create must be the exact same normalized request and verified actor. */
export function assertSameApprovalRequest(existing,input,uid){
  if(existing?.schemaVersion!==1||existing.requesterUid!==uid||
    JSON.stringify(parseApprovalCreate(requestFrom(existing)))!==JSON.stringify(parseApprovalCreate(input)))
    approvalError('conflict')
  return existing
}
/** Subject-level key independent of request ID. Store owns exclusive pending index. */
export function approvalConflictKey(record){
  const policy=policyFor(record.type,record.policyVersion),s=record.scope
  return createHash('sha256').update(JSON.stringify(['bikepart-approval-conflict-v1',record.type,
    s.projectId,s.shopId,s.datasetId,s.liveEpoch,s.checkoutFence,policy.subject(record.target)])).digest('hex')
}

export function decideApproval(record,command,context){
  const grantRequired=record.type==='SHOP_ACCESS'&&command.decision==='APPROVED'
  if(!exactApprovalShape(command,grantRequired?['expectedRevision','decision','reason','grant']:['expectedRevision','decision','reason'])||
    !['APPROVED','REJECTED'].includes(command.decision))approvalError('invalid')
  const grant=grantRequired?parseShopGrant(command.grant):null
  const reason=approvalText(command.reason,500)
  pending(record,command.expectedRevision,context.now)
  if(!mayReviewApproval(record,context.actorUid,context.actorMember))approvalError('denied')
  const policy=policyFor(record.type,record.policyVersion)
  policy.requireCurrent(requestFrom(record),context,record.requesterUid,context.requesterMember,{requireProof:false})
  return finish(record,command.decision,context.now,{byUid:context.actorUid,at:context.now,reason,...(grant?{grant}:{})},
    {state:command.decision==='APPROVED'?'EXECUTION_PENDING':'NOT_STARTED'})
}
export function cancelApproval(record,expectedRevision,context){
  pending(record,expectedRevision,context.now)
  if(!mayReadOwnApproval(record,context.actorUid,context.actorMember,context.actorEmail,context.actorEmailVerified))approvalError('denied')
  return finish(record,'CANCELLED',context.now)
}
/** Server clock determines expiry; the cleanup job must compare current revision. */
export function expireApproval(record,now){
  pending(record,record.revision,now,{allowExpired:true})
  if(now<record.expiresAt)approvalError('conflict')
  return finish(record,'EXPIRED',now)
}
/** Internal transition only, after trusted service detects a stale scope/grant. */
export function invalidateApproval(record,expectedRevision,now){
  pending(record,expectedRevision,now)
  return finish(record,'INVALIDATED',now)
}
