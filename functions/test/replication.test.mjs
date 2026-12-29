import assert from 'node:assert/strict'
import { test } from 'node:test'
import { randomUUID } from 'node:crypto'
import { db, fixture, until, catalogTestTransaction } from './helpers.mjs'
import { processRequest } from '../src/process-request.mjs'
import { memoryStore } from './memory-store.mjs'
test('incomplete accepted stamps reject without announcing a complete manifest',async()=> {
  const f=await fixture(), seed=f.req(`categories-${randomUUID()}`,{name:'Synthetic complete category'})
  assert.equal((await catalogTestTransaction(db,f.shopId,seed)).status,'applied')
  const key=seed.changes[0].recordKey, ref=f.base.collection('publicHeads').doc(key)
  // Simulate incomplete trusted/imported evidence, not an allowed client write.
  await ref.update({stamps:{}})
  const before=(await ref.get()).data(), cursor=(await f.base.collection('head').doc('public').get()).data()
  const r=f.req(key,{position:'2'},{kind:'edit',editedAtMillis:String(Date.now())})
  await f.base.collection('requests').doc(r.operationId).create(r)
  const result=await until(async()=>(await f.base.collection('results').doc(r.operationId).get()).data(),'incomplete evidence result')
  assert.equal(result.status,'rejected')
  assert.equal(result.code,'incomplete-commit')
  assert.deepEqual((await ref.get()).data(),before)
  assert.deepEqual((await f.base.collection('head').doc('public').get()).data(),cursor)
  assert.equal((await f.base.collection('publicCommits').get()).size,1)
  assert.deepEqual(await catalogTestTransaction(db,f.shopId,r),result)
})

test('bounded manifests reject aggregate dependency overflow before any publication',async()=> {
  const f=await fixture(), dependencies=Array.from({length:17},()=>`categories-${randomUUID()}`)
  const batch=db.batch()
  for(const [i,key] of dependencies.entries())batch.set(f.base.collection('publicHeads').doc(key),{recordKey:key,fields:{name:`Parent ${i}`},stamps:{},deleted:false,dependencies:[]})
  await batch.commit()
  const r=f.req(`categories-${randomUUID()}`,{name:'Must not publish'})
  r.changes[0].dependencies=dependencies.slice(0,8)
  r.changes.push({...r.changes[0],recordKey:`categories-${randomUUID()}`,fields:{name:'Sibling must not publish'},dependencies:dependencies.slice(8)})
  await f.base.collection('requests').doc(r.operationId).create(r)
  const result=await until(async()=>(await f.base.collection('results').doc(r.operationId).get()).data(),'bounded dependency result')
  assert.equal(result.status,'rejected')
  assert.equal(result.code,'commit-dependency-budget')
  assert.deepEqual(await catalogTestTransaction(db,f.shopId,r),result)
  assert.equal((await f.base.collection('head').doc('public').get()).exists,false)
  assert.equal((await f.base.collection('publicCommits').get()).size,0)
  for(const change of r.changes) {
    assert.equal((await f.base.collection('publicHeads').doc(change.recordKey).get()).exists,false)
    assert.equal((await f.base.collection('publicRecords').doc(change.recordKey).get()).exists,false)
  }
})

