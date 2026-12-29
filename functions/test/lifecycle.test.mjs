import assert from 'node:assert/strict'
import { test } from 'node:test'
import { db, fixture, until, catalogTestTransaction, isPrimaryCatalogFixture } from './helpers.mjs'
import { randomUUID } from 'node:crypto'
import { retryConsole } from '../src/process-console.mjs'
import { processRequest } from '../src/process-request.mjs'

// Existing lifecycle contract verification through exported request/console triggers.
async function submit(f,r) {
  if(isPrimaryCatalogFixture(r))return catalogTestTransaction(db,f.shopId,r)
  await f.base.collection('requests').doc(r.operationId).create(r)
  return until(async()=>(await f.base.collection('results').doc(r.operationId).get()).data(),'lifecycle request result')
}
test('trusted catalog lifecycle requires current Admin and newer explicit restore, retaining finances',async()=> {
  const f=await fixture(), create=f.req(), key=create.changes[0].recordKey, productId=key.slice('products-'.length)
  const shop=db.doc(`shops/${f.shopId}`)
  const retained=[['stockBalances',productId,{datasetId:f.datasetId,onHand:9,revision:3,allocatedQuantity:2}],['stockOperations','old-operation',{kind:'arrival',quantity:9}],['sales','old-sale',{quantity:2,synthetic:'retained receipt'}]]
  for(const [collection,id,data] of retained)await shop.collection(collection).doc(id).set(data)
  assert.equal((await submit(f,create)).status,'applied')
  const t=BigInt(create.editedAtMillis)
  const request=(kind,delta,extras={})=>f.req(key,{}, {kind,editedAtMillis:String(t+delta),...extras})
  await shop.collection('members').doc('editor').set({active:true,role:'staff',permissions:['editProducts']})
  await shop.collection('members').doc('revoked').set({active:false,role:'admin',permissions:[]})
  const before=(await f.base.collection('publicHeads').doc(key).get()).data()
  assert.equal((await submit(f,request('delete',5n,{actorUid:'revoked'}))).code,'permission-denied')
  assert.deepEqual((await f.base.collection('publicHeads').doc(key).get()).data(),before)
  const deletion=request('delete',10n)
  assert.equal((await submit(f,deletion)).status,'applied')
  assert.equal((await processRequest(db,f.shopId,deletion)).status,'applied') // immutable retry
  const tombstone=(await f.base.collection('publicHeads').doc(key).get()).data()
  assert.equal(tombstone.deleted,true)
  assert.equal((await shop.collection('sync').doc('live').get()).data().checkoutFence,undefined,'catalog cannot mutate authority marker')
  assert.equal(tombstone.stamps.$deleted.operationId,deletion.operationId)
  assert.equal(tombstone.stamps.$deleted.editedAtMillis,deletion.editedAtMillis)
  assert.equal((await submit(f,request('restore',20n,{actorUid:'editor'}))).code,'restore-requires-admin')
  assert.equal((await submit(f,request('restore',20n,{actorUid:'revoked'}))).code,'permission-denied')
  assert.equal((await submit(f,request('restore',9n))).status,'superseded')
  for(const delta of [1n,30n]) {
    const edit=f.req(key,{title:'Late offline edit'},{kind:'edit',editedAtMillis:String(t+delta)})
    assert.equal((await submit(f,edit)).code,'product-deleted')
  }
  assert.deepEqual((await f.base.collection('publicHeads').doc(key).get()).data(),tombstone)
  assert.equal((await f.base.collection('publicRecords').doc(key).get()).exists,false)
  assert.equal((await submit(f,request('restore',20n))).status,'applied')
  const restored=(await f.base.collection('publicHeads').doc(key).get()).data()
  assert.equal(restored.deleted,false)
  assert.deepEqual(restored.fields,create.changes[0].fields)
  assert.equal((await submit(f,request('delete',19n))).status,'superseded')
  assert.equal((await shop.collection('sync').doc('live').get()).data().checkoutFence,undefined,'catalog cannot mutate authority marker')
  for(const [collection,id,data] of retained)assert.deepEqual((await shop.collection(collection).doc(id).get()).data(),data)
})
test('direct lifecycle mutations cannot bypass signed primary before selection or with stale marker',async()=>{
  for(const checkoutFence of [0,Number.MAX_SAFE_INTEGER,-1,1.5,null,'1']){
    const f=await fixture(),create=f.req(),key=create.changes[0].recordKey
    assert.equal((await catalogTestTransaction(db,f.shopId,create)).status,'applied')
    const marker=db.doc(`shops/${f.shopId}/sync/live`)
    await marker.update({checkoutFence})
    const before=(await f.base.collection('publicHeads').doc(key).get()).data()
    for(const kind of ['delete','restore']){
      const request=f.req(key,{}, {kind,editedAtMillis:String(Date.now())})
      assert.equal((await processRequest(db,f.shopId,request)).code,'primary-authority-required')
    }
    const archive=f.req(key,{archived:true},{kind:'edit',editedAtMillis:String(Date.now())})
    await f.base.collection('requests').doc(archive.operationId).create(archive)
    const result=await until(async()=>(await f.base.collection('results').doc(archive.operationId).get()).data(),'direct archive denied')
    assert.equal(result.code,'primary-authority-required')
    assert.deepEqual((await f.base.collection('publicHeads').doc(key).get()).data(),before)
    assert.equal((await f.base.collection('publicCommits').get()).size,1)
    assert.equal((await marker.get()).data().checkoutFence,checkoutFence)
  }
})
test('copied mirror token cannot authorize product harddelete; console repairs record instead',async()=>{
 const f=await fixture(),create=f.req(),key=create.changes[0].recordKey
 assert.equal((await catalogTestTransaction(db,f.shopId,create)).status,'applied')
 const ref=f.base.collection('publicRecords').doc(key),mirror=(await ref.get()).data()._mirror
 await ref.update({title:'Console edit with copied token',_mirror:mirror})
 await until(async()=>(await f.base.collection('publicHeads').doc(key).get()).data()?.fields.title==='Console edit with copied token','copied-token edit')
 await until(async()=>(await ref.get()).data()?._mirror?.token!==mirror.token,'copied-token repair')
 const accepted=(await f.base.collection('publicHeads').doc(key).get()).data()
 const count=(await f.base.collection('publicCommits').get()).size
 await ref.delete()
 await until(async()=>(await f.base.collection('consoleErrors').get()).docs.some(x=>x.data().code==='primary-authority-required'),'console delete denied')
 await until(async()=>(await ref.get()).data()?.title==='Console edit with copied token','record repaired')
 await retryConsole(db,f.shopId,f.epoch);await retryConsole(db,f.shopId,f.epoch)
 assert.equal((await f.base.collection('publicHeads').doc(key).get()).data().deleted,false)
 assert.deepEqual((await f.base.collection('publicHeads').doc(key).get()).data().fields,accepted.fields)
 assert.equal((await f.base.collection('publicCommits').get()).size,count)
 assert.equal((await db.doc(`shops/${f.shopId}/sync/live`).get()).data().checkoutFence,undefined)
})
