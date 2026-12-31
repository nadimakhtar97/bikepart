import { approvalError,policyFor,parseShopGrant,pendingShopApplicant } from './approval-policy.mjs'
import {prepareGrantMutation} from './permission-grants.mjs'
import {verifiedGrantRevision} from './approval-permission-change-policy.mjs'
import { effectApprovedPrimarySelection, effectApprovedPrimaryReplacement } from './approval-primary-device.mjs'

// An explicitly reviewed server adapter for each supported policy version.
// No client-provided executable handler or arbitrary permission grant.
function approvalProvenance(record){return {source:'APPROVAL',requestId:record.requestId,decisionRevision:record.revision}}
function requireApproved(record,approverUid,type){
  if(record.type!==type||record.status!=='APPROVED'||record.effect?.state!=='EXECUTION_PENDING'||
    record.decision?.byUid!==approverUid||record.requesterUid===approverUid)approvalError('invalid')
}
async function effectShopAccess(tx,shop,config,record,approverUid,context){
  requireApproved(record,approverUid,'SHOP_ACCESS')
  if(record.target?.applicantUid!==record.requesterUid||!pendingShopApplicant(context?.requesterMember))approvalError('invalid')
  const grant=parseShopGrant(record.decision.grant)
  // The verified inactive signup cannot grant itself a revision. A missing
  // revision is the explicit zero-version admission path, not an active
  // membership migration bypass. All reads/preflight precede commit.
  const expectedGrantRevision=verifiedGrantRevision(context.requesterMember,true)
  const prepared=await prepareGrantMutation(tx,shop,{actorUid:approverUid,subjectUid:record.requesterUid,
    mutationId:record.requestId,expectedGrantRevision,intent:{kind:'ADMIT_PENDING',role:grant.role,active:true,permissions:grant.permissions}},
    {provenance:approvalProvenance(record),trustedApplicantEvidence:context.trustedApplicantEvidence,allowRevisionlessTransition:true})
  if(prepared.replayed)approvalError('conflict')
  const result=prepared.commit()
  // Retain the existing exact Shop Access public result shape; the audited
  // member grant receipt includes revision, and normal membership is verified separately.
  return {...record,effect:{state:'COMPLETED',result:{kind:'SHOP_ACCESS_GRANTED',role:result.role,permissions:[...result.permissions]}}}
}
async function effectPermissionChange(tx,shop,config,record,approverUid,context){
  requireApproved(record,approverUid,'PERMISSION_CHANGE')
  const target=record.target
  if(target?.subjectUid!==record.requesterUid)approvalError('invalid')
  const prepared=await prepareGrantMutation(tx,shop,{actorUid:approverUid,subjectUid:record.requesterUid,
    mutationId:record.requestId,expectedGrantRevision:target.expectedGrantRevision,
    intent:{kind:'APPROVE_PERMISSION_CHANGE',role:target.role,priorPermissions:target.priorPermissions,permissionIds:target.permissionIds}},
    {provenance:approvalProvenance(record),allowRevisionlessTransition:context.allowRevisionlessTransition===true})
  if(prepared.replayed)approvalError('conflict')
  // Any unexpected preflight or buffered-write error aborts the transaction,
  // never persists a grant without its matching Approval Hub decision.
  const result=prepared.commit()
  return {...record,effect:{state:'COMPLETED',result:{kind:'PERMISSION_GRANTED',role:result.role,active:result.active,
    permissions:[...result.permissions],grantRevision:result.grantRevision}}}
}
const adapters=Object.freeze({PERMISSION_CHANGE:Object.freeze({1:effectPermissionChange}),SHOP_ACCESS:Object.freeze({1:effectShopAccess}),PRIMARY_DEVICE_SELECTION:Object.freeze({1:effectApprovedPrimarySelection}),PRIMARY_DEVICE_REPLACEMENT:Object.freeze({1:effectApprovedPrimaryReplacement})})
export async function applyApprovedEffect(tx,shop,config,record,approverUid,context){
  policyFor(record.type,record.policyVersion)
  if(!Object.hasOwn(adapters,record.type)||!Object.hasOwn(adapters[record.type],record.policyVersion))approvalError('invalid')
  return adapters[record.type][record.policyVersion](tx,shop,config,record,approverUid,context)
}
