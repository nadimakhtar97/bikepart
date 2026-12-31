import { createHash } from 'node:crypto'
import { approvalError,approvalId,exactApprovalShape,parseApprovalScope } from './approval-policy.mjs'
import { readDeviceKey } from './primary-checkout-authority.mjs'

export const notificationHash=value=>typeof value==='string'&&/^[a-f0-9]{64}$/.test(value)
export const validNotificationToken=value=>typeof value==='string'&&/^[!-~]{1,2048}$/.test(value)
export const notificationTokenHash=token=>createHash('sha256').update(token,'utf8').digest('hex')
const actor=value=>typeof value==='string'&&/^[A-Za-z0-9_-]{1,128}$/.test(value)
const operation=value=>['bind','unbind'].includes(value)

export function parseNotificationBindingCommand(action,input){
  if(action==='bindNotificationBegin'){
    if(!exactApprovalShape(input,['scope','publicKeySpki','tokenHash','operation'])||
      !notificationHash(input.tokenHash)||!operation(input.operation))approvalError('invalid')
    try{readDeviceKey(input.publicKeySpki)}catch{approvalError('invalid')}
    return {scope:parseApprovalScope(input.scope),publicKeySpki:input.publicKeySpki,
      tokenHash:input.tokenHash,operation:input.operation}
  }
  if(action==='bindNotificationFinish'){
    if(!exactApprovalShape(input,['scope','challengeId','token','signature'])||!approvalId(input.challengeId)||
      !validNotificationToken(input.token)||typeof input.signature!=='string'||! /^[A-Za-z0-9_-]{1,144}$/.test(input.signature))
      approvalError('invalid')
    return {scope:parseApprovalScope(input.scope),challengeId:input.challengeId,token:input.token,signature:input.signature}
  }
  approvalError('invalid')
}

/** Sign the exact server nonce/current binding and authenticated actor. The
 * token never appears in a challenge response, only its hash. This key is
 * notification-only; it cannot be used as checkout enrollment evidence. */
export function notificationBindingProofBytes(challenge){
  if(!exactApprovalShape(challenge,['challengeId','scope','actorUid','installationId','tokenHash','operation',
    'expectedBindingId','nonce','expiresAt'])||!approvalId(challenge.challengeId)||!actor(challenge.actorUid)||
    !notificationHash(challenge.installationId)||!notificationHash(challenge.tokenHash)||!operation(challenge.operation)||
    (challenge.expectedBindingId!==null&&!approvalId(challenge.expectedBindingId))||
    !notificationHash(challenge.nonce)||!Number.isSafeInteger(challenge.expiresAt)||challenge.expiresAt<1)
    approvalError('invalid')
  const s=parseApprovalScope(challenge.scope)
  return Buffer.from(JSON.stringify(['bikepart-approval-notification-binding-v1',challenge.challengeId,
    s.projectId,s.shopId,s.datasetId,s.liveEpoch,s.checkoutFence,challenge.actorUid,challenge.installationId,
    challenge.tokenHash,challenge.operation,challenge.expectedBindingId,challenge.nonce,challenge.expiresAt]),'utf8')
}
