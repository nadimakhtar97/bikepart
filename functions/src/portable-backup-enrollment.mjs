import {randomUUID} from 'node:crypto'
import {digest} from './commit.mjs'
import {verifyManagedPhotoToken} from './managed-photo-auth.mjs'
import {uuid} from './validate.mjs'
const AGE=5*60*1000,MAX_ACCOUNTS=5
const token=v=>typeof v==='string'&&/^[A-Za-z0-9_-]{1,128}$/.test(v)
const secret=v=>typeof v==='string'&&v.length>0&&v.length<=8192&&!/\s/.test(v)
const fail=code=>{throw Error(code)}
const actor=options=>verifyManagedPhotoToken(options.auth,options.config,options.idToken)
const same=(a,b)=>digest(a)===digest(b)
function checkedScope(options,scope){
  if(!scope||Object.keys(scope).length!==2||!token(scope.projectId)||!token(scope.shopId)||scope.projectId!==options.config?.projectId||scope.shopId!==options.config?.shopId)fail('denied')
  return {projectId:scope.projectId,shopId:scope.shopId}
}
function now(options){const t=(options.now??Date.now)();if(!Number.isSafeInteger(t)||t<0)fail('denied');return t}
async function gate(tx,options,scope,uid){
  const shop=options.db.doc('shops/'+scope.shopId),member=(await tx.get(shop.collection('members').doc(uid))).data()
  if(member?.active!==true||member.role!=='admin')fail('denied');return shop
}
function valid(account,scope){return account?.schemaVersion===1&&account.projectId===scope.projectId&&account.shopId===scope.shopId&&account.provider==='drive'&&account.purpose==='backup'&&secret(account.subject)&&token(account.folderKey)&&typeof account.secretRef==='string'&&account.secretRef.length<=512&&typeof account.enabled==='boolean'&&Number.isSafeInteger(account.authorizationRevision)&&account.authorizationRevision>0}
async function settings(tx,shop){
  const ref=shop.collection('portableBackupSettings').doc('current'),value=(await tx.get(ref)).data()
  if(!value)return {ref,keys:[]}
  if(value.schemaVersion!==1||!Array.isArray(value.accountKeys)||value.accountKeys.length>MAX_ACCOUNTS||value.accountKeys.some(key=>!uuid(key))||new Set(value.accountKeys).size!==value.accountKeys.length)fail('session-changed')
  return {ref,keys:value.accountKeys}
}
async function stillActor(options,uid){if(await actor(options)!==uid)fail('denied')}
/** Separate explicit backup consent. Shop-scoped, not tied to live generation;
 * returns opaque UI identity only. No live grant or existing live consent reused.
 */
