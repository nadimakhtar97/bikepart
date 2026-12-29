import assert from 'node:assert/strict'
import { test } from 'node:test'
import { randomUUID } from 'node:crypto'
import { db, fixture, project, until, catalogTestTransaction } from '../../functions/test/helpers.mjs'
import { liveAliasId } from '../../functions/src/validate.mjs'
import { processConsole } from '../../functions/src/process-console.mjs'
const host=process.env.FIRESTORE_EMULATOR_HOST, auth=process.env.FIREBASE_AUTH_EMULATOR_HOST
const base=`http://${host}/v1/projects/${project}/databases/(default)/documents`
const users=new Map()
async function user(label) {
  if(users.has(label))return users.get(label)
  const response=await fetch(`http://${auth}/identitytoolkit.googleapis.com/v1/accounts:signUp?key=synthetic-key`,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({email:`${label}-${randomUUID()}@example.test`,password:'synthetic-only-password',returnSecureToken:true})})
  assert.equal(response.status,200)
  const data=await response.json();users.set(label,data);return data
}
function value(v) {
  if(v instanceof Date)return {timestampValue:v.toISOString()}
  if(v===null)return {nullValue:null}
  if(typeof v==='boolean')return {booleanValue:v}
  if(typeof v==='number')return {integerValue:String(v)}
  if(typeof v==='string')return {stringValue:v}
  if(Array.isArray(v))return {arrayValue:{values:v.map(value)}}
  return {mapValue:{fields:fields(v)}}
}
const fields=data=>Object.fromEntries(Object.entries(data).map(([k,v])=>[k,value(v)]))
async function http(token,path,data,expected) {
  const response=await fetch(`${base}/${path}`,{method:data===undefined?'GET':'PATCH',headers:{Authorization:`Bearer ${token}`,'Content-Type':'application/json'},body:data===undefined?undefined:JSON.stringify({fields:fields(data)})})
  const body=await response.text();assert.equal(response.status,expected,body);return JSON.parse(body)
}
test('editor can submit lookup and existing product metadata graph without granting stock writes',async()=>{
 const f=await fixture(),{localId:uid,idToken}=await user('lookup-editor'),m=randomUUID(),a=randomUUID(),l=randomUUID()
 await f.base.parent.parent.collection('members').doc(uid).set({active:true,role:'staff',permissions:['editProducts']})
 const seed=f.req();assert.equal((await catalogTestTransaction(db,f.shopId,seed)).status,'applied')
 const key=seed.changes[0].recordKey,r=f.req(key,{fitments:[a],locations:[l]},{kind:'edit',actorUid:uid,editedAtMillis:String(Date.now())})
 for(const [recordKey,data] of [[`makes-${m}`,{name:'Honda',retired:false}],[`models-${a}`,{makeId:m,name:'CB',retired:false}],[`locations-${l}`,{name:'Shelf A',retired:false}]])r.changes.push({audience:'public',recordKey,fields:data,dependencies:[]})
 await http(idToken,`${f.base.path}/requests/${r.operationId}`,r,200)
 const result=await until(async()=>(await f.base.collection('results').doc(r.operationId).get()).data(),'lookup graph through actual request trigger')
 assert.equal(result.status,'applied')
 const accepted=(await f.base.collection('publicHeads').doc(key).get()).data()
 assert.deepEqual(accepted.fields.fitments,[a]);assert.deepEqual(accepted.fields.locations,[l])
 for(const audience of ['private','public']){
   const bad={...r,operationId:randomUUID(),changes:[...r.changes,{audience,recordKey:`locations-${randomUUID()}`,fields:{buyingPrice:'1'},dependencies:[]}]}
   await http(idToken,`${f.base.path}/requests/${bad.operationId}`,bad,403)
 }
 await f.base.parent.parent.collection('members').doc(uid).update({permissions:[]})
 const revoked={...r,operationId:randomUUID()};await http(idToken,`${f.base.path}/requests/${revoked.operationId}`,revoked,403)
})
test('editor can atomically submit public schema graphs but never financial fields or private changes',async()=>{
 const f=await fixture(),{localId:uid,idToken}=await user('schema-editor'),a=randomUUID(),o=randomUUID()
 await f.base.parent.parent.collection('members').doc(uid).set({active:true,role:'staff',permissions:['editProducts']})
 const r=f.req(`attributes-${a}`,{owner:{categoryId:f.categoryId,productId:null},name:'Size',type:'SingleChoice',required:false,unit:'',retired:false},{actorUid:uid})
 r.changes.push({audience:'public',recordKey:`options-${o}`,fields:{definitionId:a,name:'Small',retired:false},dependencies:[]})
 await http(idToken,`${f.base.path}/requests/${r.operationId}`,r,200)
 assert.equal((await until(async()=>(await f.base.collection('results').doc(r.operationId).get()).data(),'public schema graph')).status,'applied')
 for(const change of [{audience:'private',recordKey:`productCosts-${randomUUID()}`,fields:{buyingPrice:'9'},dependencies:[]},{audience:'public',recordKey:`products-${randomUUID()}`,fields:{onHand:'9'},dependencies:[]},{audience:'public',recordKey:`products-${randomUUID()}`,fields:{buyingPrice:'9'},dependencies:[]}]) {
   const bad={...r,operationId:randomUUID(),changes:[r.changes[0],change]}
   await http(idToken,`${f.base.path}/requests/${bad.operationId}`,bad,403)
 }
})
test('nonAdminCanSubmitTemplateCatalogButNotPhotoOrPrivateFields',async()=>{
 const f=await fixture(), owner=await user('template-owner'), staff=await user('template-staff')
 const members=f.base.parent.parent.collection('members')
 await members.doc(owner.localId).set({active:true,role:'owner',permissions:['editProducts']})
 await members.doc(staff.localId).set({active:true,role:'staff',permissions:['editProducts']})
 const catalog={version:1,title:'Synthetic template',category:f.categoryId,description:'',models:[],history:[],fields:[],values:{}}
 for (const [actor, account] of [['owner',owner],['staff',staff]]) {
  const templateId=randomUUID()
  const r=f.req(`templates-${templateId}`,{catalog,retired:false},{kind:'edit',actorUid:account.localId})
  await http(account.idToken,`${f.base.path}/requests/${r.operationId}`,r,200)
  assert.equal((await until(async()=>(await f.base.collection('results').doc(r.operationId).get()).data(),`${actor} template catalog`)).status,'applied')
  for (const field of ['photos','privatePhoto','buyingPrice']) {
   const bad={...r,operationId:randomUUID(),changes:[{...r.changes[0],fields:{[field]:field==='photos'?[]:'synthetic-private'}}]}
   await http(account.idToken,`${f.base.path}/requests/${bad.operationId}`,bad,403)
  }
 }
})
test('adminBuyingCostRequestPublishesOnlyThePrivateAudience',async()=>{
 const f=await fixture(),{localId:uid,idToken}=await user('private-cost-admin')
 await f.base.parent.parent.collection('members').doc(uid).set({active:true,role:'admin',permissions:[]})
 const product=f.req(undefined,{}, {actorUid:uid})
 assert.equal((await catalogTestTransaction(db,f.shopId,product)).status,'applied')
 const productId=product.changes[0].recordKey.slice('products-'.length)
 const publicCountBefore=(await f.base.collection('publicCommits').get()).size
 const cost=f.req(`productCosts-${productId}`,{buyingPrice:'9007199254740993'},{kind:'edit',actorUid:uid})
 cost.changes[0].dependencies=[`products-${productId}`]
 await f.base.collection('requests').doc(cost.operationId).create(cost)
 const result=await until(async()=>(await f.base.collection('results').doc(cost.operationId).get()).data(),'admin private cost')
 assert.equal(result.status,'applied')
 assert.deepEqual(result.revisions,{private:1})
 assert.equal((await f.base.collection('privateHeads').doc(`productCosts-${productId}`).get()).data().fields.buyingPrice,'9007199254740993')
 assert.equal((await f.base.collection('privateCommits').get()).size,1)
 assert.equal((await f.base.collection('publicCommits').get()).size,publicCountBefore)
 await http(idToken,`${f.base.path}/privateHeads/productCosts-${productId}`,undefined,200)
})
test('opening cost request and history cannot be read by a demoted Admin or Staff',async()=>{
 const f=await fixture(),creator=await user('opening-cost-admin'),staff=await user('opening-cost-staff')
 const members=f.base.parent.parent.collection('members')
 await members.doc(creator.localId).set({active:true,role:'admin',permissions:[]})
 await members.doc(staff.localId).set({active:true,role:'staff',permissions:['editProducts']})
 const product=f.req(undefined,{}, {actorUid:creator.localId})
 product.kind='create-product';product.changes[0].fields.openingStock={quantity:'3',recordedAtMillis:'0'}
 assert.equal((await catalogTestTransaction(db,f.shopId,product,'100')).status,'applied')
 const key=product.changes[0].recordKey,id=key.slice(9)
 const cost=f.req(`productCosts-${id}`,{buyingPrice:'100'},{kind:'edit',actorUid:creator.localId})
 cost.changes[0].dependencies=[key]
 cost.changes.push({audience:'private',recordKey:`openingCosts-${id}`,fields:{openingOperationId:product.operationId,buyingPrice:'100'},dependencies:[key]})
 const path=`${f.base.path}/requests/${cost.operationId}`
 await http(creator.idToken,path,cost,200)
 assert.ok(['applied','superseded'].includes((await until(async()=>(await f.base.collection('results').doc(cost.operationId).get()).data(),'private opening cost')).status))
 const head=`${f.base.path}/privateHeads/openingCosts-${id}`
 await http(creator.idToken,head,undefined,200)
 await http(staff.idToken,head,undefined,403)
 await http(staff.idToken,path,undefined,403)
 const bad={...cost,operationId:randomUUID(),actorUid:staff.localId}
 await http(staff.idToken,`${f.base.path}/requests/${bad.operationId}`,bad,403)
 await members.doc(creator.localId).update({role:'staff',permissions:['editProducts']})
 await http(creator.idToken,head,undefined,403)
 await http(creator.idToken,path,undefined,403)
 await http(creator.idToken,`${f.base.path}/publicHeads/${key}`,undefined,200)
})
test('alias create reassignment and stale request converge through the real request trigger',async()=>{
 const f=await fixture(),{localId:uid,idToken}=await user('alias-editor')
 await f.base.parent.parent.collection('members').doc(uid).set({active:true,role:'staff',permissions:['editProducts']})
 const createProduct=async title=>{
  const request=f.req(undefined,{title},{actorUid:uid})
  const result=await catalogTestTransaction(db,f.shopId,request)
  assert.equal(result.status,'applied')
  return request.changes[0].recordKey.slice('products-'.length)
 }
 const first=await createProduct('Alias target A'),second=await createProduct('Alias target B')
 const namespace='supplier',code='ALIAS-001',key=`aliases-${liveAliasId(namespace,code)}`
 const now=Date.now()
 const aliasRequest=(targetId,kind,editedAtMillis)=>{
  const request=f.req(key,{namespace,code,targetKind:'Product',targetId},{actorUid:uid,kind})
  request.changes[0].dependencies=[`products-${targetId}`]
  request.editedAtMillis=String(editedAtMillis);request.counter='0'
  return request
 }
 const submit=async request=>{
  await http(idToken,`${f.base.path}/requests/${request.operationId}`,request,200)
  return until(async()=>(await f.base.collection('results').doc(request.operationId).get()).data(),`alias result ${request.operationId}`)
 }
 const createRequest=aliasRequest(first,'create',now-8000)
 const created=await submit(createRequest)
 assert.equal(created.status,'applied')
 assert.equal(created.operationId,createRequest.operationId)
 assert.equal((await f.base.collection('results').get()).size,3)
 const head=()=>f.base.collection('publicHeads').doc(key).get().then(s=>s.data())
 assert.equal((await head()).fields.targetId,first)
 assert.deepEqual((await head()).dependencies,[`products-${first}`])
 const aliasHead=(await f.base.collection('publicHeads').get()).docs.find(document => {
  const aliasFields=document.data().fields
  return aliasFields?.namespace===namespace && aliasFields?.code===code
 })
 assert.equal(aliasHead?.id,key)
 assert.deepEqual(aliasHead?.data().dependencies,[`products-${first}`])

 const reassigned=await submit(aliasRequest(second,'edit',now-7000))
 assert.equal(reassigned.status,'applied')
 assert.equal((await f.base.collection('results').get()).size,4)
 assert.equal((await head()).fields.targetId,second)
 assert.deepEqual((await head()).dependencies,[`products-${second}`])
 const older=await submit(aliasRequest(first,'edit',now-7500))
 assert.equal(older.status,'superseded')
 assert.equal((await f.base.collection('results').get()).size,5)
 assert.equal((await head()).fields.targetId,second)
 assert.deepEqual((await head()).dependencies,[`products-${second}`])
})
test('alias console edit mirrors through the real trigger and an older console event cannot roll it back',async()=>{
 const f=await fixture(),{localId:uid,idToken}=await user('alias-console')
 await f.base.parent.parent.collection('members').doc(uid).set({active:true,role:'staff',permissions:['editProducts']})
 const createProduct=async title=>{
  const request=f.req(undefined,{title},{actorUid:uid})
  assert.equal((await catalogTestTransaction(db,f.shopId,request)).status,'applied')
  return request.changes[0].recordKey.slice('products-'.length)
 }
 const first=await createProduct('Console target A'),second=await createProduct('Console target B')
 const namespace='supplier',code='CONSOLE-001',key=`aliases-${liveAliasId(namespace,code)}`
 const alias=f.req(key,{namespace,code,targetKind:'Product',targetId:second},{actorUid:uid})
 alias.changes[0].dependencies=[`products-${second}`]
 await http(idToken,`${f.base.path}/requests/${alias.operationId}`,alias,200)
 await until(async()=>(await f.base.collection('results').doc(alias.operationId).get()).data()?.status==='applied','console alias seed')
 const ref=f.base.collection('publicRecords').doc(key),head=()=>f.base.collection('publicHeads').doc(key).get().then(s=>s.data())
 await ref.update({targetKind:'Product',targetId:first})
 await until(async()=>(await head()).fields.targetId===first,'first console alias edit')
 const firstUpdateTime=(await ref.get()).updateTime
 assert.deepEqual((await head()).fields,{namespace,code,targetKind:'Product',targetId:first})
 await ref.update({targetKind:'Product',targetId:second})
 await until(async()=>(await head()).fields.targetId===second,'second console alias edit')
 assert.deepEqual((await head()).fields,{namespace,code,targetKind:'Product',targetId:second})

 const staleMillis=firstUpdateTime.toMillis()-1000
 const snapshot=data=>({ref,exists:true,data:()=>data,updateTime:{seconds:Math.floor(staleMillis/1000),nanoseconds:staleMillis%1000*1000000,toMillis:()=>staleMillis}})
 const stale=await processConsole(db,{id:`stale-${randomUUID()}`,time:new Date(staleMillis).toISOString(),
  params:{shopId:f.shopId,epoch:f.epoch,recordKey:key},
  data:{before:snapshot({namespace,code,targetKind:'Product',targetId:second}),after:snapshot({namespace,code,targetKind:'Product',targetId:first})}},'public')
 assert.equal(stale.status,'superseded')
 assert.equal((await head()).fields.targetId,second)
})
test('editor schema graph admission covers all sixteen changes without bypassing the last audience',async()=>{
 const f=await fixture(),{localId:uid,idToken}=await user('schema-budget')
 await f.base.parent.parent.collection('members').doc(uid).set({active:true,role:'staff',permissions:['editProducts']})
 const r=f.req(undefined,{}, {actorUid:uid})
 r.changes=Array.from({length:16},(_,i)=>({audience:'public',recordKey:`categories-${randomUUID()}`,fields:{name:`Budget ${i}`},dependencies:[]}))
 await http(idToken,`${f.base.path}/requests/${r.operationId}`,r,200)
 assert.equal((await until(async()=>(await f.base.collection('results').doc(r.operationId).get()).data(),'sixteen public changes')).status,'applied')
 const bad={...r,operationId:randomUUID(),changes:r.changes.map((c,i)=>i===15?{...c,audience:'private'}:c)}
 await http(idToken,`${f.base.path}/requests/${bad.operationId}`,bad,403)
})
test('ordinary editor opening command cannot write stock through real trigger',async()=> {
  const f=await fixture(),{localId:uid,idToken}=await user('opening-editor'),categoryId=randomUUID()
  await f.base.parent.parent.collection('members').doc(uid).set({active:true,role:'staff',permissions:['editProducts']})
  const r=f.req(undefined,{categoryAttributes:{categoryId,attributes:{}}},{actorUid:uid})
  r.kind='create-product';r.changes[0].fields.openingStock={quantity:'7',recordedAtMillis:'0'}
  r.changes.push({audience:'public',recordKey:`categories-${categoryId}`,fields:{name:'Atomic category',position:'0'},dependencies:[]})
  await http(idToken,`${f.base.path}/requests/${r.operationId}`,r,200)
  const result=await until(async()=>(await f.base.collection('results').doc(r.operationId).get()).data(),'unsigned opening request')
  assert.equal(result.code,'primary-authority-required')
  assert.equal((await f.base.collection('publicHeads').doc(r.changes[0].recordKey).get()).exists,false)
  assert.equal((await f.base.collection('publicHeads').doc(`categories-${categoryId}`).get()).exists,false)
  await http(idToken,`${f.base.path}/requests/${r.operationId}`,r,403)
  await f.base.parent.parent.collection('members').doc(uid).update({permissions:[]})
  const revoked={...r,operationId:randomUUID()}
  await http(idToken,`${f.base.path}/requests/${revoked.operationId}`,revoked,403)
})
test('liveRequestsRejectActorDatasetAndAudienceSpoofing',async()=> {
  const f=await fixture(), {localId:uid,idToken}=await user('editor')
  await f.base.parent.parent.collection('members').doc(uid).set({active:true,role:'staff',permissions:['editProducts']})
  const r=f.req(undefined,{title:'Rule accepted'},{actorUid:uid})
  const path=op=>`${f.base.path}/requests/${op}`
  for(const patch of [{actorUid:'admin'},{datasetId:randomUUID()},{epoch:randomUUID()},{changes:[{...r.changes[0],audience:'private'}]}]) {
    const attempt={...r,...patch,operationId:randomUUID()}
    await http(idToken,path(attempt.operationId),attempt,403)
  }
  await http(idToken,path(r.operationId),r,200)
  await http(idToken,path(r.operationId),r,403)
  await http(idToken,`${f.base.path}/publicHeads/${r.changes[0].recordKey}`,{fields:{title:'bypass'}},403)
})
test('missingLiveRequestGetRequiresActiveEditorAndValidUuidWithoutExposingForeignPayloads',async()=> {
  const f=await fixture(), editor=await user('missing-editor'), other=await user('missing-other'), administrator=await user('missing-admin')
  const members=f.base.parent.parent.collection('members')
  await members.doc(editor.localId).set({active:true,role:'staff',permissions:['editProducts']})
  await members.doc(administrator.localId).set({active:true,role:'admin',permissions:[]})
  const path=`${f.base.path}/requests/${randomUUID()}`
  await http(other.idToken,path,undefined,403)
  await http(editor.idToken,`${f.base.path}/requests/not-a-uuid`,undefined,403)
  const foreign=f.req(undefined,{title:'Foreign payload'},{actorUid:other.localId})
  await f.base.collection('requests').doc(foreign.operationId).set(foreign)
  await http(editor.idToken,`${f.base.path}/requests/${foreign.operationId}`,undefined,403)
  await http(other.idToken,`${f.base.path}/requests/${foreign.operationId}`,undefined,403)
  await http(administrator.idToken,`${f.base.path}/requests/${foreign.operationId}`,undefined,200)
  await http(editor.idToken,path,undefined,404)
  await http(administrator.idToken,path,undefined,404)
  await members.doc(editor.localId).update({permissions:[]})
  await http(editor.idToken,path,undefined,403)
  await members.doc(editor.localId).update({permissions:['editProducts'],active:false})
  await http(editor.idToken,path,undefined,403)
  await members.doc(editor.localId).update({active:true})
  await f.base.parent.parent.collection('sync').doc('live').update({state:'paused'})
  await http(editor.idToken,path,undefined,403)
  await http(administrator.idToken,path,undefined,403)
})
test('missingLiveResultGetRequiresOwnedImmutableRequestOrAdminAndActiveMembership',async()=> {
  const f=await fixture(), editor=await user('result-editor'), other=await user('result-other'), administrator=await user('result-admin')
  const members=f.base.parent.parent.collection('members')
  await members.doc(editor.localId).set({active:true,role:'staff',permissions:['editProducts']})
  await members.doc(other.localId).set({active:true,role:'staff',permissions:['editProducts']})
  await members.doc(administrator.localId).set({active:true,role:'admin',permissions:[]})
  // Rules-only absent-result fixture: the Admin-seeded body has a deliberately
  // different epoch, so admit() records a path error but cannot create a result.
  // A valid request races the real trigger and may legitimately return 200 here.
  // Client envelope/path validation is exercised separately above.
  const own=f.req(undefined,{title:'Pending result'},{actorUid:editor.localId,epoch:randomUUID()})
  await f.base.collection('requests').doc(own.operationId).set(own)
  const path=`${f.base.path}/results/${own.operationId}`
  await http(other.idToken,path,undefined,403)
  await http(editor.idToken,`${f.base.path}/results/${randomUUID()}`,undefined,403)
  await http(editor.idToken,path,undefined,404)
  await http(administrator.idToken,`${f.base.path}/results/${randomUUID()}`,undefined,403)
  await http(administrator.idToken,path,undefined,404)
  await http(editor.idToken,`${f.base.path}/requests/${own.operationId}`,{...own,actorUid:other.localId},403)
  await http(editor.idToken,path,{actorUid:editor.localId,status:'applied'},403)
  await http(editor.idToken,`${f.base.path}/requests`,undefined,403)
  await http(editor.idToken,`${f.base.path}/results`,undefined,403)
  await members.doc(editor.localId).update({permissions:[]})
  await http(editor.idToken,path,undefined,404)
  await members.doc(editor.localId).update({active:false})
  await http(editor.idToken,path,undefined,403)
  await members.doc(editor.localId).delete()
  await http(editor.idToken,path,undefined,403)
  await f.base.collection('results').doc(own.operationId).set({actorUid:editor.localId,status:'applied'})
  await http(other.idToken,path,undefined,403)
  await http(administrator.idToken,path,undefined,200)
})
test('publicLiveQueriesNeverExposePrivateFields',async()=> {
  const f=await fixture(), {localId:uid,idToken}=await user('reader')
  await f.base.parent.parent.collection('members').doc(uid).set({active:true,role:'staff',permissions:[]})
  for(const collection of ['publicHeads','publicCommits']) {
    await f.base.collection(collection).doc('fixture').set({title:'Public'})
    await http(idToken,`${f.base.path}/${collection}`,undefined,200)
  }
  for(const collection of ['publicRecords','privateRecords','privateHeads','privateCommits','cartRecords','cartHeads','cartCommits','consoleErrors','consoleInbox','mirrorTokens']) {
    await f.base.collection(collection).doc('fixture').set({sensitive:'synthetic-private'})
    await http(idToken,`${f.base.path}/${collection}`,undefined,403)
  }
  await http(idToken,`${f.base.path}/results/other`,undefined,403)
})
test('privateCostStreamsAreReadableOnlyByAdmins',async()=> {
  const f=await fixture(), staff=await user('private-staff'), owner=await user('private-owner'), administrator=await user('private-admin')
  const members=f.base.parent.parent.collection('members')
  await members.doc(staff.localId).set({active:true,role:'staff',permissions:['editProducts']})
  await members.doc(owner.localId).set({active:true,role:'owner',permissions:['editProducts']})
  await members.doc(administrator.localId).set({active:true,role:'admin',permissions:[]})
  for(const collection of ['privateRecords','privateHeads','privateCommits']) {
    const ref=f.base.collection(collection).doc('productCosts-fixture')
    await ref.set({recordKey:'productCosts-fixture',fields:{buyingPrice:'73'}})
    for(const reader of [staff,owner]) await http(reader.idToken,`${f.base.path}/${collection}/productCosts-fixture`,undefined,403)
    await http(administrator.idToken,`${f.base.path}/${collection}/productCosts-fixture`,undefined,200)
  }
})

