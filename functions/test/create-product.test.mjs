import assert from 'node:assert/strict'
import { test } from 'node:test'
import { randomUUID } from 'node:crypto'
import { db, fixture, until } from './helpers.mjs'
import { canonical, digest } from '../src/commit.mjs'
import { processRequest } from '../src/process-request.mjs'
import { validateRequest } from '../src/validate.mjs'
const max='9223372036854775807'
function opening(f, quantity=max) {
  const r=f.req()
  r.kind='create-product'
  r.changes[0].fields.openingStock={quantity,recordedAtMillis:max}
  return r
}
async function submit(f,r) {
  await f.base.collection('requests').doc(r.operationId).create(r)
  return until(async()=>(await f.base.collection('results').doc(r.operationId).get()).data(),'create-product exported trigger')
}
const stock=(f,r)=>db.doc(`shops/${f.shopId}/stockBalances/${r.changes.find(c=>c.recordKey.startsWith('products-')).recordKey.slice(9)}`)
const receipt=(f,r)=>db.doc(`shops/${f.shopId}/stockOperations/${r.operationId}`)
async function raw(ref) {
  const response=await fetch(`http://${process.env.FIRESTORE_EMULATOR_HOST}/v1/projects/demo-bikepart-permissions/databases/(default)/documents/${ref.path}`,{headers:{Authorization:'Bearer owner'}})
  assert.equal(response.status,200)
  return (await response.json()).fields
}
test('existing live product identity rejects opening and rolls back its sibling new category',async()=> {
  const f=await fixture(),seed=f.req(),key=seed.changes[0].recordKey
  assert.equal((await submit(f,seed)).status,'applied')
  const r=opening(f,'4');r.changes[0].recordKey=key;r.changes[0].fields.sku=seed.changes[0].fields.sku
  const categoryId=randomUUID();r.changes[0].fields.categoryAttributes.categoryId=categoryId
  r.changes.push({audience:'public',recordKey:`categories-${categoryId}`,fields:{name:'Must not exist',position:'0'},dependencies:[]})
  const before=(await f.base.collection('publicHeads').doc(key).get()).data()
  const result=await submit(f,r)
  assert.equal(result.code,'product-identity-exists')
  assert.deepEqual((await f.base.collection('publicHeads').doc(key).get()).data(),before)
  assert.equal((await f.base.collection('publicHeads').doc(`categories-${categoryId}`).get()).exists,false)
  assert.equal((await stock(f,r).get()).exists,false)
  assert.equal((await receipt(f,r).get()).exists,false)
  assert.equal((await f.base.collection('publicCommits').get()).size,1)
})
test('opening retries after movement preserve immutable result and never reseed stock',async()=> {
  const f=await fixture(),r=opening(f,'9'),first=await submit(f,r)
  assert.equal(first.status,'applied')
  await stock(f,r).update({onHand:3n,revision:1,operationId:randomUUID()})
  const before=await raw(stock(f,r)),op=await raw(receipt(f,r))
  for(let i=0;i<2;i++)assert.deepEqual(await processRequest(db,f.shopId,r),first)
  const reused=structuredClone(r);reused.changes[0].fields.openingStock.quantity='8'
  assert.equal((await processRequest(db,f.shopId,reused)).code,'identity-reuse')
  assert.deepEqual((await f.base.collection('results').doc(r.operationId).get()).data(),first)
  assert.deepEqual(await raw(stock(f,r)),before);assert.deepEqual(await raw(receipt(f,r)),op)
  assert.equal((await f.base.collection('publicCommits').get()).size,1)
  const other={...r,operationId:randomUUID()}
  assert.equal((await processRequest(db,f.shopId,other)).status,'rejected')
})
test('missing category waits without opening effects then exported dependency trigger applies once',async()=> {
  const f=await fixture(),r=opening(f,'0'),categoryId=randomUUID()
  r.changes[0].fields.categoryAttributes.categoryId=categoryId
  assert.equal((await submit(f,r)).status,'waiting-dependency')
  assert.equal((await stock(f,r).get()).exists,false);assert.equal((await receipt(f,r).get()).exists,false)
  assert.equal((await f.base.collection('publicCommits').get()).size,0)
  const parent=f.req(`categories-${categoryId}`,{name:'Dependency'})
  assert.equal((await submit(f,parent)).status,'applied')
  await until(async()=>(await f.base.collection('results').doc(r.operationId).get()).data()?.status==='applied','opening dependency wake')
  assert.equal((await raw(stock(f,r))).onHand.integerValue,'0')
})
test('permission revoked while dependency waits rejects without opening effects',async()=> {
  const f=await fixture(),r=opening(f,'5')
  r.changes[0].fields.categoryAttributes.categoryId=randomUUID()
  assert.equal((await submit(f,r)).status,'waiting-dependency')
  await db.doc(`shops/${f.shopId}/members/admin`).update({active:false})
  assert.equal((await processRequest(db,f.shopId,r)).code,'permission-denied')
  assert.equal((await stock(f,r).get()).exists,false);assert.equal((await receipt(f,r).get()).exists,false)
})
test('opening scalar and privacy injection fail closed for commands and ordinary writers',async()=> {
  const f=await fixture(),r=opening(f)
  for(const value of ['-1','01','9223372036854775808',1,null])for(const key of ['quantity','recordedAtMillis']) {
    const bad=structuredClone(r);bad.changes[0].fields.openingStock[key]=value
    assert.throws(()=>validateRequest(bad))
  }
  for(const field of ['onHand','buyingPrice','privatePhoto','customer']) {
    const bad=structuredClone(r);bad.changes[0].fields[field]='synthetic'
    assert.throws(()=>validateRequest(bad))
  }
  for(const kind of ['create','edit','restore'])assert.throws(()=>validateRequest({...r,kind}))
  const bad=structuredClone(r);bad.changes[0].fields.categoryAttributes.attributes={secret:'unsupported'}
  assert.throws(()=>validateRequest(bad))
})
test('console openingStock and onHand injection never reaches accepted heads or stock',async()=> {
  for(const field of ['openingStock','onHand']) {
    const f=await fixture(),r=opening(f),key=r.changes[0].recordKey
    const {openingStock,...fields}=r.changes[0].fields
    await f.base.collection('publicRecords').doc(key).set({...fields,[field]:field==='openingStock'?openingStock:'7'})
    await until(async()=>(await f.base.collection('consoleErrors').get()).size>0,'console injection rejected')
    assert.equal((await f.base.collection('publicHeads').doc(key).get()).exists,false)
    assert.equal((await stock(f,r).get()).exists,false)
    assert.equal((await f.base.collection('publicCommits').get()).size,0)
  }
})
test('create-product permits only one product and its optional matching category',async()=> {
  const f=await fixture(),r=opening(f),category={audience:'public',recordKey:`categories-${f.categoryId}`,fields:{name:'Synthetic',position:'0'},dependencies:[]}
  const bad=[[],[category],[...r.changes,{...category,recordKey:`categories-${randomUUID()}`}],[...r.changes,opening(f).changes[0]],[...r.changes,{audience:'private',recordKey:`productCosts-${randomUUID()}`,fields:{buyingPrice:'1'},dependencies:[]}]]
  for(const changes of bad)assert.throws(()=>validateRequest({...r,changes}),undefined,JSON.stringify(changes))
  validateRequest({...r,changes:[...r.changes,category]})
})
test('create-product returns terminal rejection for prior stock balance or operation without business writes',async()=> {
  for(const target of [stock,receipt]) {
    const f=await fixture(),r=opening(f,'7'),ref=target(f,r)
    await ref.create({synthetic:'preserve'})
    const result=await processRequest(db,f.shopId,r).catch(e=>({status:'transaction-error',code:e.code}))
    assert.equal(result.status,'rejected')
    assert.equal(result.code,'stock-identity-exists')
    assert.deepEqual(await submit(f,r),result)
    assert.deepEqual((await ref.get()).data(),{synthetic:'preserve'})
    assert.equal((await f.base.collection('publicCommits').get()).size,0)
    assert.equal((await f.base.collection('publicHeads').doc(r.changes[0].recordKey).get()).exists,false)
  }
})
test('create-product rejects a retained tombstone before stock initialization',async()=> {
  const f=await fixture(),r=opening(f,'7'),key=r.changes[0].recordKey
  await f.base.collection('publicHeads').doc(key).set({recordKey:key,fields:{},stamps:{},deleted:true,dependencies:[]})
  const before=(await f.base.collection('publicHeads').doc(key).get()).data()
  const result=await submit(f,r)
  assert.equal(result.status,'rejected')
  assert.equal(result.code,'product-identity-exists')
  assert.deepEqual((await f.base.collection('publicHeads').doc(key).get()).data(),before)
  assert.equal((await stock(f,r).get()).exists,false)
  assert.equal((await receipt(f,r).get()).exists,false)
  assert.equal((await f.base.collection('publicCommits').get()).size,0)
})
test('archived product creation is terminally rejected without poisoning the public stream or writing stock',async()=> {
  const f=await fixture(),r=opening(f,'3'),categoryId=randomUUID()
  r.changes[0].fields.archived=true
  r.changes[0].fields.categoryAttributes.categoryId=categoryId
  r.changes.push({audience:'public',recordKey:`categories-${categoryId}`,fields:{name:'Must roll back',position:'0'},dependencies:[]})
  const result=await submit(f,r)
  assert.equal(result.status,'rejected')
  assert.equal(result.code,'unsupported-created-lifecycle')
  assert.equal((await stock(f,r).get()).exists,false)
  assert.equal((await receipt(f,r).get()).exists,false)
  assert.equal((await f.base.collection('publicHeads').doc(r.changes[0].recordKey).get()).exists,false)
  assert.equal((await f.base.collection('publicHeads').doc(`categories-${categoryId}`).get()).exists,false)
  assert.equal((await f.base.collection('publicCommits').get()).size,0)
  assert.equal((await f.base.collection('head').doc('public').get()).exists,false)
})
test('create-product exported trigger atomically publishes sanitized product and exact int64 opening proof',async()=> {
  const f=await fixture(),r=opening(f), key=r.changes[0].recordKey, productId=key.slice(9)
  const result=await submit(f,r)
  assert.equal(result.status,'applied',JSON.stringify(result))
  const balance=await raw(stock(f,r)), operation=await raw(receipt(f,r))
  assert.equal(balance.onHand.integerValue,max)
  assert.equal(balance.revision.integerValue,'0')
  assert.equal(balance.allocatedQuantity.integerValue,'0')
  assert.equal(balance.datasetId.stringValue,f.datasetId)
  assert.equal(balance.operationId.stringValue,r.operationId)
  assert.equal(operation.quantity.integerValue,max)
  assert.equal(operation.resultBalance.integerValue,max)
  assert.equal(operation.kind.stringValue,'opening')
  assert.deepEqual(Object.keys(operation).sort(),['actorUid','datasetId','productId','kind','payloadJson','operationId','quantity','expectedBefore','beforeBalance','correctionKind','reason','saleId','designationId','outcome','conflict','resultBalance','resultRevision'].sort())
  for(const field of ['expectedBefore','beforeBalance','resultRevision'])assert.equal(operation[field].integerValue,'0')
  for(const field of ['correctionKind','reason','saleId','designationId','conflict'])assert.equal(operation[field].stringValue,'')
  assert.equal(operation.actorUid.stringValue,r.actorUid);assert.equal(operation.datasetId.stringValue,f.datasetId)
  assert.equal(operation.productId.stringValue,productId);assert.equal(operation.operationId.stringValue,r.operationId)
  assert.equal(operation.outcome.stringValue,'confirmed')
  assert.equal(operation.payloadJson.stringValue,canonical({kind:'opening',...r.changes[0].fields.openingStock}))
  for(const collection of ['publicHeads','publicRecords']) {
    const data=(await f.base.collection(collection).doc(key).get()).data()
    assert.equal(Object.hasOwn(data.fields??data,'openingStock'),false)
  }
  const commit=(await f.base.collection('publicCommits').get()).docs[0].data()
  assert.deepEqual(commit.stockInitializations,[{productId,operationId:r.operationId,quantity:max,recordedAtMillis:max}])
  const {digest:hash,...payload}=commit;assert.equal(hash,digest(payload))
  assert.equal(JSON.stringify(commit.chunks).includes('openingStock'),false)
})
test('create-product applies with a new category and retains its canonical claim across Node upgrades', async () => {
  const f = await fixture()
  const r = opening(f, '3')
  const categoryId = randomUUID()
  r.changes[0].fields.categoryAttributes.categoryId = categoryId
  r.changes.push({audience:'public', recordKey:`categories-${categoryId}`,
    fields:{name:'Ｃafé Straße', position:'0'}, dependencies:[]})
  const result = await submit(f, r)
  assert.equal(result.status, 'applied', result.code)
  assert.equal((await f.base.collection('publicHeads').doc(r.changes[0].recordKey).get()).data().fields.priceRupees, '25')
  const duplicate = f.req(`categories-${randomUUID()}`, {name:'CAFÉ STRASSE', position:'0'})
  assert.equal((await submit(f, duplicate)).code, 'duplicate-normalized-name')
})

