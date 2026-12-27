import test from 'node:test'
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { memoryStore } from './memory-store.mjs'
import { assetReference } from '../src/managed-photo-assets.mjs'
import { publishManagedPhotoHead,readManagedPhotoHead,readManagedPhotoBlob,readManagedPhotoChanges } from '../src/managed-photo-heads.mjs'

function fixture() {
  const db=memoryStore(),scope={projectId:'demo-bikepart-permissions',shopId:'synthetic',datasetId:randomUUID(),epoch:randomUUID()}
  const productId=randomUUID(), config={projectId:scope.projectId,shopId:scope.shopId}
  const shop='shops/'+scope.shopId,base=shop+'/liveGenerations/'+scope.epoch
  db.rows.set(shop+'/sync/live',{state:'active',schemaVersion:2,minimumClientProtocol:2,datasetId:scope.datasetId,epoch:scope.epoch})
  db.rows.set(shop+'/members/admin',{active:true,role:'admin'})
  db.rows.set(shop+'/members/staff',{active:true,role:'staff'})
  db.rows.set(base+'/managedPhotoProtocol/current',{schemaVersion:1,state:'active',datasetId:scope.datasetId,epoch:scope.epoch})
  db.rows.set(base+'/publicHeads/products-'+productId,{recordKey:'products-'+productId,deleted:false})
  const bytes=Buffer.from('synthetic image bytes'),reference=assetReference(bytes)
  const location={provider:'fake',accountKey:'account',folderKey:'folder',objectKey:'blob'}
  db.rows.set(base+'/managedPhotoAssets/'+reference.sha256,{schemaVersion:1,datasetId:scope.datasetId,epoch:scope.epoch,reference,location,locationRevision:1})
  db.rows.set(base+'/managedPhotoAccounts/account',{schemaVersion:1,datasetId:scope.datasetId,epoch:scope.epoch,provider:'fake',folderKey:'folder',purpose:'live',enabled:true})
  const auth={app:{options:{projectId:scope.projectId}},verifyIdToken:async token=>({uid:token,aud:scope.projectId})}
  const adapter={provider:'fake',read:async()=>Buffer.from(bytes)}
  const options={db,config,auth,idToken:'admin',adapter}
  const staff={...options,idToken:'staff'}
  const head={scope,productId}
  const request=(photos=[reference],editedAtMillis='1000')=>({...head,photos,editedAtMillis,counter:'0',operationId:randomUUID()})
  return {db,base,shop,scope,productId,reference,bytes,options,staff,head,request,adapter}
}
test('ordered managed head LWW, duplicate receipt and verified-only publication, explicit clear',async()=>{
  const f=fixture(),request=f.request()
  const absent=assetReference(Buffer.from('not registered'))
  await assert.rejects(publishManagedPhotoHead(f.options,f.request([absent])),/verification-failed/)
  assert.equal(await readManagedPhotoHead(f.staff,f.head),null)
  assert.equal((await publishManagedPhotoHead(f.options,request)).revision,1)
  assert.equal((await publishManagedPhotoHead(f.options,request)).revision,1)
  await assert.rejects(publishManagedPhotoHead(f.options,{...request,photos:[]}),/identity-reuse/)
  assert.equal((await publishManagedPhotoHead(f.options,f.request([],'999'))).status,'superseded')
  assert.deepEqual((await readManagedPhotoHead(f.staff,f.head)).photos,[f.reference])
  assert.equal((await publishManagedPhotoHead(f.options,f.request([],'2000'))).revision,2)
  assert.deepEqual((await readManagedPhotoHead(f.staff,f.head)).photos,[])
  assert.equal(f.db.rows.get(f.base+'/managedPhotoCursor/current').revision,2)
})
test('normal read needs accepted reference and rechecks after provider removal',async()=>{
  const f=fixture(),blob={...f.head,reference:f.reference}
  await assert.rejects(readManagedPhotoBlob(f.staff,blob),/denied/)
  await assert.rejects(publishManagedPhotoHead(f.staff,f.request()),/denied/)
  await publishManagedPhotoHead(f.options,f.request())
  assert.deepEqual(await readManagedPhotoBlob(f.staff,blob),f.bytes)
  f.adapter.read=async()=>{await publishManagedPhotoHead(f.options,f.request([],'2000'));return Buffer.from(f.bytes)}
  await assert.rejects(readManagedPhotoBlob(f.staff,blob),/denied/)
})
test('bounded contiguous change pages, latest head only, deleted product metadata suppressed',async()=>{
  const f=fixture(),q={scope:f.scope,afterRevision:0,limit:1}
  assert.deepEqual(await readManagedPhotoChanges(f.staff,q),{targetRevision:0,throughRevision:0,changes:[]})
  await publishManagedPhotoHead(f.options,f.request())
  await publishManagedPhotoHead(f.options,f.request([],'2000'))
  const first=await readManagedPhotoChanges(f.staff,q)
  assert.equal(first.targetRevision,2);assert.equal(first.throughRevision,1)
  assert.equal(first.changes[0].head.revision,2);assert.deepEqual(first.changes[0].head.photos,[])
  f.db.rows.get(f.base+'/publicHeads/products-'+f.productId).deleted=true
  assert.equal((await readManagedPhotoChanges(f.staff,q)).changes[0].head,null)
  f.db.rows.delete(f.base+'/managedPhotoCommits/0000000000000001')
  await assert.rejects(readManagedPhotoChanges(f.staff,q),/verification-failed/)
})
