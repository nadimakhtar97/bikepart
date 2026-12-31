import { approvalError,policyFor,parseShopGrant,pendingShopApplicant,activeApprovalMember } from './approval-policy.mjs'
import { effectApprovedPrimarySelection, effectApprovedPrimaryReplacement } from './approval-primary-device.mjs'

// An explicitly reviewed server adapter for each supported policy version.
// No client-provided executable handler or arbitrary permission grant.
async function effectShopAccess(tx,shop,config,record,approverUid){
  if(record.type!=='SHOP_ACCESS'||record.status!=='APPROVED'||record.effect?.state!=='EXECUTION_PENDING'||
    record.decision?.byUid!==approverUid||record.requesterUid===approverUid||record.target?.applicantUid!==record.requesterUid)approvalError('invalid')
  const grant=parseShopGrant(record.decision.grant)
  const memberRef=shop.collection('members').doc(record.requesterUid),[member,admin]=await tx.getAll(memberRef,shop.collection('members').doc(approverUid))
  if(!pendingShopApplicant(member.data())||!activeApprovalMember(admin.data())||admin.data().role!=='admin')approvalError('denied')
  // Transaction shares the approval lock and member version with the current
  // legacy Admin write. Retain metadata; never create another stock writer.
  tx.update(memberRef,{active:true,role:grant.role,permissions:grant.permissions})
  return {...record,effect:{state:'COMPLETED',result:{kind:'SHOP_ACCESS_GRANTED',role:grant.role,permissions:grant.permissions}}}
}
const adapters=Object.freeze({SHOP_ACCESS:Object.freeze({1:effectShopAccess}),PRIMARY_DEVICE_SELECTION:Object.freeze({1:effectApprovedPrimarySelection}),PRIMARY_DEVICE_REPLACEMENT:Object.freeze({1:effectApprovedPrimaryReplacement})})
export async function applyApprovedEffect(tx,shop,config,record,approverUid){
  policyFor(record.type,record.policyVersion)
  if(!Object.hasOwn(adapters,record.type)||!Object.hasOwn(adapters[record.type],record.policyVersion))approvalError('invalid')
  return adapters[record.type][record.policyVersion](tx,shop,config,record,approverUid)
}