export async function listPortableBackupAccounts(options,request){
  const scope=checkedScope(options,request.scope),uid=await actor(options)
  return options.db.runTransaction(async tx=>{
    const shop=await gate(tx,options,scope,uid),{keys}=await settings(tx,shop)
    const rows=keys.length?await tx.getAll(...keys.map(key=>shop.collection('portableBackupAccounts').doc(key))):[]
    return {accounts:keys.map((accountKey,i)=>{const account=rows[i].data();if(!valid(account,scope))fail('session-changed');return {accountKey,enabled:account.enabled}})}
  })
}
export async function beginPortableBackupEnrollment(options,request){
  const scope=checkedScope(options,request.scope),uid=await actor(options)
  if((request.accountKey!==null&&!uuid(request.accountKey))||!secret(options.serverClientId))fail('denied')
  const accountKey=request.accountKey??randomUUID(),attemptId=randomUUID()
  return options.db.runTransaction(async tx=>{
    const shop=await gate(tx,options,scope,uid),{keys}=await settings(tx,shop)
    const account=(await tx.get(shop.collection('portableBackupAccounts').doc(accountKey))).data()
    if(request.accountKey===null?(account||keys.length>=MAX_ACCOUNTS):(!valid(account,scope)||!keys.includes(accountKey)))fail('denied')
    tx.create(shop.collection('portableBackupEnrollments').doc(attemptId),{schemaVersion:1,scope,actorUid:uid,accountKey,
      priorDigest:account?digest(account):null,expectedSubject:account?.subject??null,state:'pending',expiresAt:now(options)+AGE})
    return {attemptId,serverClientId:options.serverClientId}
  })
}
export async function finishPortableBackupEnrollment(options,request){
  const scope=checkedScope(options,request.scope),uid=await actor(options),{attemptId,code}=request
  if(!uuid(attemptId)||!secret(code)||typeof options.exchange!=='function'||typeof options.allocateFolderKey!=='function'||typeof options.bindFolder!=='function'||typeof options.secretStore?.store!=='function')fail('denied')
  async function state(tx){
    const shop=await gate(tx,options,scope,uid),attemptRef=shop.collection('portableBackupEnrollments').doc(attemptId),attempt=(await tx.get(attemptRef)).data()
    if(attempt?.schemaVersion!==1||attempt.actorUid!==uid||!same(attempt.scope,scope)||!uuid(attempt.accountKey))fail('denied')
    if(attempt.state==='connected')return {shop,attemptRef,attempt}
    if(!Number.isSafeInteger(attempt.expiresAt)||attempt.expiresAt<now(options))fail('reconnect-required')
    const accountRef=shop.collection('portableBackupAccounts').doc(attempt.accountKey),account=(await tx.get(accountRef)).data()
    if(attempt.priorDigest===null?!!account:!valid(account,scope)||digest(account)!==attempt.priorDigest)fail('session-changed')
    return {shop,attemptRef,attempt,accountRef,account}
  }
  const started=await options.db.runTransaction(async tx=>{const s=await state(tx);if(s.attempt.state==='connected')return {done:s.attempt.result};if(s.attempt.state!=='pending')fail('reconnect-required');tx.update(s.attemptRef,{state:'consuming'});return {accountKey:s.attempt.accountKey,subject:s.attempt.expectedSubject,folderKey:s.account?.folderKey??null}})
  if(started.done)return started.done
  const grant=await options.exchange({code,expectedSubject:started.subject,purpose:'backup'})
  if(!secret(grant?.subject)||!secret(grant.accessToken)||!secret(grant.refreshToken)||(started.subject!==null&&grant.subject!==started.subject))fail('denied')
  const subjectId=digest(['portable-backup-subject-v1',grant.subject])
  await stillActor(options,uid)
  await options.db.runTransaction(async tx=>{
    const s=await state(tx);if(s.attempt.state!=='consuming')fail('session-changed')
    const subjectRef=s.shop.collection('portableBackupSubjects').doc(subjectId),prior=(await tx.get(subjectRef)).data()
    if(prior&&(prior.state==='connected'?prior.accountKey!==started.accountKey:prior.state!=='reserved'||(prior.attemptId!==attemptId&&prior.expiresAt>=now(options))))fail('identity-reuse')
    if(prior?.state!=='connected')tx.set(subjectRef,{state:'reserved',accountKey:started.accountKey,attemptId,expiresAt:s.attempt.expiresAt})
  })
  async function reserved(tx){
    const s=await state(tx),subjectRef=s.shop.collection('portableBackupSubjects').doc(subjectId),subject=(await tx.get(subjectRef)).data()
    if(s.attempt.state!=='consuming'||subject?.accountKey!==started.accountKey||(subject.state!=='connected'&&(subject.state!=='reserved'||subject.attemptId!==attemptId)))fail('session-changed')
    return {...s,subjectRef}
  }
  const auth={scope,accountKey:started.accountKey,purpose:'backup',subject:grant.subject,accessToken:grant.accessToken}
  let folderKey=started.folderKey
  if(!folderKey){
    await stillActor(options,uid);await options.db.runTransaction(reserved)
    const proposed=await options.allocateFolderKey(auth);if(!token(proposed))fail('verification-failed')
    await stillActor(options,uid);folderKey=await options.db.runTransaction(async tx=>{const s=await reserved(tx);if(s.attempt.folderKey)return s.attempt.folderKey;tx.update(s.attemptRef,{folderKey:proposed});return proposed})
  }
  await stillActor(options,uid);await options.db.runTransaction(reserved)
  if(await options.bindFolder({...auth,folderKey,existing:started.folderKey!==null})!==folderKey)fail('verification-failed')
  await stillActor(options,uid);await options.db.runTransaction(reserved)
  const secretRef=await options.secretStore.store({scope,accountKey:started.accountKey,purpose:'backup',subject:grant.subject,refreshToken:grant.refreshToken})
  if(typeof secretRef!=='string'||!secretRef||secretRef.length>512||secretRef===grant.accessToken||secretRef===grant.refreshToken)fail('verification-failed')
  await stillActor(options,uid)
  return options.db.runTransaction(async tx=>{
    const s=await reserved(tx),{ref,keys}=await settings(tx,s.shop)
    if(!s.account&&keys.length>=MAX_ACCOUNTS)fail('denied')
    const authorizationRevision=(s.account?.authorizationRevision??0)+1
    if(!Number.isSafeInteger(authorizationRevision))fail('session-changed')
    const record={schemaVersion:1,...scope,provider:'drive',purpose:'backup',subject:grant.subject,folderKey,secretRef,enabled:true,authorizationRevision}
    const result={accountKey:started.accountKey,enabled:true}
    tx.set(s.accountRef,record);if(!s.account)tx.set(ref,{schemaVersion:1,accountKeys:[...keys,started.accountKey]})
    tx.set(s.subjectRef,{state:'connected',accountKey:started.accountKey});tx.update(s.attemptRef,{state:'connected',result});return result
  })
}
/** Trusted internal resolver: pinned account revision and Google subject; each
 * acquisition checks current Admin and exact authorization before/after secret
 * read and refresh. Never return this closure or tokens to client responses. */
