import {HttpsError,onCall} from 'firebase-functions/v2/https'
import {logger} from 'firebase-functions'
import {makePortableBackupIngress,PORTABLE_BACKUP_LIMITS} from './portable-backup-ingress.mjs'
import {makePortableBackupEgress} from './portable-backup-egress.mjs'
import {makePortableBackupService} from './portable-backup-service.mjs'
import {PORTABLE_CHUNK_MAX_BYTES} from './portable-backup.mjs'
const CHUNK=PORTABLE_CHUNK_MAX_BYTES
const INPUTS={
  beginEnrollment:['scope','accountKey'],finishEnrollment:['scope','attemptId','code'],listAccounts:['scope'],disableAccount:['scope','accountKey'],
  beginCapture:['source','capture','accountKey','snapshot'],appendChunk:['captureId','uploadId','offset','chunkSha256','bytesBase64'],sealSnapshot:['captureId'],
  beginPhoto:['captureId','reference'],sealPhoto:['captureId','uploadId'],listDependencies:['captureId','afterIndex','limit'],completeCapture:['captureId'],cancelCapture:['captureId'],listPendingCaptures:['scope'],
  listCompletedCaptures:['scope','accountKey','afterCaptureId','limit'],openRestore:['accountKey','captureId'],listRestoreDependencies:['accountKey','captureId','afterIndex','limit'],readRestoreChunk:['accountKey','captureId','kind','reference','offset'],
}
const ENROLLMENT=new Set(['beginEnrollment','finishEnrollment','listAccounts','disableAccount']),RESTORE=new Set(['listCompletedCaptures','openRestore','listRestoreDependencies','readRestoreChunk'])
const INVALID='invalid-portable-backup'
const errors={denied:'permission-denied','backup-denied':'permission-denied',[INVALID]:'invalid-argument','backup-offset-mismatch':'failed-precondition','backup-chunk-conflict':'already-exists','backup-identity-reuse':'already-exists','backup-object-conflict':'already-exists','backup-pin-conflict':'already-exists','backup-completion-conflict':'already-exists','backup-selection-mismatch':'failed-precondition','backup-dependency-mismatch':'failed-precondition','backup-verification-failed':'failed-precondition','verification-failed':'failed-precondition','backup-incomplete':'failed-precondition','backup-upload-active':'failed-precondition','session-changed':'failed-precondition','reconnect-required':'failed-precondition','identity-reuse':'already-exists','capacity-exhausted':'resource-exhausted','backup-unavailable':'unavailable',retry:'unavailable'}
function parse(action,data){const keys=action==='cancelCapture'&&Object.hasOwn(data??{},'descriptor')?['captureId','descriptor']:INPUTS[action];if(!data||typeof data!=='object'||Array.isArray(data)||Object.keys(data).length!==keys.length||keys.some(k=>!Object.hasOwn(data,k)))throw Error(INVALID)
  // Client requests may only include a small exact descriptor or one bounded
  // base64 chunk. Reject unexpected nested/body bloat before invoking service.
  const maximum=action==='appendChunk'?4*Math.ceil(CHUNK/3)+2048:16384
  if(Buffer.byteLength(JSON.stringify(data))>maximum||action==='appendChunk'&&(typeof data.bytesBase64!=='string'||data.bytesBase64.length>4*Math.ceil(CHUNK/3)))throw Error(INVALID)
  return data
}
function authToken(request){const header=request.rawRequest?.headers?.authorization;if(typeof request.auth?.uid!=='string'||!request.auth.uid||typeof header!=='string'||header.length>8200||!/^Bearer [^\s]+$/.test(header))throw Error('denied');return header.slice(7)}
/** Authenticated factory for emulator/explicit future rollout only. It is not
 * exported in production index.mjs, and cannot resolve arbitrary provider
 * endpoints, credentials or client actor IDs. Every underlying action checks
 * revocation via Firebase Admin Auth and current shop/backup-account state. */
export function portableBackupCallableHandler(options,action){
  if(!Object.hasOwn(INPUTS,action))throw Error(INVALID)
  const step='portable_backup_'+action.replace(/[A-Z]/g,letter=>'_'+letter.toLowerCase())
  return async request=>{
    try{
      const idToken=authToken(request),data=parse(action,request.data),trusted={...options,idToken,limits:PORTABLE_BACKUP_LIMITS}
      const factory=ENROLLMENT.has(action)?options.jobFactory??makePortableBackupService:RESTORE.has(action)?options.egressFactory??makePortableBackupEgress:options.ingressFactory??makePortableBackupIngress
      const result=await factory(trusted)[action](data);logger.info('step='+step+' outcome=verified');return result
    }catch(error){const reason=Object.hasOwn(errors,error?.message)?error.message:'retry',code=errors[error?.message]??'internal';logger.warn('step='+step+' outcome=failed reason='+reason);throw new HttpsError(code,reason)}
  }
}
export function makePortableBackupCallables(options){
  return Object.fromEntries(Object.keys(INPUTS).map(action=>['portableBackup'+action[0].toUpperCase()+action.slice(1),onCall({region:'asia-south2',memory:'512MiB',timeoutSeconds:['sealSnapshot','sealPhoto','completeCapture','openRestore','cancelCapture'].includes(action)?540:60,maxInstances:2,concurrency:1},portableBackupCallableHandler(options,action))]))
}