test('oversized combined accepted payload rejects explicitly without truncating or advancing',async()=> {
  const f=await fixture(), keys=[]
  for(let i=0;i<16;i++) {
    const seed=f.req(undefined,{title:'界'.repeat(4096),description:'界'.repeat(4096)})
    keys.push(seed.changes[0].recordKey)
    assert.equal((await catalogTestTransaction(db,f.shopId,seed)).status,'applied')
  }
  const before=await Promise.all(keys.map(async key=>(await f.base.collection('publicHeads').doc(key).get()).data()))
  const cursor=(await f.base.collection('head').doc('public').get()).data()
  const r=f.req(keys[0],{threshold:'3'},{kind:'edit',editedAtMillis:String(Date.now())})
  r.changes=keys.map(recordKey=>({...r.changes[0],recordKey}))
  await f.base.collection('requests').doc(r.operationId).create(r)
  const result=await until(async()=>(await f.base.collection('results').doc(r.operationId).get()).data(),'bounded byte result')
  assert.equal(result.status,'rejected')
  assert.equal(result.code,'commit-byte-budget')
  assert.deepEqual(await catalogTestTransaction(db,f.shopId,r),result)
  assert.deepEqual((await f.base.collection('head').doc('public').get()).data(),cursor)
  assert.equal((await f.base.collection('publicCommits').get()).size,16)
  for(let i=0;i<keys.length;i++)assert.deepEqual((await f.base.collection('publicHeads').doc(keys[i]).get()).data(),before[i])
  const small=f.req(keys[0],{threshold:'3'},{kind:'edit',editedAtMillis:r.editedAtMillis})
  assert.equal((await catalogTestTransaction(db,f.shopId,small)).status,'applied')
  const commit=(await f.base.collection('publicCommits').doc('0000000000000017').get()).data()
  assert.equal(commit.complete,true)
  assert.equal(commit.chunks[0].changes[0].fields.description,'界'.repeat(4096))
  assert.equal(commit.chunks[0].changes[0].fields.title,'界'.repeat(4096))
})

