import test from 'node:test'
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { getAuth } from 'firebase-admin/auth'
import { initializeApp } from 'firebase-admin/app'
import { db, fixture, project, catalogTestTransaction } from './helpers.mjs'
import { processRequest } from '../src/process-request.mjs'
import { authorizeManagedPhoto, verifyManagedPhotoToken } from '../src/managed-photo-auth.mjs'

async function setup() {
  const f=await fixture(), req=f.req()
  assert.equal((await catalogTestTransaction(db,f.shopId,req)).status,'applied')
  const productId=req.changes[0].recordKey.slice(9)
  const scope={projectId:project,shopId:f.shopId,datasetId:f.datasetId,epoch:f.epoch}
  const config={projectId:project,shopId:f.shopId}
  const marker=f.base.collection('managedPhotoProtocol').doc('current')
  await marker.set({schemaVersion:1,datasetId:f.datasetId,epoch:f.epoch,state:'active'})
  const auth=getAuth(initializeApp({projectId:project},randomUUID()))
  async function actor(role,active=true) {
    const email=randomUUID()+'@example.test', password='synthetic-only-password-123'
    const {uid}=await auth.createUser({email,password})
    await db.doc(`shops/${f.shopId}/members/${uid}`).set({active,role,permissions:[]})
    const response=await fetch(`http://${process.env.FIREBASE_AUTH_EMULATOR_HOST}/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=fake`,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({email,password,returnSecureToken:true})})
    assert.equal(response.status,200)
    const {idToken}=await response.json()
    return {uid,token:idToken}
  }
  return {...f,scope,config,marker,productId,auth,actor}
}
async function allowed(f,actor,action='read',scope=f.scope,productId=f.productId) {
  const uid=await verifyManagedPhotoToken(f.auth,f.config,actor.token)
  return db.runTransaction(tx=>authorizeManagedPhoto(tx,db,f.config,{scope,uid,action,productId}))
}

test('actual Auth emulator tokens and current membership govern Admin vs Staff and Owner',async()=>{
  const f=await setup(), admin=await f.actor('admin'), staff=await f.actor('staff'), owner=await f.actor('owner'), pending=await f.actor('pendingApproval',false)
  assert.equal((await allowed(f,admin,'write')).role,'admin')
  for(const [actor,role] of [[staff,'staff'],[owner,'owner']]) {
    assert.equal((await allowed(f,actor)).role,role)
    await assert.rejects(allowed(f,actor,'write'),/denied/)
    await assert.rejects(allowed(f,actor,'manage',f.scope,null),/denied/)
  }
  await assert.rejects(allowed(f,pending),/denied/)
  await assert.rejects(verifyManagedPhotoToken(f.auth,f.config,'bogus'),/denied/)
  await db.doc(`shops/${f.shopId}/members/${admin.uid}`).update({active:false})
  await assert.rejects(allowed(f,admin,'write'),/denied/)
})

test('wrong shop/dataset/epoch, missing marker and deleted product fail closed',async()=>{
  const f=await setup(), admin=await f.actor('admin')
  for(const scope of [{...f.scope,shopId:'another-shop'},{...f.scope,datasetId:randomUUID()},{...f.scope,epoch:randomUUID()},{...f.scope,projectId:'other-project'}]) await assert.rejects(allowed(f,admin,'read',scope),/denied|session-changed/)
  await assert.rejects(allowed(f,admin,'read',f.scope,randomUUID()),/denied/)
  await f.base.collection('publicHeads').doc('products-'+f.productId).update({deleted:true})
  await assert.rejects(allowed(f,admin),/denied/)
  await f.marker.delete()
  await assert.rejects(allowed(f,admin,'manage',f.scope,null),/session-changed/)
})

import { assetReference } from '../src/managed-photo-assets.mjs'
import { uploadManagedAsset } from '../src/managed-photo-registry.mjs'