export async function resolvePortableBackupCredential(options,request){
  const scope=checkedScope(options,request.scope),uid=await actor(options),{accountKey}=request
  if(!uuid(accountKey)||typeof options.secretStore?.read!=='function'||typeof options.refresh!=='function')fail('denied')
  async function read(){await stillActor(options,uid);return options.db.runTransaction(async tx=>{const shop=await gate(tx,options,scope,uid),account=(await tx.get(shop.collection('portableBackupAccounts').doc(accountKey))).data();if(!valid(account,scope)||!account.enabled)fail('denied');return account})}
  const pinned=await read()
  async function fence(){if(!same(await read(),pinned))fail('session-changed')}
  // In-memory only, at most one minute and never past provider expiration.
  // Every use rechecks current role and exact credential authorization record.
  let cached=null
  return {backupScope:{...scope,provider:'drive',accountKey,folderKey:pinned.folderKey},subject:pinned.subject,authorizationRevision:pinned.authorizationRevision,
    credential:async()=>{
      await fence();if(cached&&now(options)<cached.expiresAt)return {...cached.grant}
      const refreshToken=await options.secretStore.read({scope,accountKey,purpose:'backup',subject:pinned.subject,secretRef:pinned.secretRef});if(!secret(refreshToken))fail('denied')
      await fence();const grant=await options.refresh({refreshToken,expectedSubject:pinned.subject,purpose:'backup'});if(grant?.subject!==pinned.subject||!secret(grant.accessToken))fail('denied')
      await fence();const value={subject:pinned.subject,accessToken:grant.accessToken}
      const ttl=Number.isSafeInteger(grant.expiresIn)?Math.max(0,Math.min(60000,(grant.expiresIn-30)*1000)):0
      cached=ttl?{grant:value,expiresAt:now(options)+ttl}:null;return {...value}
    }}
}

/** Stop future backup credential use without destroying any recovery point,
 * provider folder or secret. Re-enable requires a new explicit consent attempt.
 */
export async function disablePortableBackupAccount(options,request){
  const scope=checkedScope(options,request.scope),uid=await actor(options),{accountKey}=request
  if(!uuid(accountKey))fail('denied')
  return options.db.runTransaction(async tx=>{
    const shop=await gate(tx,options,scope,uid),ref=shop.collection('portableBackupAccounts').doc(accountKey),account=(await tx.get(ref)).data()
    if(!valid(account,scope))fail('denied')
    if(account.enabled){const authorizationRevision=account.authorizationRevision+1;if(!Number.isSafeInteger(authorizationRevision))fail('session-changed');tx.update(ref,{enabled:false,authorizationRevision})}
    return {accountKey,enabled:false}
  })
}
