import { activeApprovalMember,approvalError,approvalId } from './approval-policy.mjs'
const identifier=value=>typeof value==='string'&&/^[A-Za-z0-9_-]{1,128}$/.test(value)

/** Match the existing primary callable's fresh ID-token / revoked-token check.
 * Only the runtime supplies project and shop; never a caller-supplied path. */
export async function approvalActor(options){
  const {config,auth,idToken}=options
  if(!identifier(config?.projectId)||!identifier(config?.shopId)||
    auth?.app?.options?.projectId!==config.projectId||typeof idToken!=='string'||idToken.length<1||idToken.length>8192)
    approvalError('denied')
  let decoded
  try{decoded=await auth.verifyIdToken(idToken,true)}catch{approvalError('denied')}
  if(decoded?.aud!==config.projectId||!identifier(decoded.uid)||
    (options.expectedAuthenticatedUid!==undefined&&decoded.uid!==options.expectedAuthenticatedUid))approvalError('denied')
  return {uid:decoded.uid,email:decoded.email,emailVerified:decoded.email_verified===true,shop:options.db.doc('shops/'+config.shopId)}
}
export function approvalRef(shop,id){
  if(!approvalId(id))approvalError('invalid')
  return shop.collection('approvals').doc(id)
}
export function requireApprovalMember(member){
  if(!activeApprovalMember(member))approvalError('denied')
  return member
}
export function requireStoredApproval(record,config,expectedId){
  if(record?.schemaVersion!==1||!approvalId(record.requestId)||(expectedId!==undefined&&record.requestId!==expectedId)||record.scope?.projectId!==config.projectId||
    record.scope?.shopId!==config.shopId)approvalError('denied')
  return record
}
export function approvalNow(options){
  const now=(options.now??Date.now)()
  if(!Number.isSafeInteger(now)||now<0)approvalError('invalid')
  return now
}