test('duplicateRequestIsIdempotent', async () => {
  const f = await fixture(), r = f.req()
  const first = await catalogTestTransaction(db,f.shopId,r)
  const second = await catalogTestTransaction(db,f.shopId,r)
  assert.equal(first.status,'applied'); assert.deepEqual(second,first)
  assert.equal((await f.base.collection('publicCommits').get()).size,1)
  const reused = await catalogTestTransaction(db,f.shopId,{...r,changes:[{...r.changes[0],fields:{title:'different'}}]})
  assert.equal(reused.code,'identity-reuse')
  assert.deepEqual((await f.base.collection('results').doc(r.operationId).get()).data(),first)
})
test('product edit rejects an absent accepted identity even with complete create fields', async () => {
  const f=await fixture(), create=f.req(), key=create.changes[0].recordKey
  const existing=f.req();await catalogTestTransaction(db,f.shopId,existing)
  const existingKey=existing.changes[0].recordKey
  const before=(await f.base.collection('publicHeads').doc(existingKey).get()).data()
  const cursor=(await f.base.collection('head').doc('public').get()).data()
  // A complete payload must fail because the head is missing, not incomplete-record.
  // Include a valid sibling edit to prove rejection is atomic across the request.
  const edit={...create,kind:'edit',changes:[...create.changes,{audience:'public',recordKey:existingKey,fields:{title:'Must roll back'},dependencies:[]}]}
  const result=await catalogTestTransaction(db,f.shopId,edit)
  assert.equal(result.status,'rejected')
  assert.equal(result.code,'missing-existing-product')
  assert.deepEqual((await f.base.collection('results').doc(edit.operationId).get()).data(),result)
  assert.equal((await f.base.collection('publicHeads').doc(key).get()).exists,false)
  assert.equal((await f.base.collection('publicRecords').doc(key).get()).exists,false)
  assert.deepEqual((await f.base.collection('publicHeads').doc(existingKey).get()).data(),before)
  assert.deepEqual((await f.base.collection('head').doc('public').get()).data(),cursor)
  assert.equal((await f.base.collection('publicCommits').get()).size,1)
  assert.deepEqual(await catalogTestTransaction(db,f.shopId,edit),result)
  const partial=f.req(key,{title:'Patch only'},{kind:'edit'})
  assert.equal((await catalogTestTransaction(db,f.shopId,partial)).code,'missing-existing-product')
  // The rejected edit does not reserve the product ID or change generic create.
  assert.equal((await catalogTestTransaction(db,f.shopId,{...create,operationId:randomUUID()})).status,'applied')
})
test('lost edit acknowledgments return original results without rewriting newer or deleted heads',async()=> {
  const f=await fixture(), create=f.req(), key=create.changes[0].recordKey
  await catalogTestTransaction(db,f.shopId,create)
  const edit=f.req(key,{title:'Edited',description:'Accepted edit',priceRupees:'40',threshold:'3'}, {kind:'edit',editedAtMillis:String(BigInt(create.editedAtMillis)+10n)})
  const accepted=await catalogTestTransaction(db,f.shopId,edit)
  assert.equal(accepted.status,'applied')
  const newer=f.req(key,{title:'Newer'}, {kind:'edit',editedAtMillis:String(BigInt(create.editedAtMillis)+20n)})
  assert.equal((await catalogTestTransaction(db,f.shopId,newer)).status,'applied')
  const stale=f.req(key,{title:'Older'}, {kind:'edit',editedAtMillis:String(BigInt(create.editedAtMillis)+1n)})
  const superseded=await catalogTestTransaction(db,f.shopId,stale)
  assert.equal(superseded.status,'superseded')
  assert.deepEqual(superseded.revisions,{})
  for(const deleted of [false,true]) {
    if(deleted) await catalogTestTransaction(db,f.shopId,f.req(key,{}, {kind:'delete',editedAtMillis:String(BigInt(create.editedAtMillis)+30n)}))
    const head=(await f.base.collection('publicHeads').doc(key).get()).data()
    const cursor=(await f.base.collection('head').doc('public').get()).data()
    const count=(await f.base.collection('publicCommits').get()).size
    for(const [request,result] of [[edit,accepted],[stale,superseded],[create,(await f.base.collection('results').doc(create.operationId).get()).data()]]) {
      assert.deepEqual(await catalogTestTransaction(db,f.shopId,request),result)
      assert.deepEqual((await f.base.collection('results').doc(request.operationId).get()).data(),result)
    }
    assert.deepEqual((await f.base.collection('publicHeads').doc(key).get()).data(),head)
    assert.equal(head.fields.title,'Newer')
    assert.equal(head.fields.sku,create.changes[0].fields.sku)
    assert.equal(head.deleted,deleted)
    assert.equal((await f.base.collection('publicRecords').doc(key).get()).exists,!deleted)
    assert.deepEqual((await f.base.collection('head').doc('public').get()).data(),cursor)
    assert.equal((await f.base.collection('publicCommits').get()).size,count)
  }
})
test('actual request trigger publishes without manual revision', async () => {
  const f = await fixture(), r=f.req(`categories-${randomUUID()}`,{name:'Triggered parts'})
  await f.base.collection('requests').doc(r.operationId).create(r)
  const result = await until(async () => (await f.base.collection('results').doc(r.operationId).get()).data(),'request trigger')
  assert.equal(result.status,'applied')
  assert.equal((await f.base.collection('publicHeads').doc(r.changes[0].recordKey).get()).data().fields.name,'Triggered parts')
})
test('sameFieldLwwAndDisjointFieldsConverge', async () => {
  const f=await fixture(), a=f.req()
  await catalogTestTransaction(db,f.shopId,a)
  const b=f.req(a.changes[0].recordKey,{title:'New',description:'Remote'}, {kind:'edit', editedAtMillis:String(BigInt(a.editedAtMillis)+10n)})
  await catalogTestTransaction(db,f.shopId,b)
  const c=f.req(a.changes[0].recordKey,{title:'Old',priceRupees:'9007199254740993'}, {kind:'edit',editedAtMillis:String(BigInt(a.editedAtMillis)+1n)})
  const result=await catalogTestTransaction(db,f.shopId,c)
  assert.equal(result.status,'applied'); assert.deepEqual(result.superseded,[`${a.changes[0].recordKey}:title`])
  const h=(await f.base.collection('publicHeads').doc(a.changes[0].recordKey).get()).data()
  assert.equal(h.fields.title,'New'); assert.equal(h.fields.description,'Remote'); assert.equal(h.fields.priceRupees,'9007199254740993')
})
test('childBeforeParentEventuallyApplies', async () => {
  const f=await fixture(), id=randomUUID(), child=f.req(`models-${randomUUID()}`,{name:'Child',makeId:id,retired:false})
  assert.equal((await catalogTestTransaction(db,f.shopId,child)).status,'waiting-dependency')
  await f.base.collection('requests').doc(child.operationId).create(child)
  await catalogTestTransaction(db,f.shopId,f.req(`makes-${id}`,{name:'Parts',retired:false}))
  const result=await until(async () => {const x=(await f.base.collection('results').doc(child.operationId).get()).data();return x?.status==='applied' && x},'dependency wake')
  assert.equal(result.status,'applied')
})
test('membershipRevokedBetweenEnqueueAndCommit', async () => {
  const f=await fixture(), r=f.req()
  await db.doc(`shops/${f.shopId}/members/admin`).update({active:false})
  assert.equal((await processRequest(db,f.shopId,r)).code,'permission-denied')
  assert.equal((await f.base.collection('publicHeads').get()).size,1)
})
test('ordinary product edits reject accepted tombstones without recreating their projection',async()=> {
  const f=await fixture(), create=f.req(), key=create.changes[0].recordKey
  await catalogTestTransaction(db,f.shopId,create)
  const deletion=f.req(key,{}, {kind:'delete',editedAtMillis:String(BigInt(create.editedAtMillis)+10n)})
  await catalogTestTransaction(db,f.shopId,deletion)
  const tombstone=(await f.base.collection('publicHeads').doc(key).get()).data()
  const cursor=(await f.base.collection('head').doc('public').get()).data()
  for(const delta of [1n,20n]) {
    const edit=f.req(key,{title:'Do not resurrect',description:'Offline edit',priceRupees:'30',threshold:'2'}, {kind:'edit',editedAtMillis:String(BigInt(create.editedAtMillis)+delta)})
    const result=await catalogTestTransaction(db,f.shopId,edit)
    assert.equal(result.status,'rejected')
    assert.equal(result.code,'product-deleted')
    assert.deepEqual((await f.base.collection('results').doc(edit.operationId).get()).data(),result)
    assert.deepEqual(await catalogTestTransaction(db,f.shopId,edit),result)
    assert.deepEqual((await f.base.collection('publicHeads').doc(key).get()).data(),tombstone)
    assert.equal((await f.base.collection('publicRecords').doc(key).get()).exists,false)
    assert.deepEqual((await f.base.collection('head').doc('public').get()).data(),cursor)
    assert.equal((await f.base.collection('publicCommits').get()).size,2)
  }
})
test('explicit newer restore recreates an acknowledged tombstone projection',async()=> {
  const f=await fixture(), r=f.req(), key=r.changes[0].recordKey
  await catalogTestTransaction(db,f.shopId,r)
  const deletion=f.req(key,{}, {kind:'delete',editedAtMillis:String(BigInt(r.editedAtMillis)+10n)})
  await catalogTestTransaction(db,f.shopId,deletion)
  assert.equal((await f.base.collection('publicRecords').doc(key).get()).exists,false)
  const restore=f.req(key,{}, {kind:'restore',editedAtMillis:String(BigInt(r.editedAtMillis)+20n)})
  assert.equal((await catalogTestTransaction(db,f.shopId,restore)).status,'applied')
  assert.equal((await f.base.collection('publicRecords').doc(key).get()).data()?.title,'Pads')
})
test('two category names in one operation cannot evade normalized uniqueness',async()=> {
  const f=await fixture(), a=f.req(`categories-${randomUUID()}`,{name:'Same'}), b=f.req(`categories-${randomUUID()}`,{name:' SAME '})
  const r={...a,changes:[...a.changes,...b.changes]}
  assert.equal((await catalogTestTransaction(db,f.shopId,r)).code,'duplicate-normalized-name')
})
test('category uniqueness folds internal ASCII whitespace like Android ICU lookup v1',async()=> {
  const f=await fixture()
  await catalogTestTransaction(db,f.shopId,f.req(`categories-${randomUUID()}`,{name:' Brake\t\n  PADS '}))
  const result=await catalogTestTransaction(db,f.shopId,f.req(`categories-${randomUUID()}`,{name:'brake pads'}))
  assert.equal(result.code,'duplicate-normalized-name')
})
test('accepted category rename releases only its previous normalized claim',async()=> {
  const f=await fixture(), key=`categories-${randomUUID()}`
  await catalogTestTransaction(db,f.shopId,f.req(key,{name:'Old name'}))
  const rename=f.req(key,{name:'New name'},{kind:'edit',editedAtMillis:String(Date.now()-1000)})
  assert.equal((await catalogTestTransaction(db,f.shopId,rename)).status,'applied')
  assert.equal((await catalogTestTransaction(db,f.shopId,f.req(`categories-${randomUUID()}`,{name:' OLD  NAME '}))).status,'applied')
  assert.equal((await catalogTestTransaction(db,f.shopId,f.req(`categories-${randomUUID()}`,{name:'new name'}))).code,'duplicate-normalized-name')
})
test('concurrent renames to one name reject collision and release only the winner old claim',async()=> {
  const f=await fixture(), keys=[`categories-${randomUUID()}`,`categories-${randomUUID()}`]
  for(let i=0;i<2;i++)await catalogTestTransaction(db,f.shopId,f.req(keys[i],{name:`Before ${i}`}))
  const results=await Promise.all(keys.map(key=>catalogTestTransaction(db,f.shopId,f.req(key,{name:'Contended'},{kind:'edit',editedAtMillis:String(Date.now()-1000)}))))
  assert.deepEqual(results.map(r=>r.status).sort(),['applied','rejected'])
  assert.equal(results.find(r=>r.status==='rejected').code,'duplicate-normalized-name')
  for(let i=0;i<2;i++) {
    const reuse=await catalogTestTransaction(db,f.shopId,f.req(`categories-${randomUUID()}`,{name:`Before ${i}`}))
    assert.equal(reuse.status,results[i].status==='applied'?'applied':'rejected')
    assert.equal((await f.base.collection('publicHeads').doc(keys[i]).get()).data().fields.name,results[i].status==='applied'?'Contended':`Before ${i}`)
  }
})
test('concurrent renames of one identity release intermediate claims without losing the final claim',async()=> {
  const f=await fixture(), key=`categories-${randomUUID()}`, time=Date.now()-1000
  await catalogTestTransaction(db,f.shopId,f.req(key,{name:'Original'}))
  await Promise.all(['Intermediate','Final'].map((name,i)=>catalogTestTransaction(db,f.shopId,f.req(key,{name},{kind:'edit',editedAtMillis:String(time+i)}))))
  assert.equal((await f.base.collection('publicHeads').doc(key).get()).data().fields.name,'Final')
  for(const name of ['Original','Intermediate'])assert.equal((await catalogTestTransaction(db,f.shopId,f.req(`categories-${randomUUID()}`,{name}))).status,'applied')
  assert.equal((await catalogTestTransaction(db,f.shopId,f.req(`categories-${randomUUID()}`,{name:'FINAL'}))).code,'duplicate-normalized-name')
})
test('inactive marker blocks all changes and no public commit includes private cost',async()=> {
  const f=await fixture(), r=f.req();await db.doc(`shops/${f.shopId}/sync/live`).update({state:'preparing'})
  assert.equal((await processRequest(db,f.shopId,r)).code,'inactive-protocol')
  await db.doc(`shops/${f.shopId}/sync/live`).update({state:'active'})
  const product=f.req();await catalogTestTransaction(db,f.shopId,product)
  const key=`productCosts-${product.changes[0].recordKey.slice('products-'.length)}`
  const cost=f.req(key,{buyingPrice:'9007199254740993'})
  assert.equal((await catalogTestTransaction(db,f.shopId,cost)).status,'applied')
  const publicCommits=(await f.base.collection('publicCommits').get()).docs.map(s=>s.data())
  assert.ok(!JSON.stringify(publicCommits).includes('buyingPrice'))
  assert.equal((await f.base.collection('privateCommits').get()).size,1)
})
test('scheduled reconciliation resumes a waiting request after a missed dependency notification',async()=> {
  const f=await fixture(), category=randomUUID(), child=f.req(`models-${randomUUID()}`,{name:'Missed model',makeId:category,retired:false})
  await f.base.collection('requests').doc(child.operationId).create(child)
  await until(async()=>(await f.base.collection('results').doc(child.operationId).get()).data()?.status==='waiting-dependency','waiting result')
  await f.base.collection('publicHeads').doc(`makes-${category}`).set({recordKey:`makes-${category}`,fields:{name:'Missed notification',retired:false},stamps:{},deleted:false,dependencies:[]})
  process.env.GCLOUD_PROJECT='demo-bikepart-permissions'
  const {liveReconcile}=await import('../src/index.mjs')
  await liveReconcile.run({scheduleTime:new Date().toISOString()})
  assert.equal((await f.base.collection('results').doc(child.operationId).get()).data().status,'applied')
})
test('attempted stale SKU changes are rejected even when their LWW stamp loses', async()=> {
  const f=await fixture(), r=f.req();await catalogTestTransaction(db,f.shopId,r)
  const edit=f.req(r.changes[0].recordKey,{sku:'FORGED'},{kind:'edit',editedAtMillis:String(BigInt(r.editedAtMillis)-1n)})
  assert.equal((await catalogTestTransaction(db,f.shopId,edit)).code,'immutable-sku')
})

