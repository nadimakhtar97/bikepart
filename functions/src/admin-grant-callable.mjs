// Fixed endpoint factory for the reviewed combined IAM runtime. Local test
// and default-disabled isolated Staging source only; ordinary index unchanged.
import { HttpsError,onCall } from 'firebase-functions/v2/https'
import { logger } from 'firebase-functions'
import { parseDirectGrantCommand,runDirectGrantCommand } from './direct-grant-adapter.mjs'

const errors=Object.freeze({
  'invalid-command':['invalid-argument','invalid-command'],
  denied:['permission-denied','denied'],
  'stale-revision':['failed-precondition','stale-revision'],
  'stale-grants':['failed-precondition','stale-grants'],
  'invalid-revision':['failed-precondition','invalid-revision'],
  'no-change':['failed-precondition','no-change'],
  'mutation-id-conflict':['already-exists','mutation-id-conflict'],
})
const deny=()=>{throw Object.assign(new Error('denied'),{code:'denied'})}

export function adminGrantCallableHandler(options) {
  return async request=>{
    try {
      const actorUid=request?.auth?.uid,header=request?.rawRequest?.headers?.authorization
      if(typeof actorUid!=='string'||!actorUid||
        typeof header!=='string'||header.length>8200||!/^Bearer [^\s]+$/.test(header))deny()
      // Never initialize a privileged runtime for malformed caller data.
      parseDirectGrantCommand(request.data,actorUid)
      const trusted=typeof options==='function'?options():options
      const result=await runDirectGrantCommand({...trusted,idToken:header.slice(7),expectedAuthenticatedUid:actorUid},request.data)
      logger.info('step=iam_grant_update outcome=verified')
      return result
    }catch(error){
      const [code,reason]=Object.hasOwn(errors,error?.code)?errors[error.code]:['internal','retry']
      logger.warn('step=iam_grant_update outcome=failed reason='+reason)
      throw new HttpsError(code,'iam-grant-'+reason)
    }
  }
}

/** Fixed single endpoint; callers cannot choose a function name, project or
 * account. The runtime is intentionally supplied by the coordinated gate. */
export function makeAdminGrantCallable(options,{serviceAccount}={}){
  return onCall({region:'asia-south2',memory:'256MiB',timeoutSeconds:30,maxInstances:4,concurrency:4,
    ...(serviceAccount?{serviceAccount}:{})},adminGrantCallableHandler(options))
}