test('initial private cost and immutable opening history never leak publicly or reseed stock',async()=> {
  const f=await fixture(),r=opening(f,'3'),key=r.changes[0].recordKey,id=key.slice(9)
  const created=await submit(f,r);assert.equal(created.status,'applied')
  const cost=f.req(`productCosts-${id}`,{buyingPrice:'100'},{kind:'edit'})
  cost.changes[0].dependencies=[key]
  cost.changes.push({audience:'private',recordKey:`openingCosts-${id}`,fields:{openingOperationId:r.operationId,buyingPrice:'100'},dependencies:[key]})
  const first=await submit(f,cost);assert.equal(first.status,'applied')
  assert.deepEqual(await processRequest(db,f.shopId,cost),first)
  const openingHead=f.base.collection('privateHeads').doc(`openingCosts-${id}`)
  const currentHead=f.base.collection('privateHeads').doc(`productCosts-${id}`)
  const history=(await openingHead.get()).data()
  assert.equal(history.fields.buyingPrice,'100')
  assert.equal((await currentHead.get()).data().fields.buyingPrice,'100')
  const later=f.req(`productCosts-${id}`,{buyingPrice:'180'},{kind:'edit',editedAtMillis:String(Number(cost.editedAtMillis)+1)})
  later.changes[0].dependencies=[key]
  assert.equal((await submit(f,later)).status,'applied')
  assert.equal((await currentHead.get()).data().fields.buyingPrice,'180')
  assert.deepEqual((await openingHead.get()).data(),history)
  const forged={...structuredClone(cost),operationId:randomUUID(),editedAtMillis:String(Number(later.editedAtMillis)+1)}
  forged.changes=[forged.changes[1]];forged.changes[0].fields.buyingPrice='101'
  assert.equal((await processRequest(db,f.shopId,forged)).code,'immutable-opening-cost')
  assert.deepEqual((await openingHead.get()).data(),history)
  const noEvidence=structuredClone(forged);noEvidence.operationId=randomUUID()
  noEvidence.changes[0].recordKey=`openingCosts-${randomUUID()}`
  noEvidence.changes[0].dependencies=[noEvidence.changes[0].recordKey.replace('openingCosts-','products-')]
  assert.equal((await processRequest(db,f.shopId,noEvidence)).code,'invalid-opening-cost-evidence')
  await db.doc(`shops/${f.shopId}/members/staff`).set({active:true,role:'staff',permissions:['editProducts']})
  const staff={...structuredClone(cost),operationId:randomUUID(),actorUid:'staff'}
  assert.equal((await processRequest(db,f.shopId,staff)).code,'permission-denied')
  for (const collection of ['publicHeads','publicCommits','publicRecords']) {
    const rows=await f.base.collection(collection).get()
    for (const row of rows.docs) {
      assert.equal(JSON.stringify(row.data()).includes('buyingPrice'),false)
      assert.equal(JSON.stringify(row.data()).includes('openingCosts-'),false)
    }
  }
  assert.equal((await raw(stock(f,r))).onHand.integerValue,'3')
  assert.equal((await db.collection(`shops/${f.shopId}/stockOperations`).get()).size,1)
})