async function registryFixture() {
  const f=await setup(), admin=await f.actor('admin')
  const accountKey='synthetic-primary', folderKey='synthetic-folder'
  const account=f.base.collection('managedPhotoAccounts').doc(accountKey)
  await account.set({schemaVersion:1,datasetId:f.datasetId,epoch:f.epoch,provider:'fake',folderKey,purpose:'live',enabled:true})
  const objects=new Map()
  const adapter={provider:'fake',writes:0,reads:0,
    async putIfAbsent(scope,destination,reference,operationId,bytes) {
      this.writes++
      if(!objects.has(operationId)) objects.set(operationId,Buffer.from(bytes))
      return {...destination,objectKey:operationId}
    },
    async read(scope,location,maxBytes) { this.reads++; return Buffer.from(objects.get(location.objectKey)) },
  }
  const bytes=Buffer.from('synthetic bytes only')
  const reference=assetReference(bytes)
  const operationId=randomUUID()
  const request={scope:f.scope,productId:f.productId,operationId,reference,bytes}
  const options={db,auth:f.auth,config:f.config,adapter,accountKey,idToken:admin.token}
  return {...f,admin,account,adapter,objects,request,options,reference}
}
test('registry commits verified candidate once, duplicate retry and new operation dedup',async()=>{
  const f=await registryFixture()
  const result=await uploadManagedAsset(f.options,f.request)
  assert.deepEqual(result,{reference:f.reference})
  const ref=f.base.collection('managedPhotoAssets').doc(f.reference.sha256)
  const stored=(await ref.get()).data()
  assert.equal(stored.locationRevision,1)
  assert.equal(stored.location.objectKey,f.request.operationId)
  await uploadManagedAsset(f.options,f.request)
  await uploadManagedAsset(f.options,{...f.request,operationId:randomUUID()})
  assert.equal(f.objects.size,1)
  assert.equal(f.adapter.writes,1)
  assert.deepEqual((await ref.get()).data(),stored)
  const bytes=Buffer.from('different bytes')
  await assert.rejects(uploadManagedAsset(f.options,{...f.request,bytes,reference:assetReference(bytes)}),/identity-reuse/)
  assert.equal((await f.base.collection('managedPhotoAssets').get()).size,1)
  // Blob upload alone never exposes a product photo head.
  assert.equal((await f.base.collection('managedPhotoHeads').get()).size,0)
})

test('corrupt provider and revocation during I/O never commit registry',async()=>{
  for(const mode of ['corrupt','revoked','disabled']) {
    const f=await registryFixture()
    const read=f.adapter.read.bind(f.adapter)
    f.adapter.read=async(...args)=>{
      const data=await read(...args)
      if(mode==='corrupt') return Buffer.alloc(data.length)
      if(mode==='revoked') await db.doc('shops/'+f.shopId+'/members/'+f.admin.uid).update({active:false})
      if(mode==='disabled') await f.account.update({enabled:false})
      return data
    }
    await assert.rejects(uploadManagedAsset(f.options,f.request),/verification-failed|denied|session-changed/)
    assert.equal((await f.base.collection('managedPhotoAssets').get()).size,0)
    assert.equal((await f.base.collection('managedPhotoHeads').get()).size,0)
  }
})

test('clients including Admin cannot read or write internal registry/operations/accounts/marker',async()=>{
  const f=await registryFixture()
  await uploadManagedAsset(f.options,f.request)
  const staff=await f.actor('staff')
  const paths=[f.base.collection('managedPhotoAssets').doc(f.reference.sha256),f.base.collection('managedPhotoOperations').doc(f.request.operationId),f.account,f.marker,f.base.collection('managedPhotoHeads').doc(f.productId)]
  for(const actor of [f.admin,staff]) for(const path of paths) {
    const url='http://'+process.env.FIRESTORE_EMULATOR_HOST+'/v1/projects/'+project+'/databases/(default)/documents/'+path.path
    const headers={Authorization:'Bearer '+actor.token,'Content-Type':'application/json'}
    assert.equal((await fetch(url,{headers})).status,403)
    assert.equal((await fetch(url,{method:'PATCH',headers,body:JSON.stringify({fields:{enabled:{booleanValue:true}}})})).status,403)
  }
})

