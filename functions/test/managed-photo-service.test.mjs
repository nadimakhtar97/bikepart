import test from 'node:test'
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import sharp from 'sharp'
import { memoryStore } from './memory-store.mjs'
import { assetReference } from '../src/managed-photo-assets.mjs'
import { makeManagedPhotoService } from '../src/managed-photo-service.mjs'
import { managedPhotoCallableHandler } from '../src/managed-photo-callable.mjs'

function fixture() {
  const db=memoryStore(),scope={projectId:'demo-bikepart-permissions',shopId:'synthetic',datasetId:randomUUID(),epoch:randomUUID()}
  const productId=randomUUID(),accountKey=randomUUID(),config={projectId:scope.projectId,shopId:scope.shopId}
  const shop='shops/'+scope.shopId,base=shop+'/liveGenerations/'+scope.epoch
  db.rows.set(shop+'/sync/live',{state:'active',schemaVersion:2,minimumClientProtocol:2,datasetId:scope.datasetId,epoch:scope.epoch})
  db.rows.set(shop+'/members/admin',{active:true,role:'admin'})
  db.rows.set(shop+'/members/staff',{active:true,role:'staff'})
  db.rows.set(base+'/managedPhotoProtocol/current',{schemaVersion:1,state:'active',datasetId:scope.datasetId,epoch:scope.epoch})
  db.rows.set(base+'/publicHeads/products-'+productId,{recordKey:'products-'+productId,deleted:false})
  db.rows.set(base+'/managedPhotoSettings/current',{schemaVersion:1,datasetId:scope.datasetId,epoch:scope.epoch,primaryAccountKey:accountKey})
  db.rows.set(base+'/managedPhotoAccounts/'+accountKey,{schemaVersion:1,datasetId:scope.datasetId,epoch:scope.epoch,provider:'fake',folderKey:'folder',purpose:'live',enabled:true})
  const auth={app:{options:{projectId:scope.projectId}},verifyIdToken:async token=>({uid:token,aud:scope.projectId})}
  const objects=new Map();let calls=0
  const providerFactory=async()=>{calls++;return{provider:'fake',async quota(){return {limitBytes:'15000000000',usageBytes:'0'}},async putIfAbsent(scope,destination,reference,operationId,bytes){
    if(!objects.has(operationId))objects.set(operationId,Buffer.from(bytes));return {...destination,objectKey:operationId}
  },async read(scope,location){return Buffer.from(objects.get(location.objectKey))}}}
  const service=makeManagedPhotoService({db,auth,config,oauthConfig:{clientId:'synthetic'},folderLabel:'BikePart Staging managed product photos',
    providerFactory,secretStore:{store:async()=>{throw new Error('unexpected secret store')},read:async()=>{throw new Error('unexpected secret read')}},
    fetch:async()=>{throw new Error('unexpected network')}})
  function call(action,uid,data) {return managedPhotoCallableHandler(service,action)({
    auth:uid?{uid}:null,rawRequest:{headers:{authorization:uid?'Bearer '+uid:undefined}},data,
  })}
  return {db,scope,productId,base,call,objects,count:()=>calls}
}
test('callable handler composition: authenticated admin canonical upload, publish, staff read and page, no locator',async()=>{
  const f=fixture(),head={scope:f.scope,productId:f.productId}
  const bytes=await sharp({create:{width:32,height:16,channels:3,background:'red'}}).jpeg().toBuffer()
  const reference=assetReference(bytes),upload={...head,operationId:randomUUID(),reference,bytesBase64:bytes.toString('base64')}
  assert.deepEqual(await f.call('upload','admin',upload),{reference})
  const publish={...head,operationId:randomUUID(),editedAtMillis:'1000',counter:'0',photos:[reference]}
  assert.equal((await f.call('publish','admin',publish)).status,'applied')
  const read=await f.call('readBlob','staff',{...head,reference})
  assert.deepEqual(read,{reference,bytesBase64:bytes.toString('base64')})
  assert.deepEqual((await f.call('readHead','staff',head)).photos,[reference])
  const page=await f.call('readChanges','staff',{scope:f.scope,afterRevision:0,limit:10})
  assert.equal(page.throughRevision,1)
  assert.deepEqual(page.changes[0].head.photos,[reference])
  assert.equal(f.objects.size,1)
})
test('unauthenticated, staff upload, unexpected locator, invalid JPEG and wrong data reject before provider',async()=>{
  const f=fixture(),bytes=Buffer.from('not an image'),head={scope:f.scope,productId:f.productId}
  const upload={...head,operationId:randomUUID(),reference:assetReference(bytes),bytesBase64:bytes.toString('base64')}
  await assert.rejects(f.call('upload',null,upload),e=>e.code==='permission-denied')
  await assert.rejects(f.call('upload','staff',upload),e=>e.code==='permission-denied')
  await assert.rejects(f.call('upload','admin',{...upload,accountKey:'foreign'}),e=>e.code==='invalid-argument')
  await assert.rejects(f.call('upload','admin',upload),e=>e.code==='invalid-argument')
  await assert.rejects(f.call('upload','admin',{...upload,bytesBase64:'!'.repeat(100)}),e=>e.code==='invalid-argument')
  assert.equal(f.count(),0)
})