function photoFields(productId, version = '4') {
  return {
    productId,
    operationId: randomUUID(),
    version,
    photos: [{fileId:'file-1',sha256:'a'.repeat(64),sizeBytes:'1234'}],
  }
}

test('private productPhotos commits land only in private heads, records, and commits',async()=> {
  const store=memoryStore(), shopId=`unit-${randomUUID()}`, epoch=randomUUID(), datasetId=randomUUID()
  const base=`shops/${shopId}/liveGenerations/${epoch}`, categoryId=randomUUID(), productId=randomUUID()
  store.rows.set(`shops/${shopId}/sync/live`,{schemaVersion:2,minimumClientProtocol:2,datasetId,epoch,state:'active'})
  store.rows.set(`shops/${shopId}/members/admin`,{active:true,role:'admin',permissions:[]})
  store.rows.set(`shops/${shopId}/members/staff`,{active:true,role:'staff',permissions:['editProducts']})
  store.rows.set(`${base}/publicHeads/categories-${categoryId}`,{recordKey:`categories-${categoryId}`,fields:{name:'Synthetic category'},
    stamps:{name:{editedAtMillis:'1000',counter:'0',actorId:'admin',operationId:randomUUID()}},deleted:false,dependencies:[]})
  const request=(key,fields,extras={})=>({schemaVersion:2,datasetId,epoch,operationId:randomUUID(),actorUid:'admin',deviceId:'phone',
    kind:'create',editedAtMillis:String(Date.now()-10000),counter:'0',changes:[{audience:'public',recordKey:key,fields,dependencies:[]}],...extras})
  const product=request(`products-${productId}`,{title:'Pads',sku:`BP-${productId.toUpperCase()}`,description:'Synthetic part',
    priceRupees:'25',threshold:null,archived:false,categoryAttributes:{categoryId,attributes:{}}})
  assert.equal((await catalogTestTransaction(store,shopId,product)).status,'applied')
  const publicCommits=()=>[...store.rows.keys()].filter(path=>path.startsWith(`${base}/publicCommits/`)).length
  const previousCommits=publicCommits()
  const photo=photoFields(productId)
  const photos=request(`productPhotos-${productId}`,photo)
  photos.changes[0].audience='private'; photos.changes[0].dependencies=[`products-${productId}`]
  const key=`productPhotos-${productId}`
  const result=await catalogTestTransaction(store,shopId,photos)
  assert.equal(result.status,'applied')
  assert.deepEqual(result.revisions,{private:1})
  const head=store.rows.get(`${base}/privateHeads/${key}`)
  assert.equal(head.fields.version,'4')
  assert.equal(head.fields.photos[0].sizeBytes,'1234')
  assert.equal(head.deleted,false)
  assert.equal(store.rows.has(`${base}/privateRecords/${key}`),true)
  assert.equal([...store.rows.keys()].filter(path=>path.startsWith(`${base}/privateCommits/`)).length,1)
  assert.equal(store.rows.has(`${base}/publicHeads/${key}`),false)
  assert.equal(store.rows.has(`${base}/publicRecords/${key}`),false)
  assert.equal(publicCommits(),previousCommits)
  const commits=[...store.rows.entries()].filter(([path])=>path.startsWith(`${base}/publicCommits/`))
  assert.ok(commits.every(([,document])=>!JSON.stringify(document).includes('productPhotos-')))

  const denied=request(`productPhotos-${productId}`,photoFields(productId,'5'),{actorUid:'staff'})
  denied.changes[0].audience='private'; denied.changes[0].dependencies=[`products-${productId}`]
  const rejected=await catalogTestTransaction(store,shopId,denied)
  assert.equal(rejected.status,'rejected')
  assert.equal(rejected.code,'permission-denied')
  assert.equal(store.rows.get(`${base}/privateHeads/${key}`).fields.version,'4')

  const deletion=request(`productPhotos-${productId}`,{},{kind:'delete',editedAtMillis:String(BigInt(photos.editedAtMillis)+10n)})
  deletion.changes[0].audience='private'; deletion.changes[0].dependencies=[`products-${productId}`]
  assert.equal((await catalogTestTransaction(store,shopId,deletion)).status,'applied')
  const tombstone=store.rows.get(`${base}/privateHeads/${key}`)
  assert.equal(tombstone.deleted,true)
  assert.ok(tombstone.stamps.$deleted)
  assert.equal(tombstone.fields.version,'4')
  assert.equal([...store.rows.keys()].filter(path=>path.startsWith(`${base}/privateCommits/`)).length,2)
  assert.equal(store.rows.has(`${base}/publicHeads/${key}`),false)
  assert.equal(publicCommits(),previousCommits)
})

