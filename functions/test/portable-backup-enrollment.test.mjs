import test from 'node:test'
import assert from 'node:assert/strict'
import {createHash} from 'node:crypto'
import {makePortableBackupPlan,requiredBackupObjects} from '../src/portable-backup.mjs'
import {makePortableBackupService} from '../src/portable-backup-service.mjs'
import {memoryStore} from './memory-store.mjs'
import {beginPortableBackupEnrollment,finishPortableBackupEnrollment,listPortableBackupAccounts,disablePortableBackupAccount,resolvePortableBackupCredential} from '../src/portable-backup-enrollment.mjs'
const scope={projectId:'demo-bikepart',shopId:'shop'}
function fixture(){
  const db=memoryStore(),shop='shops/shop',secrets=new Map();let binds=0,exchanges=0,subject='google-user'
  db.rows.set(shop+'/members/admin',{active:true,role:'admin'});db.rows.set(shop+'/members/staff',{active:true,role:'staff'})
  const options={db,auth:{app:{options:{projectId:scope.projectId}},verifyIdToken:async id=>({uid:id,aud:scope.projectId})},config:scope,idToken:'admin',serverClientId:'fake-client',now:()=>1000,
    exchange:async()=>{exchanges++;return {subject,accessToken:'fake-access',refreshToken:'fake-refresh'}},
    allocateFolderKey:async()=> 'reserved-folder',bindFolder:async({folderKey,purpose})=>{assert.equal(purpose,'backup');binds++;return folderKey},
    secretStore:{store:async request=>{assert.equal(request.purpose,'backup');const ref='fake-secret-'+request.accountKey;secrets.set(ref,request);return ref},
      read:async request=>{assert.equal(request.purpose,'backup');const stored=secrets.get(request.secretRef);assert.equal(stored.subject,request.subject);return stored.refreshToken}},
    refresh:async({refreshToken,expectedSubject})=>{assert.equal(refreshToken,'fake-refresh');return {subject:expectedSubject,accessToken:'fresh-access'}}}
  return {db,shop,options,counts:()=>({binds,exchanges}),subject:value=>{subject=value}}
}
test('backup-purpose consent is separately enrolled, shop-level and current Admin only',async()=>{
  const f=fixture(),o=f.options;await assert.rejects(beginPortableBackupEnrollment({...o,idToken:'staff'},{scope,accountKey:null}),/denied/)
  const attempt=await beginPortableBackupEnrollment(o,{scope,accountKey:null});assert.deepEqual(Object.keys(attempt).sort(),['attemptId','serverClientId'])
  const account=await finishPortableBackupEnrollment(o,{scope,attemptId:attempt.attemptId,code:'one-use-code'});assert.deepEqual(Object.keys(account).sort(),['accountKey','enabled'])
  assert.deepEqual(await finishPortableBackupEnrollment(o,{scope,attemptId:attempt.attemptId,code:'one-use-code'}),account)
  assert.deepEqual(f.counts(),{binds:1,exchanges:1})
  assert.deepEqual(await listPortableBackupAccounts(o,{scope}),{accounts:[account]})
  const stored=f.db.rows.get(f.shop+'/portableBackupAccounts/'+account.accountKey);assert.equal(stored.purpose,'backup');assert.equal(stored.authorizationRevision,1);assert.equal(stored.folderKey,'reserved-folder')
  assert.ok(!JSON.stringify([...f.db.rows]).includes('fake-refresh'));assert.ok(!JSON.stringify([...f.db.rows]).includes('one-use-code'))
  const resolved=await resolvePortableBackupCredential(o,{scope,accountKey:account.accountKey});assert.deepEqual(await resolved.credential(),{subject:'google-user',accessToken:'fresh-access'})
  f.db.rows.set(f.shop+'/members/admin',{active:false,role:'admin'});await assert.rejects(resolved.credential(),/denied/)
})
test('reconnect keeps exact folder and subject, fences old credential after consent revision',async()=>{
  const f=fixture(),o=f.options;const a=await beginPortableBackupEnrollment(o,{scope,accountKey:null}),account=await finishPortableBackupEnrollment(o,{scope,attemptId:a.attemptId,code:'code'})
  const prior=await resolvePortableBackupCredential(o,{scope,accountKey:account.accountKey})
  const reconnect=await beginPortableBackupEnrollment(o,{scope,accountKey:account.accountKey});await finishPortableBackupEnrollment(o,{scope,attemptId:reconnect.attemptId,code:'new-code'})
  assert.equal(f.db.rows.get(f.shop+'/portableBackupAccounts/'+account.accountKey).authorizationRevision,2);await assert.rejects(prior.credential(),/session-changed/)
  f.subject('different');const wrong=await beginPortableBackupEnrollment(o,{scope,accountKey:account.accountKey});await assert.rejects(finishPortableBackupEnrollment(o,{scope,attemptId:wrong.attemptId,code:'wrong'}),/denied/)
  const fresh=await beginPortableBackupEnrollment(o,{scope,accountKey:null});f.subject('google-user');await assert.rejects(finishPortableBackupEnrollment(o,{scope,attemptId:fresh.attemptId,code:'reuse'}),/identity-reuse/)
})

