// Version-one replacement policy: approval may request normal drain only.
// It cannot select, activate, seal, retire or recover a primary on its own.
import { approvalError, approvalId, approvalText, parseApprovalScope, exactApprovalShape, activeApprovalMember } from './approval-policy.mjs'
import { readDeviceKey, requireAuthorityScope, requireCheckoutMember } from './primary-checkout-authority.mjs'

const identifier=value=>typeof value==='string'&&/^[A-Za-z0-9_-]{1,128}$/.test(value)
const hashHex=value=>typeof value==='string'&&/^[a-f0-9]{64}$/.test(value)
const positive=value=>Number.isSafeInteger(value)&&value>0
const nonnegative=value=>Number.isSafeInteger(value)&&value>=0

/** Candidate request for normal replacement of a currently active installation.
 * A client cannot claim retirement, lost-device reconciliation or approval. */
export function parseReplacementTarget(target){
  if(!exactApprovalShape(target,['installationId','deviceLabel','prior'])||!hashHex(target.installationId)||
    !exactApprovalShape(target.prior,['state','authorityEpoch','installationId']))
    approvalError('invalid')
  const {prior}=target
  if(prior.state!=='active'||!positive(prior.authorityEpoch)||!hashHex(prior.installationId)||
    prior.installationId===target.installationId)approvalError('invalid')
  return {installationId:target.installationId,deviceLabel:approvalText(target.deviceLabel,80,{required:true}),
    prior:{state:'active',authorityEpoch:prior.authorityEpoch,installationId:prior.installationId}}
}
export function parseReplacementCandidate(input){
  if(!exactApprovalShape(input,['requestId','type','policyVersion','scope','target','reason'])||
    input.type!=='PRIMARY_DEVICE_REPLACEMENT'||input.policyVersion!==1||!approvalId(input.requestId))
    approvalError('invalid')
  return {requestId:input.requestId,type:input.type,policyVersion:1,scope:parseApprovalScope(input.scope),
    target:parseReplacementTarget(input.target),reason:approvalText(input.reason,500)}
}

/** Recheck trusted live marker, active member, own enrollment and the exact
 * old authority from current transaction reads. Creation requires signed
 * canonical proof; a decision rechecks the enrollment and authority but never
 * treats an old request as proof of current stock or retirement. */
export function requireReplacementContext(input,context,requesterUid,requesterMember,{requireProof}){
  const {scope,target}=parseReplacementCandidate(input)
  try{requireAuthorityScope(context.config,context.live,scope)}
  catch(error){approvalError(error?.message==='authority-session-changed'?'stale':'denied')}
  try{requireCheckoutMember(requesterMember)}catch{approvalError('denied')}
  if(!identifier(requesterUid)||(requireProof&&context.deviceProofVerified!==true))approvalError('denied')
  const enrollment=context.enrollment
  if(enrollment?.schemaVersion!==1||enrollment.installationId!==target.installationId||
    enrollment.enrolledUid!==requesterUid||enrollment.datasetId!==scope.datasetId||enrollment.liveEpoch!==scope.liveEpoch)
    approvalError('denied')
  try{if(readDeviceKey(enrollment.publicKeySpki).installationId!==target.installationId)approvalError('denied')}
  catch{approvalError('denied')}
  const authority=context.authority,prior=target.prior
  if(authority?.schemaVersion!==1||authority.state!=='active'||authority.authorityEpoch!==prior.authorityEpoch||
    authority.primaryInstallationId!==prior.installationId||authority.datasetId!==scope.datasetId||
    authority.liveEpoch!==scope.liveEpoch||!nonnegative(authority.lastConfirmedSequence))approvalError('stale')
}

export function mayReviewReplacement(requesterUid,approverUid,member){
  return identifier(requesterUid)&&identifier(approverUid)&&requesterUid!==approverUid&&
    activeApprovalMember(member)&&member.role==='admin'
}