test('concurrent different operations for same hash cannot replace committed location',async()=>{
  const f=await registryFixture()
  const other={...f.request,operationId:randomUUID()}
  const results=await Promise.allSettled([uploadManagedAsset(f.options,f.request),uploadManagedAsset(f.options,other)])
  assert.equal(results.filter(r=>r.status==='fulfilled').length>=1,true)
  const asset=f.base.collection('managedPhotoAssets').doc(f.reference.sha256)
  const committed=(await asset.get()).data()
  assert.equal(committed.locationRevision,1)
  await uploadManagedAsset(f.options,f.request)
  await uploadManagedAsset(f.options,other)
  assert.deepEqual((await asset.get()).data(),committed)
  assert.equal((await f.base.collection('managedPhotoAssets').get()).size,1)
  assert.equal((await f.base.collection('managedPhotoOperations').get()).size,2)
  assert.equal((await f.base.collection('managedPhotoHeads').get()).size,0)
})

test('protocol deactivated during upload prevents final registry publication',async()=>{
  const f=await registryFixture()
  const read=f.adapter.read.bind(f.adapter)
  f.adapter.read=async(...args)=>{
    const data=await read(...args)
    await f.marker.update({state:'inactive'})
    return data
  }
  await assert.rejects(uploadManagedAsset(f.options,f.request),/session-changed/)
  assert.equal((await f.base.collection('managedPhotoAssets').get()).size,0)
})

import { publishManagedPhotoHead, readManagedPhotoHead, readManagedPhotoBlob, readManagedPhotoChanges } from '../src/managed-photo-heads.mjs'

function headRequest(f,photos=[f.reference],stamp='1000') {
  return {scope:f.scope,productId:f.productId,operationId:randomUUID(),editedAtMillis:stamp,counter:'0',photos}
}
test('publish requires registered assets, immutable ordered complete head and same operation retry',async()=>{
  const f=await registryFixture(), first=headRequest(f)
  await assert.rejects(publishManagedPhotoHead(f.options,first),/verification-failed/)
  await uploadManagedAsset(f.options,f.request)
  const otherBytes=Buffer.from('other synthetic bytes'), otherRef=assetReference(otherBytes)
  await uploadManagedAsset(f.options,{...f.request,operationId:randomUUID(),bytes:otherBytes,reference:otherRef})
  const publish={...first,photos:[otherRef,f.reference]}
  const result=await publishManagedPhotoHead(f.options,publish)
  assert.equal(result.status,'applied')
  assert.deepEqual(await publishManagedPhotoHead(f.options,publish),result)
  await assert.rejects(publishManagedPhotoHead(f.options,{...publish,photos:[f.reference]}),/identity-reuse/)
  assert.deepEqual((await readManagedPhotoHead(f.options,{scope:f.scope,productId:f.productId})).photos,[otherRef,f.reference])
  await assert.rejects(publishManagedPhotoHead(f.options,headRequest(f,[f.reference,f.reference])),/invalid-photo/)
  const late=await publishManagedPhotoHead(f.options,headRequest(f,[],'999'))
  assert.equal(late.status,'superseded')
  assert.deepEqual((await readManagedPhotoHead(f.options,{scope:f.scope,productId:f.productId})).photos,[otherRef,f.reference])
  const clear=await publishManagedPhotoHead(f.options,headRequest(f,[],'1001'))
  assert.equal(clear.status,'applied');assert.equal(clear.revision,2)
  assert.deepEqual((await readManagedPhotoHead(f.options,{scope:f.scope,productId:f.productId})).photos,[])
  assert.equal((await f.base.collection('managedPhotoCommits').get()).size,2)
})

