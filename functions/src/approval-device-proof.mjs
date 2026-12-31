import { verify } from 'node:crypto'
import { readDeviceKey } from './primary-checkout-authority.mjs'
import { parseApprovalCreate,approvalError } from './approval-policy.mjs'

/** Domain-separated canonical UTF-8 request bytes. A public installation ID
 * is not proof. The authenticated requester signs the exact canonical target,
 * scope, request identity and descriptive content with their own enrolled key.
 */
export function approvalCreateProofBytes(input,uid){
  const r=parseApprovalCreate(input),s=r.scope,t=r.target,p=t.prior
  if(typeof uid!=='string'||!/^[A-Za-z0-9_-]{1,128}$/.test(uid))approvalError('denied')
  return Buffer.from(JSON.stringify(['bikepart-approval-create-v1',uid,r.requestId,r.type,r.policyVersion,
    s.projectId,s.shopId,s.datasetId,s.liveEpoch,s.checkoutFence,t.installationId,t.deviceLabel,
    p.state,p.authorityEpoch,p.installationId,r.reason]),'utf8')
}
export function verifyApprovalCreateProof(input,uid,enrollment,signature){
  try{
    if(typeof signature!=='string'||signature.length>144||!/^[A-Za-z0-9_-]+$/.test(signature))return false
    const bytes=Buffer.from(signature,'base64url')
    if(bytes.length<1||bytes.length>72||bytes.toString('base64url')!==signature)return false
    const {installationId,publicKey}=readDeviceKey(enrollment?.publicKeySpki)
    return installationId===input.target.installationId&&enrollment.enrolledUid===uid&&
      verify('sha256',approvalCreateProofBytes(input,uid),{key:publicKey,dsaEncoding:'der'},bytes)
  }catch{return false}
}
