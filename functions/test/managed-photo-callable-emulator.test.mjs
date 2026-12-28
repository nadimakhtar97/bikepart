import test from 'node:test'
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { initializeApp } from 'firebase-admin/app'
import { getFirestore } from 'firebase-admin/firestore'
import { getAuth } from 'firebase-admin/auth'
import sharp from 'sharp'
import { assetReference } from '../src/managed-photo-assets.mjs'
import { processRequest } from '../src/process-request.mjs'

const projectId='demo-bikepart-permissions',shopId='managed-photo-callable-shop'
assert.match(process.env.FIRESTORE_EMULATOR_HOST??'',/^(127\.0\.0\.1|localhost):\d+$/)
assert.match(process.env.FIREBASE_AUTH_EMULATOR_HOST??'',/^(127\.0\.0\.1|localhost):\d+$/)
assert.equal(process.env.MANAGED_CALLABLE_EMULATOR,'127.0.0.1:8381')
const app=initializeApp({projectId},randomUUID()),db=getFirestore(app),auth=getAuth(app)
async function setup(){
  const datasetId=randomUUID(),epoch=randomUUID(),productId=randomUUID(),categoryId=randomUUID()
  const scope={projectId,shopId,datasetId,epoch},shop=db.doc('shops/'+shopId),base=shop.collection('liveGenerations').doc(epoch)
  await shop.collection('sync').doc('live').set({schemaVersion:2,minimumClientProtocol:2,datasetId,epoch,state:'active'})
  async function actor(role){
    const email=randomUUID()+'@example.test',password='synthetic-password-only'
    const {uid}=await auth.createUser({email,password})
    await shop.collection('members').doc(uid).set({active:true,role,permissions:[]})
    const response=await fetch('http://'+process.env.FIREBASE_AUTH_EMULATOR_HOST+'/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=fake',
      {method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({email,password,returnSecureToken:true})})
    assert.equal(response.status,200)
    return {uid,token:(await response.json()).idToken}
  }
  const admin=await actor('admin'),staff=await actor('staff')
  await base.collection('publicHeads').doc('categories-'+categoryId).set({recordKey:'categories-'+categoryId,fields:{name:'Synthetic'},stamps:{name:{editedAtMillis:'1000',counter:'0',actorId:admin.uid,operationId:randomUUID()}},deleted:false,dependencies:[]})
  assert.equal((await processRequest(db,shopId,{schemaVersion:2,datasetId,epoch,operationId:randomUUID(),actorUid:admin.uid,deviceId:'phone',kind:'create',editedAtMillis:String(Date.now()-1000),counter:'0',
    changes:[{audience:'public',recordKey:'products-'+productId,fields:{title:'Synthetic',sku:'BP-'+productId.toUpperCase(),description:'Synthetic',priceRupees:'25',threshold:null,archived:false,categoryAttributes:{categoryId,attributes:{}}},dependencies:[]}]})).status,'applied')
  await base.collection('managedPhotoProtocol').doc('current').set({schemaVersion:1,state:'active',datasetId,epoch})
  const accountKey=randomUUID()
  await base.collection('managedPhotoSettings').doc('current').set({schemaVersion:1,datasetId,epoch,primaryAccountKey:accountKey})
  await base.collection('managedPhotoAccounts').doc(accountKey).set({schemaVersion:1,datasetId,epoch,provider:'fake',folderKey:'private-folder',purpose:'live',enabled:true})
  return {scope,shop,base,admin,staff,productId}
}
async function call(action,actor,data){
  const response=await fetch('http://'+process.env.MANAGED_CALLABLE_EMULATOR+'/'+projectId+'/asia-south2/managedPhoto'+action,
    {method:'POST',headers:{'Content-Type':'application/json',...(actor?{Authorization:'Bearer '+actor.token}:{})},body:JSON.stringify({data})})
  return {status:response.status,payload:await response.json()}
}
test('actual Firebase callable endpoints with real Auth tokens, synthetic image, persisted fake provider, staff read and revoke',async()=>{
  const f=await setup(),head={scope:f.scope,productId:f.productId}
  const bytes=await sharp({create:{width:32,height:16,channels:3,background:'red'}}).jpeg().toBuffer()
  const reference=assetReference(bytes),upload={...head,operationId:randomUUID(),reference,bytesBase64:bytes.toString('base64')}
  assert.equal((await call('Upload',null,upload)).status,403)
  assert.equal((await call('Upload',f.staff,upload)).status,403)
  assert.equal((await call('Upload',f.admin,{...upload,accountKey:'foreign'})).status,400)
  const uploaded=await call('Upload',f.admin,upload)
  assert.equal(uploaded.status,200);assert.deepEqual(uploaded.payload.result,{reference})
  const published=await call('Publish',f.admin,{...head,operationId:randomUUID(),editedAtMillis:'1000',counter:'0',photos:[reference]})
  assert.equal(published.status,200);assert.equal(published.payload.result.status,'applied')
  const read=await call('ReadBlob',f.staff,{...head,reference})
  assert.equal(read.status,200);assert.deepEqual(read.payload.result,{reference,bytesBase64:bytes.toString('base64')})
  const page=await call('ReadChanges',f.staff,{scope:f.scope,afterRevision:0,limit:10})
  assert.equal(page.status,200);assert.equal(page.payload.result.throughRevision,1)
  assert.deepEqual(page.payload.result.changes[0].head.photos,[reference])
  await f.shop.collection('members').doc(f.staff.uid).update({active:false})
  assert.equal((await call('ReadBlob',f.staff,{...head,reference})).status,403)
  assert.equal((await f.base.collection('managedPhotoTestObjects').get()).size,1)
})
