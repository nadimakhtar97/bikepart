import assert from 'node:assert/strict'
import {test} from 'node:test'
import {randomUUID as id} from 'node:crypto'
import {fixture,until,db,catalogTestTransaction,isPrimaryCatalogFixture} from './helpers.mjs'
async function submit(f,r,status='applied') {
 if(isPrimaryCatalogFixture(r)){const result=await catalogTestTransaction(db,f.shopId,r);assert.equal(result.status,status);return result}
 await f.base.collection('requests').doc(r.operationId).create(r)
 return until(async()=>{const value=(await f.base.collection('results').doc(r.operationId).get()).data();return value?.status===status?value:false},`${status}: ${r.operationId}`)
}
const head=async(f,key)=>(await f.base.collection('publicHeads').doc(key).get()).data()

test('real triggers wake lookup dependencies before trusted primary catalog composition retries',async()=>{
 const f=await fixture(),m=id(),a=id(),l=id()
 const r=f.req(undefined,{fitments:[a],locations:[l]})
 await submit(f,r,'waiting-dependency')
 const model=f.req(`models-${a}`,{makeId:m,name:'CB',retired:false})
 await submit(f,model,'waiting-dependency')
 assert.equal(await head(f,`models-${a}`),undefined)
 assert.equal(await head(f,r.changes[0].recordKey),undefined)
 await submit(f,f.req(`locations-${l}`,{name:'Shelf',retired:false}))
 await submit(f,f.req(`makes-${m}`,{name:'Honda',retired:false}))
 await until(async()=>(await f.base.collection('results').doc(model.operationId).get()).data()?.status==='applied','model wakeup')
 assert.equal((await catalogTestTransaction(db,f.shopId,r)).status,'applied')
 const accepted=await head(f,r.changes[0].recordKey)
 assert.deepEqual(accepted.fields.fitments,[a]);assert.deepEqual(accepted.fields.locations,[l])
 assert.equal((await f.base.parent.parent.collection('stockBalances').get()).size,0)
})

test('console lookup rename and hard deletion preserve dependent heads and retained product sets',async()=>{
 const f=await fixture(),m=id(),a=id(),l=id()
 for(const [key,fields] of [[`makes-${m}`,{name:'Honda',retired:false}],[`models-${a}`,{makeId:m,name:'CB',retired:false}],[`locations-${l}`,{name:'Shelf',retired:false}]])await submit(f,f.req(key,fields))
 const r=f.req(undefined,{fitments:[a],locations:[l]});await submit(f,r)
 const product=r.changes[0].recordKey
 const record=f.base.collection('publicRecords').doc(`models-${a}`)
 await record.update({name:'CB renamed'})
 await until(async()=>(await head(f,`models-${a}`))?.fields.name==='CB renamed','console model rename')
 for(const key of [`makes-${m}`,`models-${a}`,`locations-${l}`]) {
  await f.base.collection('publicRecords').doc(key).delete()
  await until(async()=>(await head(f,key))?.deleted,'console lookup tombstone')
  assert.equal((await head(f,key)).fields.retired,true)
 }
 const edit=f.req(product,{title:'Retained history'},{kind:'edit',editedAtMillis:String(Date.now())})
 await submit(f,edit)
 assert.deepEqual((await head(f,product)).fields.fitments,[a])
 assert.deepEqual((await head(f,product)).fields.locations,[l])
 const fresh=f.req(undefined,{fitments:[a],locations:[l]},{editedAtMillis:String(Date.now())})
 await submit(f,fresh,'rejected')
 assert.equal(await head(f,fresh.changes[0].recordKey),undefined)
})

test('console complete sets clear independently and an old offline set cannot resurrect removed members',async()=>{
 const f=await fixture(),m=id(),a=id(),l=id()
 for(const [key,fields] of [[`makes-${m}`,{name:'Honda',retired:false}],[`models-${a}`,{makeId:m,name:'CB',retired:false}],[`locations-${l}`,{name:'Shelf',retired:false}]])await submit(f,f.req(key,fields))
 const r=f.req(undefined,{fitments:[a],locations:[l]});await submit(f,r)
 const key=r.changes[0].recordKey
 const stale=f.req(key,{fitments:[a]},{kind:'edit',editedAtMillis:r.editedAtMillis})
 await f.base.collection('publicRecords').doc(key).update({fitments:[]})
 await until(async()=>{const h=await head(f,key);return h?.fields.fitments.length===0},'console fitment clear')
 await submit(f,stale,'superseded')
 const h=await head(f,key)
 assert.deepEqual(h.fields.fitments,[]);assert.deepEqual(h.fields.locations,[l])
 assert.equal(h.stamps.locations.operationId,r.operationId)
})
