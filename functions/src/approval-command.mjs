import { approvalError,approvalId,approvalText,exactApprovalShape,parseApprovalCreate } from './approval-policy.mjs'
import { parseNotificationBindingCommand } from './approval-notification-contract.mjs'
const revision=value=>Number.isSafeInteger(value)&&value>=1

/** Validate client data before lazy runtime initialization. Store entrypoints
 * call the same parser for non-transport callers. No caller-provided actor,
 * recipients, permission, project path or execution metadata is accepted. */
export function parseApprovalCommand(action,input){
  switch(action){
    case 'create':
      if(!exactApprovalShape(input,['request','signature'])||typeof input.signature!=='string'||
        !/^[A-Za-z0-9_-]{1,144}$/.test(input.signature))approvalError('invalid')
      return {request:parseApprovalCreate(input.request),signature:input.signature}
    case 'decision':
      if(!exactApprovalShape(input,['requestId','expectedRevision','decision','reason'])||
        !approvalId(input.requestId)||!revision(input.expectedRevision)||!['APPROVED','REJECTED'].includes(input.decision))
        approvalError('invalid')
      return {requestId:input.requestId,expectedRevision:input.expectedRevision,decision:input.decision,reason:approvalText(input.reason,500)}
    case 'cancel':
      if(!exactApprovalShape(input,['requestId','expectedRevision'])||!approvalId(input.requestId)||!revision(input.expectedRevision))
        approvalError('invalid')
      return {requestId:input.requestId,expectedRevision:input.expectedRevision}
    case 'detail':
      if(!exactApprovalShape(input,['requestId'])||!approvalId(input.requestId))approvalError('invalid')
      return {requestId:input.requestId}
    case 'list':
      if(!exactApprovalShape(input,['mode','after','limit'])||!['my','review'].includes(input.mode)||
        !Number.isSafeInteger(input.limit)||input.limit<1||input.limit>50||
        (input.after!==null&&(!exactApprovalShape(input.after,['createdAt','requestId'])||
          !Number.isSafeInteger(input.after.createdAt)||input.after.createdAt<0||!approvalId(input.after.requestId))))
        approvalError('invalid')
      return {mode:input.mode,after:input.after===null?null:{createdAt:input.after.createdAt,requestId:input.after.requestId},limit:input.limit}
    case 'bindNotificationBegin':
    case 'bindNotificationFinish':return parseNotificationBindingCommand(action,input)
    default:approvalError('invalid')
  }
}
