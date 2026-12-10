import assert from 'node:assert/strict'
import { test } from 'node:test'
import { db, fixture, until } from './helpers.mjs'
import { processRequest, retryWaiting } from '../src/process-request.mjs'
import { processConsole, retryConsole } from '../src/process-console.mjs'
import { randomUUID } from 'node:crypto'
const head = (f,key) => f.base.collection('publicHeads').doc(key)
async function missingMirrorFixture() {
  const f=await fixture(), original=f.req(), key=original.changes[0].recordKey
  const fields=original.changes[0].fields, stamp={editedAtMillis:original.editedAtMillis,counter:'0',actorId:'admin',operationId:original.operationId}
  const accepted={recordKey:key,fields,stamps:Object.fromEntries(Object.keys(fields).map(k=>[k,stamp])),deleted:false,dependencies:[`categories-${f.categoryId}`],mirror:null}
  await head(f,key).set(accepted)
  const ref=f.base.collection('publicRecords').doc(key)
  // Stage source evidence outside watched collections so delivery order is controlled.
  const evidence=f.base.collection('eventEvidence').doc(key)
  await evidence.set(fields)
  const captured=await evidence.get()
  const before={exists:true,ref,updateTime:captured.updateTime,data:()=>captured.data()}
  const after=await ref.get(), time=new Date(captured.updateTime.toMillis()+1000).toISOString()
  const deletion={id:`delete-${randomUUID()}`,time,params:{shopId:f.shopId,epoch:f.epoch,recordKey:key},data:{before,after}}
  return {...f,original,key,accepted,ref,deletion}
}
test('mirror-null live head waits durably for deletion evidence without inventing time',async()=> {
  const f=await missingMirrorFixture()
  const edit=f.req(f.key,{title:'Offline pending'},{kind:'edit',editedAtMillis:String(BigInt(f.original.editedAtMillis)+1n)})
  // No requests trigger: reconciliation below is explicit and serial.
  const result=await processRequest(db,f.shopId,edit)
  assert.equal(result.status,'waiting-console-deletion')
  assert.equal(result.reconciliationStatus,'awaiting-console-event-evidence')
  await f.base.collection('requests').doc(edit.operationId).set(edit)
  await retryWaiting(db,f.shopId,f.epoch)
  await retryWaiting(db,f.shopId,f.epoch)
  assert.equal((await f.base.collection('results').doc(edit.operationId).get()).data().status,'waiting-console-deletion')
  assert.deepEqual((await head(f,f.key).get()).data(),f.accepted)
  assert.equal((await f.base.collection('publicCommits').get()).size,0)
  assert.equal((await f.ref.get()).exists,false)
  // Original occurrence-time evidence, not reconciliation time, creates the tombstone.
  assert.equal((await processConsole(db,f.deletion,'public')).status,'applied')
  const deletedHead=(await head(f,f.key).get()).data()
  const commitCount=(await f.base.collection('publicCommits').get()).size
  await retryWaiting(db,f.shopId,f.epoch)
  // An ordinary existing-product edit cannot become restoration after its wait ends.
  const rejected=(await f.base.collection('results').doc(edit.operationId).get()).data()
  assert.equal(rejected.status,'rejected')
  assert.equal(rejected.code,'product-deleted')
  assert.deepEqual(await processRequest(db,f.shopId,edit),rejected)
  assert.deepEqual((await head(f,f.key).get()).data(),deletedHead)
  assert.equal((await f.base.collection('publicCommits').get()).size,commitCount)
  const accepted=(await head(f,f.key).get()).data()
  assert.equal(accepted.deleted,true)
  assert.equal(accepted.stamps.$deleted.editedAtMillis,String(Date.parse(f.deletion.time)))
  assert.equal((await f.ref.get()).exists,false)
})
// Post-fix verification: deterministic ordered/reordered source-event delivery.
for(const order of ['ordered','reordered'])test(`mirror-null pending deletion stays absent with ${order} console events`,async()=> {
  const f=await missingMirrorFixture(), {before,after}=f.deletion.data
  const older={id:`create-${randomUUID()}`,time:before.updateTime.toDate().toISOString(),params:f.deletion.params,data:{before:after,after:before}}
  const restore=f.req(f.key,{}, {kind:'restore',editedAtMillis:String(Date.parse(f.deletion.time)-1)})
  const create=f.req(f.key,{title:'Offline recreate'})
  for(const request of [create,restore]) {
    assert.equal((await processRequest(db,f.shopId,request)).status,'waiting-console-deletion')
    assert.equal((await f.ref.get()).exists,false)
  }
  for(const event of order==='ordered'?[older,f.deletion]:[f.deletion,older])await processConsole(db,event,'public')
  for(const request of [create,restore])await processRequest(db,f.shopId,request)
  assert.equal((await head(f,f.key).get()).data().deleted,true)
  assert.equal((await f.ref.get()).exists,false)
  const stamp=(await head(f,f.key).get()).data().stamps.$deleted
  assert.equal(stamp.editedAtMillis,String(Date.parse(f.deletion.time)))
  assert.equal((await processConsole(db,f.deletion,'public')).status,'applied')
  assert.deepEqual((await head(f,f.key).get()).data().stamps.$deleted,stamp)
})
test('console category rename releases the old name through the actual trigger',async()=> {
  const f=await fixture(), key=`categories-${randomUUID()}`, ref=f.base.collection('publicRecords').doc(key)
  await ref.set({name:'Console original'})
  await until(async()=>(await head(f,key).get()).data()?.fields.name==='Console original','category create')
  await ref.update({name:'Console renamed'})
  await until(async()=>(await head(f,key).get()).data()?.fields.name==='Console renamed','category rename')
  assert.equal((await processRequest(db,f.shopId,f.req(`categories-${randomUUID()}`,{name:'CONSOLE ORIGINAL'}))).status,'applied')
  assert.equal((await processRequest(db,f.shopId,f.req(`categories-${randomUUID()}`,{name:'Console renamed'}))).code,'duplicate-normalized-name')
  await ref.update({name:'Straße'})
  await until(async()=>(await head(f,key).get()).data()?.fields.name==='Straße','Unicode category acceptance')
  assert.equal((await processRequest(db,f.shopId,f.req(`categories-${randomUUID()}`,{name:'ＳＴＲＡＳＳＥ'}))).code,'duplicate-normalized-name')
  await ref.update({name:'Bad\u0000name'})
  await until(async()=>(await f.base.collection('consoleErrors').get()).docs.some(s=>s.data().code==='unsupported-category-name'),'invalid control rejection')
  assert.equal((await head(f,key).get()).data().fields.name,'Straße')
  await until(async()=>(await ref.get()).data()?.name==='Straße','safe category repair')
})
test('consoleCrudNeedsNoManualRevisionFields', async () => {
  const f=await fixture(), r=f.req(), key=r.changes[0].recordKey, ref=f.base.collection('publicRecords').doc(key)
  await ref.set({...r.changes[0].fields,title:'Console pads',priceRupees:'25'})
  await until(async ()=>(await head(f,key).get()).data()?.fields.title==='Console pads','console create')
  await ref.update({title:'Changed'})
  await until(async ()=>(await head(f,key).get()).data()?.fields.title==='Changed','console update')
  await ref.delete()
  await until(async ()=>(await head(f,key).get()).data()?.deleted,'console hard delete')
  const old=f.req(key,{title:'Offline old'}, {kind:'edit',editedAtMillis:r.editedAtMillis})
  await processRequest(db,f.shopId,old)
  assert.equal((await head(f,key).get()).data().deleted,true)
})
test('mirrorDoesNotLoopAndCopiedTokenDoesNotHideEdit', async () => {
  const f=await fixture(), r=f.req(), key=r.changes[0].recordKey
  await processRequest(db,f.shopId,r)
  const ref=f.base.collection('publicRecords').doc(key)
  const mirror=(await ref.get()).data()._mirror
  await ref.update({title:'Retained token edit'})
  await until(async ()=>(await head(f,key).get()).data()?.fields.title==='Retained token edit','copied token edit')
  assert.ok(mirror.token)
  // Synchronize against both acceptance and normalization, then ensure no recursive commit.
  await until(async ()=>(await ref.get()).data()?._mirror?.token!==mirror.token,'new mirror')
  const count=(await f.base.collection('publicCommits').get()).size
  await new Promise(resolve=>setTimeout(resolve,1000))
  assert.equal((await f.base.collection('publicCommits').get()).size,count)
  assert.equal(count,2)
})
test('outOfOrderConsoleEventsConverge and conditional mirroring preserves newer raw body', async () => {
  const f=await fixture(), r=f.req(), key=r.changes[0].recordKey
  await processRequest(db,f.shopId,r)
  const ref=f.base.collection('publicRecords').doc(key), before=await ref.get()
  await ref.update({title:'Event first'});const first=await ref.get()
  await ref.update({title:'Event newer'});const newer=await ref.get()
  const event = (id,b,a)=>({id,time:a.updateTime.toDate().toISOString(),params:{shopId:f.shopId,epoch:f.epoch,recordKey:key},data:{before:b,after:a}})
  await processConsole(db,event('newer',first,newer),'public')
  await processConsole(db,event('first',before,first),'public')
  assert.equal((await head(f,key).get()).data().fields.title,'Event newer')
  assert.equal((await ref.get()).data().title,'Event newer')
})
test('backend tombstone mirroring is not restamped as a new console delete',async()=> {
  const f=await fixture(), r=f.req(), key=r.changes[0].recordKey
  await processRequest(db,f.shopId,r)
  const ref=f.base.collection('publicRecords').doc(key), before=await ref.get()
  const deletion=f.req(key,{}, {kind:'delete',editedAtMillis:String(BigInt(r.editedAtMillis)+10n)})
  await processRequest(db,f.shopId,deletion)
  const after=await ref.get()
  const result=await processConsole(db,{id:'backend-delete',time:new Date().toISOString(),params:{shopId:f.shopId,epoch:f.epoch,recordKey:key},data:{before,after}},'public')
  assert.equal(result.status,'mirror')
  assert.equal((await head(f,key).get()).data().stamps.$deleted.operationId,deletion.operationId)
})
test('console reconciliation does not starve a ready request behind fifty missing dependencies',async()=> {
  const f=await fixture(), missing=randomUUID(), batch=db.batch();let last
  for(let i=1;i<=51;i++) {
    const request=f.req(undefined,{categoryAttributes:{categoryId:i===51?f.categoryId:missing,attributes:{}}},{actorUid:'console',operationId:`00000000-0000-0000-0000-${String(i).padStart(12,'0')}`})
    const source={path:`${f.base.path}/publicRecords/${request.changes[0].recordKey}`,updateTime:null,digest:null}
    batch.create(f.base.collection('consoleInbox').doc(request.operationId),{request,source,eventId:`seed-${i}`,status:'waiting-dependency'})
    last=request
  }
  await batch.commit();await retryConsole(db,f.shopId,f.epoch)
  assert.equal((await f.base.collection('results').doc(last.operationId).get()).data()?.status,'applied')
})
test('immutable financial injection creates admin-visible safe error', async () => {
  const f=await fixture(), r=f.req(), key=r.changes[0].recordKey
  await processRequest(db,f.shopId,r)
  await f.base.collection('publicRecords').doc(key).update({onHand:'999'})
  await until(async ()=>(await f.base.collection('consoleErrors').get()).size>0,'console rejection')
  assert.deepEqual((await head(f,key).get()).data().fields,r.changes[0].fields)
  await until(async ()=>!Object.hasOwn((await f.base.collection('publicRecords').doc(key).get()).data(),'onHand'),'projection repair')
})