test('Staff can read only referenced photo bytes, no locator and no writes; denied after removal/revocation',async()=>{
  const f=await registryFixture(), staff=await f.actor('staff'), options={...f.options,idToken:staff.token}
  const head={scope:f.scope,productId:f.productId}
  assert.equal(await readManagedPhotoHead(options,head),null)
  await uploadManagedAsset(f.options,f.request)
  const blob={...head,reference:f.reference}
  await assert.rejects(readManagedPhotoBlob(options,blob),/denied/)
  await assert.rejects(publishManagedPhotoHead(options,headRequest(f)),/denied/)
  await publishManagedPhotoHead(f.options,headRequest(f))
  const visible=await readManagedPhotoHead(options,head)
  assert.deepEqual(Object.keys(visible).sort(),['operationId','photos','productId','revision'])
  assert.deepEqual(await readManagedPhotoBlob(options,blob),f.request.bytes)
  const original=f.adapter.read.bind(f.adapter)
  f.adapter.read=async(...args)=>{
    const data=await original(...args)
    await publishManagedPhotoHead(f.options,headRequest(f,[],'2000'))
    return data
  }
  await assert.rejects(readManagedPhotoBlob(options,blob),/denied|session-changed/)
  await db.doc('shops/'+f.shopId+'/members/'+staff.uid).update({active:false})
  await assert.rejects(readManagedPhotoHead(options,head),/denied/)
})

test('managed marker fences legacy photo mutations but not private costs or catalog edits',async()=>{
  const f=await registryFixture()
  // Same legacy request shape the existing Android writer uses.
  const photo=f.req('productPhotos-'+f.productId,{productId:f.productId,operationId:randomUUID(),version:'1',photos:[{fileId:'oldDriveId',sha256:f.reference.sha256,sizeBytes:String(f.reference.sizeBytes)}]},{kind:'edit'})
  photo.changes[0].audience='private'
  photo.changes[0].dependencies=['products-'+f.productId]
  const blocked=await processRequest(db,f.shopId,photo)
  assert.equal(blocked.code,'managed-photo-active')
  assert.equal((await f.base.collection('privateHeads').doc('productPhotos-'+f.productId).get()).exists,false)
  const cost=f.req('productCosts-'+f.productId,{buyingPrice:'180'},{kind:'edit'})
  assert.equal((await processRequest(db,f.shopId,cost)).status,'applied')
  const catalog=f.req('products-'+f.productId,{priceRupees:'200'},{kind:'edit',editedAtMillis:String(Date.now())})
  assert.equal((await processRequest(db,f.shopId,catalog)).status,'applied')
  await f.marker.delete()
  const legacy={...photo,operationId:randomUUID()}
  assert.equal((await processRequest(db,f.shopId,legacy)).status,'applied')
})

test('removing managed marker after accepted managed head does not silently reactivate legacy writer',async()=>{
  const f=await registryFixture()
  await uploadManagedAsset(f.options,f.request)
  await publishManagedPhotoHead(f.options,headRequest(f))
  await f.marker.delete()
  const photo=f.req('productPhotos-'+f.productId,{productId:f.productId,operationId:randomUUID(),version:'1',photos:[]},{kind:'edit'})
  photo.changes[0].audience='private'
  photo.changes[0].dependencies=['products-'+f.productId]
  assert.equal((await processRequest(db,f.shopId,photo)).code,'managed-photo-active')
  assert.equal((await f.base.collection('privateHeads').doc('productPhotos-'+f.productId).get()).exists,false)
})

