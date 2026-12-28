import { randomUUID } from 'node:crypto'
import { digest } from './commit.mjs'
import { uuid } from './validate.mjs'
import { authorizeManagedPhoto,verifyManagedPhotoToken } from './managed-photo-auth.mjs'

const ATTEMPT_MILLIS=5*60*1000
export const MAX_MANAGED_PHOTO_ACCOUNTS=5
const safeToken=value=>typeof value==='string' && /^[A-Za-z0-9_-]{1,128}$/.test(value)
const secretValue=value=>typeof value==='string' && value.length>0 && value.length<=8192 && !/\s/.test(value)
function denied(){throw new Error('denied')}
function changed(){throw new Error('session-changed')}
const same=(a,b)=>digest(a)===digest(b)
async function actor(options) {return verifyManagedPhotoToken(options.auth,options.config,options.idToken)}
async function gate(tx,options,scope,uid) {
  return (await authorizeManagedPhoto(tx,options.db,options.config,{scope,uid,action:'manage',productId:null})).base
}
function now(options) {
  const value=(options.now??Date.now)()
  if(!Number.isSafeInteger(value) || value<0) denied()
  return value
}
function accountValid(account,scope) {
  return account?.schemaVersion===1 && account.datasetId===scope.datasetId &&
    account.epoch===scope.epoch && account.provider==='drive' && account.purpose==='live' &&
    secretValue(account.subject) && safeToken(account.folderKey) && typeof account.secretRef==='string'
}

/** Ordered, bounded list controlled by server enrollment only. Older internal
 * primary-only fixtures are read as one account, not an arbitrary query. */
export function managedAccountKeys(settings,scope) {
  if(!settings)return []
  if(settings.schemaVersion!==1||settings.datasetId!==scope.datasetId||settings.epoch!==scope.epoch||!uuid(settings.primaryAccountKey))changed()
  const keys=settings.accountKeys??[settings.primaryAccountKey]
  if(!Array.isArray(keys)||keys.length<1||keys.length>MAX_MANAGED_PHOTO_ACCOUNTS||keys[0]!==settings.primaryAccountKey||
    keys.some(key=>!uuid(key))||new Set(keys).size!==keys.length)changed()
  return keys
}

/** Only the Admin receives opaque account handles and ordered display slots.
 * No Google subject, identity, locator, token, email or secret reference. */
export async function listManagedPhotoAccounts(options,request) {
  const scope={...request.scope},uid=await actor(options)
  return options.db.runTransaction(async tx=>{
    const base=await gate(tx,options,scope,uid)
    const settings=(await tx.get(base.collection('managedPhotoSettings').doc('current'))).data()
    const keys=managedAccountKeys(settings,scope)
    const accounts=keys.length?await tx.getAll(...keys.map(key=>base.collection('managedPhotoAccounts').doc(key))):[]
    return {accounts:keys.map((key,index)=>{
      const item=accounts[index].data()
      if(!accountValid(item,scope)||typeof item.enabled!=='boolean')changed()
      return {accountKey:key,primary:index===0,enabled:item.enabled}
    })}
  })
}

/** An Admin deliberately starts a short-lived one-use connection attempt.
 * Server assigns account/attempt identity; return no secrets.
 */
export async function beginManagedPhotoEnrollment(options,request) {
  const scope={...request.scope}, uid=await actor(options)
  if ((request.accountKey!==null && !uuid(request.accountKey)) ||
      !secretValue(options.serverClientId)) denied()
  const accountKey=request.accountKey??randomUUID(), attemptId=randomUUID(), expiresAt=now(options)+ATTEMPT_MILLIS
  return options.db.runTransaction(async tx=>{
    const base=await gate(tx,options,scope,uid)
    const account=(await tx.get(base.collection('managedPhotoAccounts').doc(accountKey))).data()
    const settings=(await tx.get(base.collection('managedPhotoSettings').doc('current'))).data()
    const keys=managedAccountKeys(settings,scope)
    if(request.accountKey===null?!!account||keys.length>=MAX_MANAGED_PHOTO_ACCOUNTS:!accountValid(account,scope)||!keys.includes(accountKey))denied()
    tx.create(base.collection('managedPhotoEnrollment').doc(attemptId),{
      schemaVersion:1,scope,actorUid:uid,accountKey,expectedSubject:account?.subject??null,
      accountDigest:account?digest(account):null,expiresAt,state:'pending',
    })
    return {attemptId,serverClientId:options.serverClientId}
  })
}

/** Internal only: exchange, folder binding and Secret Manager version store are
 * trusted injected server services. The short-lived attempt is consumed before
 * one-time code exchange. Recheck Admin/scope before each side effect and in
 * final CAS. Never persist code, access token or refresh token to Firestore.
 * Failed/abandoned attempts require deliberate reconnect; pending subject
 * reservations expire, but no provider object or secret is deleted.
 */
