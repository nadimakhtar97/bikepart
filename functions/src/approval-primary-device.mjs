import { approvalError } from './approval-policy.mjs'
import { preparePrimaryAuthorityInTransaction } from './primary-checkout-authority.mjs'

/** Invoke existing primary preparation with the actual approving Admin, not
 * a privileged worker impersonating the actor. Every domain read precedes
 * writes; a known precondition failure is recorded as blocked, while an
 * unexpected failure aborts the entire decision transaction. No active grant.
 */
export async function effectApprovedPrimarySelection(tx,shop,config,record,approverUid){
  if(record.type!=='PRIMARY_DEVICE_SELECTION'||record.policyVersion!==1||record.status!=='APPROVED'||
    record.effect?.state!=='EXECUTION_PENDING'||record.decision?.byUid!==approverUid||record.requesterUid===approverUid)
    approvalError('invalid')
  try{
    const prepared=await preparePrimaryAuthorityInTransaction(tx,shop,config,
      {scope:record.scope,installationId:record.target.installationId},approverUid,record.requesterUid)
    return {...record,effect:{state:'COMPLETED',result:{kind:'PRIMARY_SELECTED',state:'preparing',authorityEpoch:prepared.authorityEpoch}}}
  }catch(error){
    if(!['authority-baseline-not-empty','authority-session-changed','authority-denied'].includes(error?.message))throw error
    return {...record,effect:{state:'BLOCKED',reason:error.message}}
  }
}