test('bounded change pages are contiguous and expose only current head; missing commit fails closed',async()=>{
  const f=await registryFixture(), staff=await f.actor('staff')
  const options={...f.options,idToken:staff.token}
  const query={scope:f.scope,afterRevision:0,limit:1}
  assert.deepEqual(await readManagedPhotoChanges(options,query),{targetRevision:0,throughRevision:0,changes:[]})
  await uploadManagedAsset(f.options,f.request)
  await publishManagedPhotoHead(f.options,headRequest(f))
  await publishManagedPhotoHead(f.options,headRequest(f,[],'2000'))
  const first=await readManagedPhotoChanges(options,query)
  assert.equal(first.targetRevision,2);assert.equal(first.throughRevision,1)
  assert.equal(first.changes[0].revision,1);assert.equal(first.changes[0].head.revision,2)
  assert.deepEqual(first.changes[0].head.photos,[])
  const second=await readManagedPhotoChanges(options,{...query,afterRevision:1})
  assert.equal(second.throughRevision,2);assert.deepEqual(second.changes[0].head.photos,[])
  await f.base.collection('publicHeads').doc('products-'+f.productId).update({deleted:true})
  assert.equal((await readManagedPhotoChanges(options,query)).changes[0].head,null)
  await f.base.collection('managedPhotoCommits').doc('0000000000000001').delete()
  await assert.rejects(readManagedPhotoChanges(options,query),/verification-failed/)
  await assert.rejects(readManagedPhotoChanges(options,{...query,limit:51}),/invalid-photo/)
})

test('provider-generated ID is reserved before upload and reused after uncertain create',async()=>{
  const f=await registryFixture()
  let allocations=0,first=true
  f.adapter.allocateObjectKey=async()=>{allocations++;return 'provider-generated-id'}
  f.adapter.putIfAbsent=async(scope,destination,reference,operationId,bytes,objectKey)=>{
    assert.equal(objectKey,'provider-generated-id')
    const reservation=(await f.base.collection('managedPhotoOperations').doc(operationId).get()).data()
    assert.equal(reservation.providerObjectKey,objectKey,'durable key must exist before any upload')
    if(!f.objects.has(objectKey)) f.objects.set(objectKey,Buffer.from(bytes))
    if(first) {first=false;throw new Error('retry')}
    return {...destination,objectKey}
  }
  await assert.rejects(uploadManagedAsset(f.options,f.request),/retry/)
  assert.equal((await f.base.collection('managedPhotoAssets').get()).size,0)
  await uploadManagedAsset(f.options,f.request)
  assert.equal(allocations,1)
  assert.equal(f.objects.size,1)
  const asset=(await f.base.collection('managedPhotoAssets').doc(f.reference.sha256).get()).data()
  assert.equal(asset.location.objectKey,'provider-generated-id')
})

