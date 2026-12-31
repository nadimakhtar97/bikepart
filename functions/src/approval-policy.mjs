// Pure server-owned policies. No Firebase entrypoint or client-supplied routing.
// New types need an explicit versioned validator, reviewer and domain adapter.
import { uuid } from './validate.mjs'
import { readDeviceKey,requireAuthorityScope,requireCheckoutMember } from './primary-checkout-authority.mjs'
import {parseReplacementTarget,requireReplacementContext} from './approval-primary-replacement-policy.mjs'
import {parsePermissionChangeTarget,requirePermissionChangeContext,parsePermissionIds} from './approval-permission-change-policy.mjs'
import {mayGrantPermission} from './permission-registry.mjs'

export const approvalId=value=>typeof value==='string'&&uuid(value)
const identifier=value=>typeof value==='string'&&/^[A-Za-z0-9_-]{1,128}$/.test(value)
const hashHex=value=>typeof value==='string'&&/^[a-f0-9]{64}$/.test(value)
const nonnegative=value=>Number.isSafeInteger(value)&&value>=0
export function exactApprovalShape(value,keys){
  return value!==null&&typeof value==='object'&&!Array.isArray(value)&&
    Object.keys(value).length===keys.length&&keys.every(key=>Object.hasOwn(value,key))
}
export function approvalError(code){throw new Error('approval-'+code)}
export function approvalText(value,max,{required=false}={}){
  if(typeof value!=='string'||value.length>max||/[\u0000-\u001f\u007f-\u009f\u202a-\u202e\u2066-\u2069]/u.test(value)||
    (required&&!value.trim()))approvalError('invalid')
  return value.trim()
}
export function activeApprovalMember(member){
  return member?.active===true&&['admin','owner','staff'].includes(member.role)&&Array.isArray(member.permissions)
}
export function parseApprovalScope(scope){
  if(!exactApprovalShape(scope,['projectId','shopId','datasetId','liveEpoch','checkoutFence'])||
    !identifier(scope.projectId)||!identifier(scope.shopId)||!approvalId(scope.datasetId)||!approvalId(scope.liveEpoch)||
    !nonnegative(scope.checkoutFence))approvalError('invalid')
  return {projectId:scope.projectId,shopId:scope.shopId,datasetId:scope.datasetId,liveEpoch:scope.liveEpoch,checkoutFence:scope.checkoutFence}
}
function parsePrimaryTarget(target){
  if(!exactApprovalShape(target,['installationId','deviceLabel','prior'])||!hashHex(target.installationId)||
    !exactApprovalShape(target.prior,['state','authorityEpoch','installationId']))approvalError('invalid')
  const prior=target.prior
  if(prior.state==='unconfigured'){
    if(prior.authorityEpoch!==null||prior.installationId!==null)approvalError('invalid')
  }else if(prior.state==='retired'){
    if(!nonnegative(prior.authorityEpoch)||prior.authorityEpoch===0||!hashHex(prior.installationId)||
      prior.installationId===target.installationId)approvalError('invalid')
  }else approvalError('invalid')
  return {installationId:target.installationId,deviceLabel:approvalText(target.deviceLabel,80,{required:true}),
    prior:{state:prior.state,authorityEpoch:prior.authorityEpoch,installationId:prior.installationId}}
}

/** Only a verified own enrolled Checkout installation may request selection.
 * These inputs are trusted transaction reads/proof results, never request JSON.
 * The domain preparation adapter must still enforce baseline and drain evidence.
 */
function requirePrimaryContext(request,context,requesterUid,requesterMember,{requireProof}){
  try{requireAuthorityScope(context.config,context.live,request.scope)}
  catch(error){approvalError(error?.message==='authority-session-changed'?'stale':'denied')}
  try{requireCheckoutMember(requesterMember)}catch{approvalError('denied')}
  if(!identifier(requesterUid)||(requireProof&&context.deviceProofVerified!==true))approvalError('denied')
  const enrollment=context.enrollment,scope=request.scope,target=request.target
  if(enrollment?.schemaVersion!==1||enrollment.installationId!==target.installationId||
    enrollment.enrolledUid!==requesterUid||enrollment.datasetId!==scope.datasetId||enrollment.liveEpoch!==scope.liveEpoch)
    approvalError('denied')
  try{if(readDeviceKey(enrollment.publicKeySpki).installationId!==target.installationId)approvalError('denied')}
  catch{approvalError('denied')}
  const current=context.authority,prior=target.prior
  if(prior.state==='unconfigured'){
    if(current!=null)approvalError('stale')
  }else if(current?.state!=='retired'||current.authorityEpoch!==prior.authorityEpoch||
    current.primaryInstallationId!==prior.installationId||current.datasetId!==scope.datasetId||
    current.liveEpoch!==scope.liveEpoch)approvalError('stale')
}