async function commit(token, shopPath, mutations, expected=200) {
  const writes=mutations.map(([path,data,start=false])=>({
    update:{name:`projects/${project}/databases/(default)/documents/${shopPath}/${path}`,fields:fields(data)},
    ...(start?{updateTransforms:[{fieldPath:'startedAt',setToServerValue:'REQUEST_TIME'}]}:{})
  }))
  const response=await fetch(`${base}:commit`,{method:'POST',headers:{Authorization:`Bearer ${token}`,'Content-Type':'application/json'},body:JSON.stringify({writes})})
  const body=await response.text();assert.equal(response.status,expected,body)
}
// The retired hold/allocation/review protocol is never admitted. Signed
// primary integration tests retain the real checkout/lifecycle/recovery cases.
test('retired financial paths remain closed before or after primary selection',async()=>{
 const f=await fixture(),admin=await user('financial-admin'),shop=f.base.parent.parent
 await shop.collection('members').doc(admin.localId).set({active:true,role:'admin',permissions:[]})
 const create=f.req(),key=create.changes[0].recordKey,productId=key.slice(9)
 assert.equal((await catalogTestTransaction(db,f.shopId,create)).status,'applied')
 const head={datasetId:f.datasetId,onHand:4,revision:0,operationId:'',allocationDesignationId:'',allocatedQuantity:0}
 await shop.collection('stockBalances').doc(productId).set(head)
 const saleId=randomUUID(),attemptId=randomUUID()
 for(const state of [null,'preparing','active','recovery-required']){
   if(state)await shop.collection('checkoutAuthority').doc('current').set({state})
   await http(admin.idToken,`${shop.path}/stockBalances/${productId}`,undefined,403)
   await commit(admin.idToken,shop.path,[[`stockBalances/${productId}`,{...head,onHand:3}]],403)
   await commit(admin.idToken,shop.path,[['offlineCheckout/current',{datasetId:f.datasetId,designationId:'a'.repeat(64)}]],403)
   for(const path of ['stockCheckoutAttempts','stockCheckoutProofs','offlineSaleReviews','sales','stockOperations'])
     await commit(admin.idToken,shop.path,[[`${path}/${saleId}`,{datasetId:f.datasetId,actorUid:admin.localId,saleId,attemptId}]],403)
 }
 assert.deepEqual((await shop.collection('stockBalances').doc(productId).get()).data(),head)
 assert.equal((await shop.collection('sales').get()).size,0)
})
test('customer contact requests and projection stay in the current checkout audience',async()=>{
  const {customerContactId}=await import('../../functions/src/customer-contacts.mjs')
  const f=await fixture(), admin=await user('contacts-admin'), cashier=await user('contacts-checkout'), reader=await user('contacts-reader'), other=await user('contacts-other-checkout')
  const shop=f.base.parent.parent
  for(const [account,role,permissions] of [[admin,'admin',[]],[cashier,'staff',['checkout']],[reader,'staff',['readSales','editProducts']],[other,'staff',['checkout']]])
    await shop.collection('members').doc(account.localId).set({active:true,role,permissions})
  const saleId=randomUUID(), phone='919876543210', body={datasetId:f.datasetId,epoch:f.epoch,actorUid:cashier.localId,saleId,phone,address:'Synthetic address'}
  const path=f.base.path+'/customerContactRequests/'+saleId
  await http(cashier.idToken,path,undefined,404)
  await http(cashier.idToken,path,body,403) // no committed sale
  await shop.collection('sales').doc(saleId).set({datasetId:f.datasetId,actorUid:cashier.localId,outcome:'confirmed',receipt:{customer:'Synthetic customer',customerPhone:'9876543210',recordedAt:42}})
  await http(reader.idToken,path,body,403)
  await http(other.idToken,path,body,403)
  await http(cashier.idToken,path,{...body,name:'Spoofed name'},403)
  await http(cashier.idToken,path,{...body,address:'Line one\nLine two'},403)
  await http(cashier.idToken,path,{...body,address:'x'.repeat(161)},403)
  await http(cashier.idToken,path,{...body,phone:'bad'},403)
  await http(cashier.idToken,path,body,200)
  await http(cashier.idToken,path,{...body,address:'Changed'},403)
  const result=f.base.path+'/customerContactResults/'+saleId, projection=f.base.path+'/customerContacts/'+customerContactId(phone)
  const settled=await until(async()=>(await f.base.collection('customerContactResults').doc(saleId).get()).data(),'customer-contact trigger')
  assert.equal(settled.status,'applied')
  for(const account of [cashier,admin]) {
    await http(account.idToken,path,undefined,200)
    await http(account.idToken,result,undefined,200)
    await http(account.idToken,projection,undefined,200)
  }
  await http(other.idToken,path,undefined,403)
  await http(other.idToken,result,undefined,403)
  await http(other.idToken,projection,undefined,200)
  const contactList=f.base.path+'/customerContacts', rawList=f.base.path+'/customerContactRequests', resultList=f.base.path+'/customerContactResults'
  for(const account of [admin,cashier,other])await http(account.idToken,contactList,undefined,200)
  for(const privateList of [rawList,resultList]){
    await http(admin.idToken,privateList,undefined,200)
    for(const account of [cashier,other,reader])await http(account.idToken,privateList,undefined,403)
  }
  await http(reader.idToken,contactList,undefined,403)
  for(const account of [reader]) {
    await http(account.idToken,path,undefined,403)
    await http(account.idToken,result,undefined,403)
    await http(account.idToken,projection,undefined,403)
  }
  await http(admin.idToken,projection,{name:'Forged'},403)
  await http(cashier.idToken,result,{status:'applied'},403)
  await shop.collection('members').doc(cashier.localId).update({permissions:[]})
  for(const privatePath of [projection,path,result,contactList])await http(cashier.idToken,privatePath,undefined,403)
  await shop.collection('sync').doc('live').update({epoch:randomUUID()})
  await http(admin.idToken,projection,undefined,403)
})
