import test from 'node:test'
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { getAuth } from 'firebase-admin/auth'
import { initializeApp } from 'firebase-admin/app'
import { db,fixture,project } from './helpers.mjs'
import { catalogTestTransaction } from './helpers.mjs'
import { processRequest } from '../src/process-request.mjs'
import { assetReference } from '../src/managed-photo-assets.mjs'
import { makeManagedPhotoMoveJobs } from '../src/managed-photo-move-jobs.mjs'
import { makeManagedPhotoCapacityOperations } from '../src/managed-photo-capacity-registry.mjs'

assert.match(process.env.FIRESTORE_EMULATOR_HOST??'',/^(127\.0\.0\.1|localhost):\d+$/)
assert.match(process.env.FIREBASE_AUTH_EMULATOR_HOST??'',/^(127\.0\.0\.1|localhost):\d+$/)
async function setup(count,limit) {
  const f=await fixture(),create=f.req()
  assert.equal((await catalogTestTransaction(db,f.shopId,create)).status,'applied')
  const productId=create.changes[0].recordKey.slice(9),scope={projectId:project,shopId:f.shopId,datasetId:f.datasetId,epoch:f.epoch}
  const auth=getAuth(initializeApp({projectId:project},randomUUID())),config={projectId:project,shopId:f.shopId}
  async function role(role){
    const email=randomUUID()+'@example.test',password='synthetic-only-password'
    const {uid}=await auth.createUser({email,password})
    await db.doc('shops/'+f.shopId+'/members/'+uid).set({active:true,role,permissions:[]})
    const response=await fetch('http://'+process.env.FIREBASE_AUTH_EMULATOR_HOST+'/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=fake',
      {method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({email,password,returnSecureToken:true})})
    assert.equal(response.status,200)
    return {uid,idToken:(await response.json()).idToken}
  }
  const admin=await role('admin'),staff=await role('staff'),keys=Array.from({length:count},()=>randomUUID())
  await f.base.collection('managedPhotoProtocol').doc('current').set({schemaVersion:1,state:'active',datasetId:f.datasetId,epoch:f.epoch})
  await f.base.collection('managedPhotoSettings').doc('current').set({schemaVersion:1,datasetId:f.datasetId,epoch:f.epoch,primaryAccountKey:keys[0],accountKeys:keys})
  for(const key of keys)await f.base.collection('managedPhotoAccounts').doc(key).set({schemaVersion:1,datasetId:f.datasetId,epoch:f.epoch,purpose:'live',provider:'fake',folderKey:'synthetic-'+key,subject:'subject-'+key,enabled:true})
  const objects=new Map(),writes=[],hooks={}
  const keyFor=l=>l.accountKey+':'+l.objectKey
  const adapterFor=async(_,scope,uid,productId,action,key,{destination})=>({
    provider:'fake',quota:async()=>{if(hooks.quota)await hooks.quota();return {limitBytes:String(limit),usageBytes:'0'}},
    allocateObjectKey:async()=>randomUUID(),
    putIfAbsent:async(_,target,reference,op,bytes,id)=>{const locator={...target,objectKey:id??op}
      if(!objects.has(keyFor(locator)))objects.set(keyFor(locator),Buffer.from(bytes))
      writes.push(locator);if(hooks.write)await hooks.write(locator);return locator},
    read:async(_,locator)=>Buffer.from(objects.get(keyFor(locator))),
  })
  const operations=makeManagedPhotoCapacityOperations({db,auth,config,adapterFor,capacityPolicy:{headroomBytes:'0',budgetBytes:String(limit)}})
  const req=bytes=>({scope,productId,operationId:randomUUID(),bytes,reference:assetReference(bytes)})
  return {...f,scope,auth,config,admin,staff,keys,objects,writes,hooks,operations,req,keyFor}
}
function barrier(n){
  let count=0,release
  const ready=new Promise(resolve=>{release=resolve})
  return async()=>{if(++count===n)release();await ready}
}

test('actual Firestore reservation contention admits only one distinct upload against one-account capacity',async()=>{
  const f=await setup(1,70),a=f.req(Buffer.alloc(60,1)),b=f.req(Buffer.alloc(60,2))
  f.hooks.quota=barrier(2)
  const results=await Promise.allSettled([f.operations.upload(f.admin,a,f.admin.uid),f.operations.upload(f.admin,b,f.admin.uid)])
  assert.equal(results.filter(r=>r.status==='fulfilled').length,1)
  assert.match(results.find(r=>r.status==='rejected').reason.message,/capacity-exhausted/)
  assert.equal(f.writes.length,1)
  const ledger=(await f.base.collection('managedPhotoCapacity').doc(f.keys[0]).get()).data()
  assert.equal(ledger.committedBytes,'60');assert.equal(ledger.reservedBytes,'0')
  assert.equal((await f.base.collection('managedPhotoAssets').get()).size,1)
})