// The pending applicant exception is deliberately separate from active member access.
export function pendingShopApplicant(member){
  return member?.active===false&&member.role==='pendingApproval'&&Array.isArray(member.permissions)&&member.permissions.length===0&&
    typeof member.email==='string'&&member.email.length>0&&member.email.length<=254
}
export function verifiedPendingApplicant(member,email,emailVerified){
  return pendingShopApplicant(member)&&emailVerified===true&&member.email===email
}
export function parseShopGrant(grant){
  if(!exactApprovalShape(grant,['role','permissions'])||!['owner','staff'].includes(grant.role))approvalError('invalid')
  const permissions=parsePermissionIds(grant.permissions)
  if(!permissions.every(id=>mayGrantPermission('admin',id)))approvalError('invalid')
  return {role:grant.role,permissions}
}
function parseShopTarget(target){
  if(!exactApprovalShape(target,['applicantUid'])||!identifier(target.applicantUid))approvalError('invalid')
  return {applicantUid:target.applicantUid}
}
function requireShopContext(request,context,requesterUid,member,{requireProof}){
  try{requireAuthorityScope(context.config,context.live,request.scope)}
  catch(error){approvalError(error?.message==='authority-session-changed'?'stale':'denied')}
  if(request.target.applicantUid!==requesterUid||!pendingShopApplicant(member)||
    (requireProof&&!verifiedPendingApplicant(member,context.actorEmail,context.actorEmailVerified)))approvalError('denied')
}
export function mayReadOwnApproval(record,actorUid,member,email,emailVerified){
  if(record.requesterUid!==actorUid)return false
  return activeApprovalMember(member)||(record.type==='SHOP_ACCESS'&&record.target?.applicantUid===actorUid&&verifiedPendingApplicant(member,email,emailVerified))
}
/** Pending applicant responses omit private live scope, reviewer identity,
 * internal command receipts and enrollment data. Even result is status-only
 * until a verified active membership is fetched by the normal access flow. */
export function applicantApprovalView(record){
  return {schemaVersion:record.schemaVersion,requestId:record.requestId,type:record.type,policyVersion:record.policyVersion,
    reason:record.reason,status:record.status,revision:record.revision,createdAt:record.createdAt,updatedAt:record.updatedAt,
    expiresAt:record.expiresAt,decision:record.decision?{at:record.decision.at,reason:record.decision.reason}:null,
    effect:{state:record.effect.state}}
}
const registry=Object.freeze({
  PERMISSION_CHANGE:Object.freeze({version:1,expiresAfterMs:86400000,
    parseTarget:parsePermissionChangeTarget,subject:target=>target.subjectUid,
    mayReview:member=>activeApprovalMember(member)&&member.role==='admin',requireCurrent:requirePermissionChangeContext}),
  PRIMARY_DEVICE_REPLACEMENT:Object.freeze({version:1,expiresAfterMs:86400000,
    parseTarget:parseReplacementTarget,subject:target=>[target.prior.authorityEpoch,target.prior.installationId],
    mayReview:member=>activeApprovalMember(member)&&member.role==='admin',requireCurrent:requireReplacementContext}),
  SHOP_ACCESS:Object.freeze({version:1,expiresAfterMs:86400000,parseTarget:parseShopTarget,subject:target=>target.applicantUid,
    mayReview:member=>activeApprovalMember(member)&&member.role==='admin',requireCurrent:requireShopContext}),
  PRIMARY_DEVICE_SELECTION:Object.freeze({
    version:1,expiresAfterMs:86400000,
    parseTarget:parsePrimaryTarget,
    subject:target=>target.installationId,
    mayReview:member=>activeApprovalMember(member)&&member.role==='admin',
    requireCurrent:requirePrimaryContext,
  }),
})
export function policyFor(type,version){
  if(typeof type!=='string'||!Object.hasOwn(registry,type)||registry[type].version!==version)approvalError('invalid')
  return registry[type]
}
export function parseApprovalCreate(input){
  if(!exactApprovalShape(input,['requestId','type','policyVersion','scope','target','reason'])||
    !approvalId(input.requestId))approvalError('invalid')
  const policy=policyFor(input.type,input.policyVersion)
  return {requestId:input.requestId,type:input.type,policyVersion:input.policyVersion,
    scope:parseApprovalScope(input.scope),target:policy.parseTarget(input.target),reason:approvalText(input.reason,500)}
}
export function mayReviewApproval(record,actorUid,member){
  if(record?.schemaVersion!==1||!identifier(record.requesterUid)||!identifier(actorUid)||actorUid===record.requesterUid)return false
  try{return policyFor(record?.type,record?.policyVersion).mayReview(member)}
  catch{return false}
}

// The inbox resolves eligible types from the same server-owned policies.
// No requester can pick recipient IDs or widen reviewer eligibility.
export function reviewableApprovalTypes(member){
  return Object.entries(registry).filter(([,policy])=>policy.mayReview(member)).map(([type])=>type)
}
