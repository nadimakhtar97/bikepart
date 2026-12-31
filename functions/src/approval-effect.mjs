import { approvalError,policyFor } from './approval-policy.mjs'
import { effectApprovedPrimarySelection } from './approval-primary-device.mjs'

// An explicitly reviewed server adapter for each supported policy version.
// No client-provided executable handler or arbitrary permission grant.
const adapters=Object.freeze({PRIMARY_DEVICE_SELECTION:Object.freeze({1:effectApprovedPrimarySelection})})
export async function applyApprovedEffect(tx,shop,config,record,approverUid){
  policyFor(record.type,record.policyVersion)
  if(!Object.hasOwn(adapters,record.type)||!Object.hasOwn(adapters[record.type],record.policyVersion))approvalError('invalid')
  return adapters[record.type][record.policyVersion](tx,shop,config,record,approverUid)
}
