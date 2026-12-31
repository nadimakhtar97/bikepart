// Transport is deliberately not exported from the deployed index. A later
// approved local harness supplies trusted runtime options; no direct writes.
import { HttpsError,onCall } from 'firebase-functions/v2/https'
import { logger } from 'firebase-functions'
import { submitApproval,submitShopAccessApproval,submitPermissionChangeApproval,reviewApproval,withdrawApproval } from './approval-store.mjs'
import { getApproval,listApprovals } from './approval-inbox.mjs'
import { parseApprovalCommand } from './approval-command.mjs'
import { beginApprovalNotificationBinding,finishApprovalNotificationBinding } from './approval-notification-binding.mjs'
const actions=Object.freeze({create:submitApproval,createShopAccess:submitShopAccessApproval,createPermissionChange:submitPermissionChangeApproval,decision:reviewApproval,cancel:withdrawApproval,detail:getApproval,list:listApprovals,
  bindNotificationBegin:beginApprovalNotificationBinding,bindNotificationFinish:finishApprovalNotificationBinding})
const errors={
  'approval-invalid':['invalid-argument','approval-invalid'],
  'approval-denied':['permission-denied','approval-denied'],
  'approval-stale':['failed-precondition','approval-stale'],
  'approval-conflict':['failed-precondition','approval-conflict'],
  'approval-expired':['failed-precondition','approval-expired'],
}
export function approvalCallableHandler(options,action){
  if(!Object.hasOwn(actions,action))throw Error('approval-invalid')
  return async request=>{
    try{
      const header=request.rawRequest?.headers?.authorization
      if(typeof request.auth?.uid!=='string'||!request.auth.uid||
        typeof header!=='string'||header.length>8200||!/^Bearer [^\s]+$/.test(header))throw Error('approval-denied')
      const data=parseApprovalCommand(action,request.data)
      const trusted=typeof options==='function'?options():options
      const result=await actions[action]({...trusted,idToken:header.slice(7),expectedAuthenticatedUid:request.auth.uid},data)
      logger.info('step=approval_'+action+' outcome=verified')
      return result
    }catch(error){
      const [code,reason]=errors[error?.message]??['internal','retry']
      logger.warn('step=approval_'+action+' outcome=failed reason='+reason)
      throw new HttpsError(code,reason)
    }
  }
}
export function makeApprovalCallables(options,{serviceAccount}={}){
  return Object.fromEntries(Object.keys(actions).map(action=>['approvalHub'+action[0].toUpperCase()+action.slice(1),
    onCall({region:'asia-south2',memory:'256MiB',timeoutSeconds:30,maxInstances:4,concurrency:4,...(serviceAccount?{serviceAccount}:{})},approvalCallableHandler(options,action))]))
}