test('duplicate private productPhotos request does not add a head or commit',async()=> {
  const store=memoryStore(), shopId=`unit-${randomUUID()}`, epoch=randomUUID(), datasetId=randomUUID()
  const base=`shops/${shopId}/liveGenerations/${epoch}`, categoryId=randomUUID(), productId=randomUUID()
  store.rows.set(`shops/${shopId}/sync/live`,{schemaVersion:2,minimumClientProtocol:2,datasetId,epoch,state:'active'})
  store.rows.set(`shops/${shopId}/members/admin`,{active:true,role:'admin',permissions:[]})
  store.rows.set(`${base}/publicHeads/categories-${categoryId}`,{recordKey:`categories-${categoryId}`,fields:{name:'Synthetic category'},
    stamps:{name:{editedAtMillis:'1000',counter:'0',actorId:'admin',operationId:randomUUID()}},deleted:false,dependencies:[]})
  const request=(key,fields,extras={})=>({schemaVersion:2,datasetId,epoch,operationId:randomUUID(),actorUid:'admin',deviceId:'phone',
    kind:'create',editedAtMillis:String(Date.now()-10000),counter:'0',changes:[{audience:'public',recordKey:key,fields,dependencies:[]}],...extras})
  const product=request(`products-${productId}`,{title:'Pads',sku:`BP-${productId.toUpperCase()}`,description:'Synthetic part',
    priceRupees:'25',threshold:null,archived:false,categoryAttributes:{categoryId,attributes:{}}})
  assert.equal((await catalogTestTransaction(store,shopId,product)).status,'applied')
  const photos=request(`productPhotos-${productId}`,photoFields(productId))
  photos.changes[0].audience='private'; photos.changes[0].dependencies=[`products-${productId}`]
  const key=`productPhotos-${productId}`
  const first=await catalogTestTransaction(store,shopId,photos)
  assert.equal(first.status,'applied')
  const headBefore=structuredClone(store.rows.get(`${base}/privateHeads/${key}`))
  const second=await catalogTestTransaction(store,shopId,photos)
  assert.deepEqual(second,first)
  assert.deepEqual(store.rows.get(`${base}/results/${photos.operationId}`),first)
  assert.deepEqual(store.rows.get(`${base}/privateHeads/${key}`),headBefore)
  assert.equal([...store.rows.keys()].filter(path=>path.startsWith(`${base}/privateHeads/`)).length,1)
  assert.equal([...store.rows.keys()].filter(path=>path.startsWith(`${base}/privateCommits/`)).length,1)
  assert.equal(store.rows.get(`${base}/privateHeads/${key}`).fields.version,'4')
  assert.equal(store.rows.has(`${base}/publicHeads/${key}`),false)
})