test('actual Firestore relocation CAS: one concurrent target wins, both copies retained, private ledger/retention deny clients',async()=>{
  const f=await setup(3,1000),u=f.req(Buffer.alloc(60,3))
  await f.operations.upload(f.admin,u,f.admin.uid)
  const asset=f.base.collection('managedPhotoAssets').doc(u.reference.sha256),before=(await asset.get()).data()
  const move=key=>({scope:f.scope,reference:u.reference,operationId:randomUUID(),destinationAccountKey:key,expectedLocationRevision:1})
  const pause=barrier(2)
  f.hooks.write=async location=>{if(location.accountKey!==f.keys[0])await pause()}
  const results=await Promise.allSettled([f.operations.move(f.admin,move(f.keys[1]),f.admin.uid),f.operations.move(f.admin,move(f.keys[2]),f.admin.uid)])
  assert.equal(results.filter(r=>r.status==='fulfilled').length,1)
  assert.match(results.find(r=>r.status==='rejected').reason.message,/session-changed/)
  const after=(await asset.get()).data()
  assert.equal(after.locationRevision,2)
  assert.deepEqual(after.reference,before.reference)
  assert.equal(f.objects.size,3)
  const retained=f.base.collection('managedPhotoRetainedLocations').doc(u.reference.sha256+'-1')
  assert.deepEqual((await retained.get()).data().location,before.location)
  const loser=f.keys.slice(1).find(key=>key!==after.location.accountKey)
  assert.equal((await f.base.collection('managedPhotoCapacity').doc(loser).get()).data().reservedBytes,'60')
  for(const who of [f.admin,f.staff])for(const ref of [retained,f.base.collection('managedPhotoCapacity').doc(f.keys[0])]){
    const url='http://'+process.env.FIRESTORE_EMULATOR_HOST+'/v1/projects/'+project+'/databases/(default)/documents/'+ref.path
    assert.equal((await fetch(url,{headers:{Authorization:'Bearer '+who.idToken}})).status,403)
    assert.equal((await fetch(url,{method:'PATCH',headers:{Authorization:'Bearer '+who.idToken,'Content-Type':'application/json'},body:'{"fields":{"foo":{"booleanValue":true}}}'})).status,403)
  }
})

test('actual Firestore bounded asset/job query, explicit selection and concurrent lease; direct client job denied',async()=>{
  const f=await setup(2,1000),a=f.req(Buffer.alloc(60,1)),b=f.req(Buffer.alloc(60,2))
  await f.operations.upload(f.admin,a,f.admin.uid);await f.operations.upload(f.admin,b,f.admin.uid)
  const jobs=makeManagedPhotoMoveJobs({db,auth:f.auth,config:f.config,capacity:f.operations}),operationId=randomUUID()
  const r={scope:f.scope,sourceAccountKey:f.keys[0],destinationAccountKey:f.keys[1],operationId,afterSha256:null,limit:1}
  const p=await jobs.preview(f.admin,r),req={scope:f.scope,jobId:operationId}
  assert.equal(p.assetCount,1);assert.equal(p.totalBytes,60);assert.ok(p.nextAfterSha256)
  const next=await jobs.preview(f.admin,{...r,operationId:randomUUID(),afterSha256:p.nextAfterSha256})
  assert.equal(next.assetCount,1);assert.equal(next.nextAfterSha256,null)
  await jobs.confirm(f.admin,{...req,selectedSha256:[p.assets[0].reference.sha256]})
  let release,entered;const started=new Promise(r=>entered=r),blocked=new Promise(r=>release=r)
  f.hooks.write=async loc=>{if(loc.accountKey===f.keys[1]){entered();await blocked}}
  const run=jobs.run(f.admin,req);await started;assert.equal((await jobs.run(f.admin,req)).state,'running');release()
  assert.equal((await run).verifiedCount,1)
  assert.equal((await jobs.list(f.admin,{scope:f.scope,afterJobId:null,limit:50})).jobs.length,2)
  await assert.rejects(jobs.list(f.staff,{scope:f.scope,afterJobId:null,limit:1}),/denied/)
  const ref=f.base.collection('managedPhotoMoveJobs').doc(operationId),url='http://'+process.env.FIRESTORE_EMULATOR_HOST+'/v1/projects/'+project+'/databases/(default)/documents/'+ref.path
  for(const who of [f.admin,f.staff])assert.equal((await fetch(url,{headers:{Authorization:'Bearer '+who.idToken}})).status,403)
})

test('actual Firestore exact selected-byte reconcile retains old locator and restores verified bytes with new revision',async()=>{
  const f=await setup(2,1000),u=f.req(Buffer.alloc(60,9));await f.operations.upload(f.admin,u,f.admin.uid)
  const asset=f.base.collection('managedPhotoAssets').doc(u.reference.sha256),before=(await asset.get()).data()
  const r={scope:f.scope,reference:u.reference,operationId:randomUUID(),destinationAccountKey:f.keys[1],expectedLocationRevision:1,bytes:u.bytes}
  await assert.rejects(f.operations.reconcileBytes(f.staff,r,f.staff.uid),/denied/)
  await assert.rejects(f.operations.reconcileBytes(f.admin,{...r,bytes:Buffer.alloc(60,8)},f.admin.uid),/verification-failed/)
  const jobs=makeManagedPhotoMoveJobs({db,auth:f.auth,config:f.config,capacity:f.operations});
  const page=await jobs.listAssets(f.admin,{scope:f.scope,accountKey:f.keys[0],afterSha256:null,limit:1});
  assert.deepEqual(page,{assets:[{reference:u.reference,locationRevision:1}],nextAfterSha256:null});
  const result=await f.operations.reconcileBytes(f.admin,r,f.admin.uid);assert.equal(result.locationRevision,2)
  const data=(await asset.get()).data();assert.deepEqual(data.reference,before.reference)
  assert.deepEqual(f.objects.get(f.keyFor(data.location)),u.bytes);assert.deepEqual(f.objects.get(f.keyFor(before.location)),u.bytes)
  assert.deepEqual(await f.operations.reconcileBytes(f.admin,r,f.admin.uid),result)
  assert.equal((await f.base.collection('managedPhotoRetainedLocations').doc(u.reference.sha256+'-1').get()).exists,true)
})
