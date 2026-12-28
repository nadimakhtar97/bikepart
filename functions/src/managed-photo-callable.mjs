import { HttpsError,onCall } from 'firebase-functions/v2/https'
import { logger } from 'firebase-functions'
import { checkedReference,MAX_MANAGED_PHOTO_BYTES } from './managed-photo-assets.mjs'

const MAX_BASE64=4*Math.ceil(MAX_MANAGED_PHOTO_BYTES/3)
function shape(value,keys) {
  if(!value||typeof value!=='object'||Array.isArray(value)||
      Object.keys(value).length!==keys.length||keys.some(k=>!Object.hasOwn(value,k))) throw new Error('invalid-photo')
}
function scope(value) {
  shape(value,['projectId','shopId','datasetId','epoch'])
  for(const key of Object.keys(value)) if(typeof value[key]!=='string'||value[key].length>128)throw new Error('invalid-photo')
  return {...value}
}
function parse(action,data) {
  const keys={
    mode:['scope'],listAccounts:['scope'],beginEnrollment:['scope','accountKey'],finishEnrollment:['scope','attemptId','code'],
    upload:['scope','productId','operationId','reference','bytesBase64'],
    move:['scope','reference','operationId','destinationAccountKey','expectedLocationRevision'],
    reconcile:['scope','reference','operationId','destinationAccountKey','expectedLocationRevision','objectKey'],
    reconcileBytes:['scope','reference','operationId','destinationAccountKey','expectedLocationRevision','bytesBase64'],
    previewMove:['scope','sourceAccountKey','destinationAccountKey','operationId','afterSha256','limit'],
    confirmMove:['scope','jobId','selectedSha256'],readMove:['scope','jobId'],runMove:['scope','jobId'],
    listAssets:['scope','accountKey','afterSha256','limit'],
    pauseMove:['scope','jobId'],resumeMove:['scope','jobId'],listMoveJobs:['scope','afterJobId','limit'],
    publish:['scope','productId','operationId','editedAtMillis','counter','photos'],
    readHead:['scope','productId'],readChanges:['scope','afterRevision','limit'],
    readBlob:['scope','productId','reference'],
  }[action]
  shape(data,keys)
  const request={...data,scope:scope(data.scope)}
  if(['upload','readBlob','move','reconcile','reconcileBytes'].includes(action)) request.reference=checkedReference(data.reference)
  if(action==='upload'||action==='reconcileBytes') {
    const text=data.bytesBase64
    if(typeof text!=='string'||text.length>MAX_BASE64||text.length<4||text.length%4!==0||
        !/^[A-Za-z0-9+/]+={0,2}$/.test(text))throw new Error('invalid-photo')
    const bytes=Buffer.from(text,'base64')
    if(bytes.length!==request.reference.sizeBytes||bytes.toString('base64')!==text)throw new Error('invalid-photo')
    delete request.bytesBase64
    request.bytes=bytes
  }
  if(action==='publish') {
    if(!Array.isArray(data.photos)||data.photos.length>20)throw new Error('invalid-photo')
    request.photos=data.photos.map(checkedReference)
  }
  return request
}
function authToken(request) {
  const header=request.rawRequest?.headers?.authorization
  if(typeof request.auth?.uid!=='string'||!request.auth.uid||
      typeof header!=='string'||header.length>8200||!/^Bearer [^\s]+$/.test(header)) throw new Error('denied')
  return header.slice(7)
}
const errorMap={
  denied:['permission-denied','denied'],
  'session-changed':['failed-precondition','session-changed'],
  'invalid-photo':['invalid-argument','invalid-photo'],
  'invalid-photo-asset':['invalid-argument','invalid-photo'],
  'invalid-decimal':['invalid-argument','invalid-photo'],
  'long-overflow':['invalid-argument','invalid-photo'],
  'clock-skew':['invalid-argument','invalid-photo'],
  'verification-failed':['failed-precondition','verification-failed'],
  'reconnect-required':['failed-precondition','reconnect-required'],
  'identity-reuse':['already-exists','identity-reuse'],
  'capacity-exhausted':['resource-exhausted','capacity-exhausted'],
  retry:['unavailable','retry'],
}
const ACTIONS=['mode','listAccounts','beginEnrollment','finishEnrollment','upload','move','reconcile','reconcileBytes','previewMove','confirmMove','readMove','runMove','pauseMove','resumeMove','listMoveJobs','listAssets','publish','readHead','readChanges','readBlob']

/** Handler for trusted service factory. No raw errors, IDs, bodies or tokens
 * in callable responses/logs. Reject unauthenticated and oversized/unknown
 * input before service or native decode. This module is not exported by
 * index.mjs until the security and rollout configuration are approved.
 */
export function managedPhotoCallableHandler(service,action) {
  if(!ACTIONS.includes(action)||typeof service?.[action]!=='function')throw new Error('invalid-photo')
  const step='managed_photo_'+action.replace(/[A-Z]/g,letter=>'_'+letter.toLowerCase())
  return async request=>{
    try {
      const idToken=authToken(request), data=parse(action,request.data)
      const result=await service[action](idToken,data)
      logger.info('step='+step+' outcome=verified')
      if(action==='readBlob')return {reference:data.reference,bytesBase64:result.toString('base64')}
      return result
    } catch(error) {
      const [code,reason]=errorMap[error?.message]??['internal','retry']
      logger.warn('step='+step+' outcome=failed reason='+reason)
      throw new HttpsError(code,reason)
    }
  }
}

/** Gen2 limits bound per-instance image/byte work. Factory is inactive until
 * an explicit trusted config wrapper exports these functions. No fake hosted
 * adapter switch. Only Admin move/reconcile accepts an opaque approved account
 * handle; reconcile additionally accepts one explicitly granted file object key.
 * No folder, provider, URL or secret parameters, and no locator responses.
 */
export function makeManagedPhotoCallables(service) {
  return Object.fromEntries(ACTIONS.map(action=>['managedPhoto'+action[0].toUpperCase()+action.slice(1),
    onCall({region:'asia-south2',memory:'512MiB',timeoutSeconds:60,maxInstances:4,concurrency:2},
      managedPhotoCallableHandler(service,action))]))
}