test('customer contacts converge from confirmed sales without editing receipt, stock or public views',async()=>{
  const {processCustomerContactRequest,customerContactId}=await import('../src/customer-contacts.mjs')
  const f=await fixture(), phone='919876543210'
  const shop=f.base.parent.parent
  const a='00000000-0000-0000-0000-000000000001', b='00000000-0000-0000-0000-000000000002'
  const c='00000000-0000-0000-0000-000000000003', d='00000000-0000-0000-0000-000000000004'
  await shop.collection('members').doc('cashier').set({active:true,role:'staff',permissions:['checkout']})
  await shop.collection('members').doc('observer').set({active:true,role:'staff',permissions:['readSales']})
  async function seed(saleId,actorUid,recordedAt,name,address,receiptPhone='98765 43210') {
    const sale={datasetId:f.datasetId,actorUid,outcome:'confirmed',receipt:{recordedAt,customer:name,customerPhone:receiptPhone}}
    await shop.collection('sales').doc(saleId).set(sale)
    await f.base.collection('customerContactRequests').doc(saleId).create({datasetId:f.datasetId,epoch:f.epoch,actorUid,saleId,phone,address})
    return sale
  }
  const newer=await seed(b,'cashier',20,'  Synthetic newer  ','')
  const older=await seed(a,'admin',10,'Synthetic older','Synthetic address')
  const blank=await seed(c,'admin',30,'','')
  await seed(d,'observer',40,'Synthetic denied','Denied address')
  await Promise.all([a,b,c,d].flatMap(id=>[
    processCustomerContactRequest(db,f.shopId,f.epoch,id),
    processCustomerContactRequest(db,f.shopId,f.epoch,id),
  ]))
  for (const id of [a,b,c]) assert.equal((await f.base.collection('customerContactResults').doc(id).get()).data().status,'applied')
  assert.equal((await f.base.collection('customerContactResults').doc(d).get()).data().code,'checkout-denied')
  const contacts=f.base.collection('customerContacts')
  assert.equal((await contacts.get()).size,1)
  assert.deepEqual((await contacts.doc(customerContactId(phone)).get()).data(),{
    datasetId:f.datasetId,phone,name:'Synthetic newer',address:'Synthetic address',
    nameAt:20,nameSaleId:b,addressAt:10,addressSaleId:a
  })
  assert.deepEqual((await shop.collection('sales').doc(a).get()).data(),older)
  assert.deepEqual((await shop.collection('sales').doc(b).get()).data(),newer)
  assert.deepEqual((await shop.collection('sales').doc(c).get()).data(),blank)
  assert.equal((await f.base.collection('publicCommits').get()).size,0)
  assert.equal((await f.base.collection('privateCommits').get()).size,0)
  const noSale=randomUUID()
  await f.base.collection('customerContactRequests').doc(noSale).create({datasetId:f.datasetId,epoch:f.epoch,actorUid:'admin',saleId:noSale,phone,address:''})
  assert.equal((await processCustomerContactRequest(db,f.shopId,f.epoch,noSale)).code,'invalid-sale-evidence')
  const wrongPhone=randomUUID()
  await seed(wrongPhone,'admin',50,'Synthetic wrong','Wrong','+1 415 555 2671')
  assert.equal((await processCustomerContactRequest(db,f.shopId,f.epoch,wrongPhone)).code,'invalid-sale-evidence')
  assert.equal((await contacts.get()).size,1)
})