export async function finishManagedPhotoEnrollment(options,request) {
  const scope={...request.scope},uid=await actor(options),{attemptId,code}=request
  if(!uuid(attemptId) || !secretValue(code) || typeof options.exchange!=='function' ||
      typeof options.bindFolder!=='function' || typeof options.storeSecret!=='function') denied()
  async function state(tx) {
    const base=await gate(tx,options,scope,uid),attemptRef=base.collection('managedPhotoEnrollment').doc(attemptId)
    const attempt=(await tx.get(attemptRef)).data()
    if(attempt?.schemaVersion!==1 || attempt.actorUid!==uid || !same(attempt.scope,scope) ||
        !uuid(attempt.accountKey)) denied()
    if(attempt.state==='connected') return {base,attempt,attemptRef}
    if(!Number.isSafeInteger(attempt.expiresAt) || attempt.expiresAt<now(options)) throw new Error('reconnect-required')
    const accountRef=base.collection('managedPhotoAccounts').doc(attempt.accountKey)
    const account=(await tx.get(accountRef)).data()
    if(attempt.accountDigest===null?!!account:!accountValid(account,scope)||digest(account)!==attempt.accountDigest) changed()
    return {base,attempt,attemptRef,accountRef,account}
  }
  const started=await options.db.runTransaction(async tx=>{
    const s=await state(tx)
    if(s.attempt.state==='connected') return {done:s.attempt.result}
    if(s.attempt.state!=='pending') throw new Error('reconnect-required')
    tx.update(s.attemptRef,{state:'consuming'})
    return {accountKey:s.attempt.accountKey,expectedSubject:s.attempt.expectedSubject,folderKey:s.account?.folderKey??null}
  })
  if(started.done)return started.done
  const grant=await options.exchange({code,expectedSubject:started.expectedSubject})
  if(!secretValue(grant?.subject) || !secretValue(grant.accessToken) || !secretValue(grant.refreshToken) ||
      (started.expectedSubject!==null && grant.subject!==started.expectedSubject)) denied()
  const subjectKey=digest(['managed-drive-subject-v1',grant.subject])
  if(await actor(options)!==uid) denied()
  await options.db.runTransaction(async tx=>{
    const s=await state(tx)
    if(s.attempt.state!=='consuming') changed()
    const ref=s.base.collection('managedPhotoSubjects').doc(subjectKey),prior=(await tx.get(ref)).data()
    if(prior && (prior.state==='connected' ? prior.accountKey!==started.accountKey :
        prior.state!=='reserved' || (prior.attemptId!==attemptId && prior.expiresAt>=now(options)))) throw new Error('identity-reuse')
    // Keep existing connected index during a reconnection; new grants reserve
    // the subject before creating a possibly retained folder/secret.
    if(prior?.state!=='connected') tx.set(ref,{state:'reserved',accountKey:started.accountKey,
      attemptId,expiresAt:s.attempt.expiresAt})
  })
  async function ensureReservation(tx) {
    const s=await state(tx)
    const subjectRef=s.base.collection('managedPhotoSubjects').doc(subjectKey),subject=(await tx.get(subjectRef)).data()
    if(s.attempt.state!=='consuming' || subject?.accountKey!==started.accountKey ||
        (subject.state!=='connected' && (subject.state!=='reserved'||subject.attemptId!==attemptId))) changed()
    return {...s,subjectRef}
  }
  let folderKey=started.folderKey
  if(folderKey===null) {
    if(typeof options.allocateFolderKey!=='function') denied()
    const proposed=await options.allocateFolderKey({scope,accountKey:started.accountKey,subject:grant.subject,accessToken:grant.accessToken})
    if(!safeToken(proposed)) denied()
    if(await actor(options)!==uid) denied()
    folderKey=await options.db.runTransaction(async tx=>{
      const s=await ensureReservation(tx)
      if(s.attempt.folderKey!==undefined){
        if(!safeToken(s.attempt.folderKey))changed()
        return s.attempt.folderKey
      }
      tx.update(s.attemptRef,{folderKey:proposed})
      return proposed
    })
  }
  const verifiedFolder=await options.bindFolder({scope,accountKey:started.accountKey,subject:grant.subject,
    accessToken:grant.accessToken,folderKey,existing:started.folderKey!==null})
  if(verifiedFolder!==folderKey)changed()
  if(await actor(options)!==uid) denied()
  await options.db.runTransaction(ensureReservation)
  const secretRef=await options.storeSecret({scope,accountKey:started.accountKey,subject:grant.subject,
    refreshToken:grant.refreshToken,attemptId})
  if(typeof secretRef!=='string' || !secretRef || secretRef.length>512 || /\s/.test(secretRef)) denied()
  if(await actor(options)!==uid) denied()
  return options.db.runTransaction(async tx=>{
    const s=await ensureReservation(tx)
    const settingsRef=s.base.collection('managedPhotoSettings').doc('current')
    const settings=(await tx.get(settingsRef)).data()
    const keys=managedAccountKeys(settings,scope)
    if(!keys.includes(started.accountKey)&&keys.length>=MAX_MANAGED_PHOTO_ACCOUNTS)changed()
    const nextKeys=keys.includes(started.accountKey)?keys:[...keys,started.accountKey]
    const result={status:'connected',accountKey:started.accountKey}
    if(!settings)tx.create(settingsRef,{schemaVersion:1,datasetId:scope.datasetId,epoch:scope.epoch,primaryAccountKey:started.accountKey,accountKeys:nextKeys})
    else tx.update(settingsRef,{accountKeys:nextKeys})
    tx.set(s.accountRef,{...s.account,schemaVersion:1,datasetId:scope.datasetId,epoch:scope.epoch,
      provider:'drive',purpose:'live',subject:grant.subject,folderKey,secretRef,enabled:true})
    tx.set(s.subjectRef,{state:'connected',accountKey:started.accountKey})
    tx.update(s.attemptRef,{state:'connected',result})
    return result
  })
}
