import test from 'node:test'
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { memoryStore } from './memory-store.mjs'
import { beginManagedPhotoEnrollment,finishManagedPhotoEnrollment,listManagedPhotoAccounts } from '../src/managed-photo-enrollment.mjs'

function fixture() {
  const db=memoryStore(),scope={projectId:'demo-bikepart-permissions',shopId:'synthetic',datasetId:randomUUID(),epoch:randomUUID()}
  const config={projectId:scope.projectId,shopId:scope.shopId}
  const shop='shops/'+scope.shopId,base=shop+'/liveGenerations/'+scope.epoch
  db.rows.set(shop+'/sync/live',{state:'active',schemaVersion:2,minimumClientProtocol:2,datasetId:scope.datasetId,epoch:scope.epoch})
  db.rows.set(shop+'/members/admin',{active:true,role:'admin'})
  db.rows.set(shop+'/members/staff',{active:true,role:'staff'})
  db.rows.set(base+'/managedPhotoProtocol/current',{schemaVersion:1,state:'active',datasetId:scope.datasetId,epoch:scope.epoch})
  const auth={app:{options:{projectId:scope.projectId}},verifyIdToken:async token=>({uid:token,aud:scope.projectId})}
  const effects={exchange:0,folder:0,secret:0}
  const options={db,config,auth,idToken:'admin',serverClientId:'client.synthetic',now:()=>1000,
    exchange:async({expectedSubject})=>{effects.exchange++;return {subject:expectedSubject??'google-subject',accessToken:'fake-access',refreshToken:'fake-refresh'}},
    allocateFolderKey:async()=> 'folder-id',
    bindFolder:async({folderKey,existing})=>{effects.folder++;if(!existing)assert.ok([...db.rows].some(([key,data])=>key.includes('/managedPhotoEnrollment/')&&data.state==='consuming'&&data.folderKey===folderKey),'folder must be reserved durably before create');return folderKey},
    storeSecret:async args=>{effects.secret++;assert.equal(args.refreshToken,'fake-refresh');return 'secret-version-ref'},
  }
  return {db,scope,shop,base,options,effects}
}
test('explicit Admin enrollment one-use attempt, provider subject and secret ref only in server registry',async()=>{
  const f=fixture()
  const attempt=await beginManagedPhotoEnrollment(f.options,{scope:f.scope,accountKey:null})
  assert.deepEqual(Object.keys(attempt).sort(),['attemptId','serverClientId'])
  const result=await finishManagedPhotoEnrollment(f.options,{scope:f.scope,attemptId:attempt.attemptId,code:'auth-code'})
  assert.deepEqual(Object.keys(result).sort(),['accountKey','status'])
  assert.equal(result.status,'connected')
  const account=f.db.rows.get(f.base+'/managedPhotoAccounts/'+result.accountKey)
  assert.equal(account.subject,'google-subject');assert.equal(account.secretRef,'secret-version-ref')
  assert.equal(account.folderKey,'folder-id');assert.equal(account.enabled,true)
  assert.equal(JSON.stringify([...f.db.rows]).includes('fake-refresh'),false)
  assert.equal(JSON.stringify([...f.db.rows]).includes('fake-access'),false)
  assert.equal(JSON.stringify([...f.db.rows]).includes('auth-code'),false)
  assert.deepEqual(await finishManagedPhotoEnrollment(f.options,{scope:f.scope,attemptId:attempt.attemptId,code:'different-code'}),result)
  assert.deepEqual(f.effects,{exchange:1,folder:1,secret:1})
})
test('wrong role, actor, scope, expiry and revocation prevent connection side effects',async()=>{
  const f=fixture()
  await assert.rejects(beginManagedPhotoEnrollment({...f.options,idToken:'staff'},{scope:f.scope,accountKey:null}),/denied/)
  const attempt=await beginManagedPhotoEnrollment(f.options,{scope:f.scope,accountKey:null})
  await assert.rejects(finishManagedPhotoEnrollment({...f.options,idToken:'staff'},{scope:f.scope,attemptId:attempt.attemptId,code:'code'}),/denied/)
  await assert.rejects(finishManagedPhotoEnrollment({...f.options,now:()=>999999},{scope:f.scope,attemptId:attempt.attemptId,code:'code'}),/reconnect-required/)
  assert.deepEqual(f.effects,{exchange:0,folder:0,secret:0})
  const pending=await beginManagedPhotoEnrollment(f.options,{scope:f.scope,accountKey:null})
  f.options.exchange=async()=>{f.db.rows.get(f.shop+'/members/admin').active=false;return {subject:'google-subject',accessToken:'fake-access',refreshToken:'fake-refresh'}}
  await assert.rejects(finishManagedPhotoEnrollment(f.options,{scope:f.scope,attemptId:pending.attemptId,code:'code'}),/denied/)
  assert.equal(f.effects.folder,0);assert.equal(f.effects.secret,0)
})
test('reconnect binds same subject and same existing folder; duplicate new subject blocked',async()=>{
  const f=fixture(),a=await beginManagedPhotoEnrollment(f.options,{scope:f.scope,accountKey:null})
  const connected=await finishManagedPhotoEnrollment(f.options,{scope:f.scope,attemptId:a.attemptId,code:'code'})
  const b=await beginManagedPhotoEnrollment(f.options,{scope:f.scope,accountKey:null})
  await assert.rejects(finishManagedPhotoEnrollment(f.options,{scope:f.scope,attemptId:b.attemptId,code:'code'}),/identity-reuse/)
  const c=await beginManagedPhotoEnrollment(f.options,{scope:f.scope,accountKey:connected.accountKey})
  f.options.exchange=async ({expectedSubject})=>{assert.equal(expectedSubject,'google-subject');return {subject:'wrong-subject',accessToken:'fake-access',refreshToken:'fake-refresh'}}
  await assert.rejects(finishManagedPhotoEnrollment(f.options,{scope:f.scope,attemptId:c.attemptId,code:'code'}),/denied/)
  assert.equal(f.effects.folder,1)
})

test('account list is ordered, Admin-only and contains no provider identity, locator or secret',async()=>{
  const f=fixture()
  assert.deepEqual(await listManagedPhotoAccounts(f.options,{scope:f.scope}),{accounts:[]})
  const first=await beginManagedPhotoEnrollment(f.options,{scope:f.scope,accountKey:null})
  const primary=await finishManagedPhotoEnrollment(f.options,{scope:f.scope,attemptId:first.attemptId,code:'first-code'})
  f.options.exchange=async()=>({subject:'secondary-google-subject',accessToken:'fake-access',refreshToken:'fake-refresh'})
  const second=await beginManagedPhotoEnrollment(f.options,{scope:f.scope,accountKey:null})
  const secondary=await finishManagedPhotoEnrollment(f.options,{scope:f.scope,attemptId:second.attemptId,code:'second-code'})
  assert.deepEqual(await listManagedPhotoAccounts(f.options,{scope:f.scope}),{accounts:[
    {accountKey:primary.accountKey,primary:true,enabled:true},{accountKey:secondary.accountKey,primary:false,enabled:true}]})
  await assert.rejects(listManagedPhotoAccounts({...f.options,idToken:'staff'},{scope:f.scope}),/denied/)
  await assert.rejects(beginManagedPhotoEnrollment(f.options,{scope:f.scope,accountKey:randomUUID()}),/denied/)
  const keys=f.db.rows.get(f.base+'/managedPhotoSettings/current').accountKeys
  while(keys.length<5)keys.push(randomUUID())
  await assert.rejects(beginManagedPhotoEnrollment(f.options,{scope:f.scope,accountKey:null}),/denied/)
})