test('trusted job facade resolves exact independent account and resumes immutable object writes without leaking provider state',async()=>{
  const f=fixture(),o=f.options,objects=new Map();let n=0
  const limits={maxSnapshotBytes:1000000,maxPhotoReferences:10,maxManifestBytes:100000}
  const service=makePortableBackupService({...o,limits,adapterFactory:async resolved=>{
    assert.equal(resolved.backupScope.folderKey,'reserved-folder');assert.equal((await resolved.credential()).accessToken,'fresh-access')
    return {allocateObjectKey:async()=>`object-${++n}`,putIfAbsent:async({location,openSource})=>{if(objects.has(location.objectKey))return;const parts=[];for await(const part of await openSource())parts.push(part);objects.set(location.objectKey,Buffer.concat(parts))},openRead:async({location})=>[objects.get(location.objectKey)]}
  }})
  const attempt=await service.beginEnrollment({scope,accountKey:null}),account=await service.finishEnrollment({scope,attemptId:attempt.attemptId,code:'code'})
  const source={...scope,datasetId:'11111111-1111-4111-8111-111111111111',epoch:'22222222-2222-4222-8222-222222222222'}
  f.db.rows.set(f.shop+'/sync/live',{state:'active',schemaVersion:2,minimumClientProtocol:2,datasetId:source.datasetId,epoch:source.epoch})
  f.db.rows.set(f.shop+'/liveGenerations/'+source.epoch+'/managedPhotoProtocol/current',{state:'active',schemaVersion:1,datasetId:source.datasetId,epoch:source.epoch})
  const data=Buffer.from('synthetic business snapshot'),ref={sha256:createHash('sha256').update(data).digest('hex'),sizeBytes:data.length}
  const input={source,capture:{captureId:'33333333-3333-4333-8333-333333333333',revision:'1',capturedAt:'123',archiveVersion:3,roomVersion:1,roomIdentity:'9402e4560dbc999352e65b901f1f436a'},destination:{provider:'drive',accountKey:account.accountKey,folderKey:'reserved-folder'},snapshot:ref,photoSets:[]}
  const plan=makePortableBackupPlan(input,limits);await assert.rejects(service.reserve(makePortableBackupPlan({...input,destination:{...input.destination,folderKey:'wrong'}},limits)),/denied/)
  assert.deepEqual(await service.reserve(plan),{status:'pending',verifiedPins:0,totalPins:1})
  const object=requiredBackupObjects(plan,limits)[0]
  const result=await service.upload(plan,{kind:object.kind,reference:object.reference},async()=>[data]);assert.deepEqual(result,{status:'verified',kind:object.kind,reference:object.reference})
  assert.deepEqual(await service.upload(plan,{kind:object.kind,reference:object.reference},async()=>{throw Error('no upload required')}),result)
  assert.deepEqual(await service.complete(plan),{status:'complete',captureId:plan.capture.captureId,planDigest:plan.planDigest});assert.equal(n,2)
})

test('Admin can suspend backup account without deleting pins, folder or credential; reconnect is explicit',async()=>{
  const f=fixture(),o=f.options,a=await beginPortableBackupEnrollment(o,{scope,accountKey:null}),account=await finishPortableBackupEnrollment(o,{scope,attemptId:a.attemptId,code:'code'})
  const before=await resolvePortableBackupCredential(o,{scope,accountKey:account.accountKey})
  await assert.rejects(disablePortableBackupAccount({...o,idToken:'staff'},{scope,accountKey:account.accountKey}),/denied/)
  assert.deepEqual(await disablePortableBackupAccount(o,{scope,accountKey:account.accountKey}),{accountKey:account.accountKey,enabled:false})
  assert.deepEqual(await disablePortableBackupAccount(o,{scope,accountKey:account.accountKey}),{accountKey:account.accountKey,enabled:false})
  const stored=f.db.rows.get(f.shop+'/portableBackupAccounts/'+account.accountKey);assert.equal(stored.authorizationRevision,2);assert.equal(stored.folderKey,'reserved-folder');assert.ok(stored.secretRef)
  await assert.rejects(before.credential(),/denied|session-changed/)
  assert.deepEqual(await listPortableBackupAccounts(o,{scope}),{accounts:[{accountKey:account.accountKey,enabled:false}]})
  const reconnect=await beginPortableBackupEnrollment(o,{scope,accountKey:account.accountKey});await finishPortableBackupEnrollment(o,{scope,attemptId:reconnect.attemptId,code:'reconnect'});assert.equal(f.db.rows.get(f.shop+'/portableBackupAccounts/'+account.accountKey).authorizationRevision,3)
})

test('short-lived provider credential reuse still checks authorization revision on every request',async()=>{
  const f=fixture(),o=f.options,a=await beginPortableBackupEnrollment(o,{scope,accountKey:null}),account=await finishPortableBackupEnrollment(o,{scope,attemptId:a.attemptId,code:'code'})
  let now=1000,refreshes=0
  const resolved=await resolvePortableBackupCredential({...o,now:()=>now,refresh:async({expectedSubject})=>({subject:expectedSubject,accessToken:'fresh-'+(++refreshes),expiresIn:600})},{scope,accountKey:account.accountKey})
  assert.equal((await resolved.credential()).accessToken,'fresh-1');assert.equal((await resolved.credential()).accessToken,'fresh-1');assert.equal(refreshes,1)
  now+=60000;assert.equal((await resolved.credential()).accessToken,'fresh-2')
  await disablePortableBackupAccount(o,{scope,accountKey:account.accountKey});await assert.rejects(resolved.credential(),/denied|session-changed/);assert.equal(refreshes,2)
})