import { beginManagedPhotoEnrollment,finishManagedPhotoEnrollment,listManagedPhotoAccounts } from '../src/managed-photo-enrollment.mjs'
test('actual Auth/Firestore one-use enrollment reserves subject and folder before mock provider creation; secrets not persisted',async()=>{
  const f=await setup(), admin=await f.actor('admin'), staff=await f.actor('staff')
  let exchanges=0,folders=0,secrets=0
  const options={db,auth:f.auth,config:f.config,idToken:admin.token,serverClientId:'synthetic-client',
    exchange:async()=>{exchanges++;return {subject:'google-subject',accessToken:'fake-access',refreshToken:'fake-refresh'}},
    allocateFolderKey:async()=> 'generated-folder',
    bindFolder:async({folderKey,existing})=>{
      folders++
      if(!existing){
        const attempts=await f.base.collection('managedPhotoEnrollment').get()
        assert.ok(attempts.docs.some(snapshot=>snapshot.data().state==='consuming'&&snapshot.data().folderKey===folderKey))
      }
      return folderKey
    },
    storeSecret:async input=>{secrets++;assert.equal(input.refreshToken,'fake-refresh');return 'secret-version-ref'},
  }
  await assert.rejects(beginManagedPhotoEnrollment({...options,idToken:staff.token},{scope:f.scope,accountKey:null}),/denied/)
  const attempt=await beginManagedPhotoEnrollment(options,{scope:f.scope,accountKey:null})
  const request={scope:f.scope,attemptId:attempt.attemptId,code:'synthetic-code'}
  const results=await Promise.allSettled([finishManagedPhotoEnrollment(options,request),finishManagedPhotoEnrollment(options,request)])
  assert.equal(results.some(r=>r.status==='fulfilled'),true)
  assert.equal(exchanges,1);assert.equal(folders,1);assert.equal(secrets,1)
  const result=await finishManagedPhotoEnrollment(options,request)
  const account=(await f.base.collection('managedPhotoAccounts').doc(result.accountKey).get()).data()
  assert.equal(account.subject,'google-subject');assert.equal(account.secretRef,'secret-version-ref')
  const enrollment=(await f.base.collection('managedPhotoEnrollment').doc(attempt.attemptId).get()).data()
  const serialized=JSON.stringify([account,enrollment])
  for(const value of ['fake-access','fake-refresh','synthetic-code'])assert.equal(serialized.includes(value),false)
  const duplicate=await beginManagedPhotoEnrollment(options,{scope:f.scope,accountKey:null})
  await assert.rejects(finishManagedPhotoEnrollment(options,{...request,attemptId:duplicate.attemptId}),/identity-reuse/)
  assert.equal(folders,1);assert.equal(secrets,1)
  assert.deepEqual(await listManagedPhotoAccounts(options,{scope:f.scope}),{accounts:[{accountKey:result.accountKey,primary:true,enabled:true}]})
  await assert.rejects(listManagedPhotoAccounts({...options,idToken:staff.token},{scope:f.scope}),/denied/)
  const secondOptions={...options,exchange:async()=>({subject:'synthetic-second-subject',accessToken:'fake-access',refreshToken:'fake-refresh'})}
  const second=await beginManagedPhotoEnrollment(secondOptions,{scope:f.scope,accountKey:null})
  const secondary=await finishManagedPhotoEnrollment(secondOptions,{scope:f.scope,attemptId:second.attemptId,code:'second-code'})
  assert.deepEqual(await listManagedPhotoAccounts(options,{scope:f.scope}),{accounts:[
    {accountKey:result.accountKey,primary:true,enabled:true},{accountKey:secondary.accountKey,primary:false,enabled:true}]})
})

import { inspectManagedPhotoActivation } from '../src/managed-photo-activation.mjs'
test('actual Firestore cutover preflight never changes legacy photo evidence and activates empty photo stream once',async()=>{
  const f=await setup()
  await f.marker.delete() // synthetic fixture only: start before managed activation
  const legacy=f.base.collection('privateHeads').doc('productPhotos-'+f.productId)
  await legacy.set({recordKey:'productPhotos-'+f.productId,deleted:false})
  assert.deepEqual(await inspectManagedPhotoActivation({db,config:f.config},f.scope,{confirm:true}),{status:'blocked',reason:'legacy-photo-evidence'})
  assert.equal((await legacy.get()).exists,true)
  assert.equal((await f.marker.get()).exists,false)
  await legacy.delete() // synthetic separate fixture state; not production behavior
  await f.base.collection('privateHeads').doc('productCosts-'+f.productId).set({recordKey:'productCosts-'+f.productId,deleted:false})
  assert.deepEqual(await inspectManagedPhotoActivation({db,config:f.config},f.scope),{status:'ready'})
  assert.equal((await f.marker.get()).exists,false)
  const results=await Promise.all([inspectManagedPhotoActivation({db,config:f.config},f.scope,{confirm:true}),
    inspectManagedPhotoActivation({db,config:f.config},f.scope,{confirm:true})])
  assert.equal(results.filter(value=>value.status==='activated').length,1)
  assert.equal(results.filter(value=>value.reason==='managed-evidence-exists').length,1)
  assert.equal((await f.marker.get()).data().state,'active')
  assert.equal((await f.base.collection('privateHeads').doc('productCosts-'+f.productId).get()).exists,true)
})
