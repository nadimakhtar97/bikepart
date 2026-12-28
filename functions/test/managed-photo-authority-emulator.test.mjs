import test from 'node:test'
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { getAuth } from 'firebase-admin/auth'
import { initializeApp } from 'firebase-admin/app'
import { db, fixture, project } from './helpers.mjs'
import { processRequest } from '../src/process-request.mjs'
import { authorizeManagedPhoto, verifyManagedPhotoToken } from '../src/managed-photo-auth.mjs'

async function setup() {
  const f=await fixture(), req=f.req()
  assert.equal((await processRequest(db,f.shopId,req)).status,'applied')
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
