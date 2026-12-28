import assert from 'node:assert/strict'
import { test } from 'node:test'
import { randomUUID } from 'node:crypto'
import { db, fixture, project, until } from '../../functions/test/helpers.mjs'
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
test('editor can submit lookup and complete set graph through real trigger without granting private or stock writes',async()=>{
 const f=await fixture(),{localId:uid,idToken}=await user('lookup-editor'),m=randomUUID(),a=randomUUID(),l=randomUUID()
 await f.base.parent.parent.collection('members').doc(uid).set({active:true,role:'staff',permissions:['editProducts']})
 const r=f.req(undefined,{fitments:[a],locations:[l]},{actorUid:uid})
 r.kind='create-product';r.changes[0].fields.openingStock={quantity:'2',recordedAtMillis:'0'}
 for(const [recordKey,data] of [[`makes-${m}`,{name:'Honda',retired:false}],[`models-${a}`,{makeId:m,name:'CB',retired:false}],[`locations-${l}`,{name:'Shelf A',retired:false}]])r.changes.push({audience:'public',recordKey,fields:data,dependencies:[]})
 await http(idToken,`${f.base.path}/requests/${r.operationId}`,r,200)
 const result=await until(async()=>(await f.base.collection('results').doc(r.operationId).get()).data(),'lookup graph through actual request trigger')
 assert.equal(result.status,'applied')
 const accepted=(await f.base.collection('publicHeads').doc(r.changes[0].recordKey).get()).data()
 assert.deepEqual(accepted.fields.fitments,[a]);assert.deepEqual(accepted.fields.locations,[l])
 for(const audience of ['private','public']) {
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
 await f.base.collection('requests').doc(product.operationId).create(product)
 assert.equal((await until(async()=>(await f.base.collection('results').doc(product.operationId).get()).data(),'private fixture product')).status,'applied')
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
 await http(creator.idToken,`${f.base.path}/requests/${product.operationId}`,product,200)
 assert.equal((await until(async()=>(await f.base.collection('results').doc(product.operationId).get()).data(),'private opening product')).status,'applied')
 const key=product.changes[0].recordKey,id=key.slice(9)
 const cost=f.req(`productCosts-${id}`,{buyingPrice:'100'},{kind:'edit',actorUid:creator.localId})
 cost.changes[0].dependencies=[key]
 cost.changes.push({audience:'private',recordKey:`openingCosts-${id}`,fields:{openingOperationId:product.operationId,buyingPrice:'100'},dependencies:[key]})
 const path=`${f.base.path}/requests/${cost.operationId}`
 await http(creator.idToken,path,cost,200)
 assert.equal((await until(async()=>(await f.base.collection('results').doc(cost.operationId).get()).data(),'private opening cost')).status,'applied')
 const head=`${f.base.path}/privateHeads/openingCosts-${id}`
 await http(creator.idToken,head,undefined,200)
 await http(staff.idToken,head,undefined,403)
 await http(staff.idToken,path,undefined,403)
 const bad={...cost,operationId:randomUUID(),actorUid:staff.localId}
 await http(staff.idToken,`${f.base.path}/requests/${bad.operationId}`,bad,403)
 await members.doc(creator.localId).update({role:'staff',permissions:['editProducts']})
 await http(creator.idToken,head,undefined,403)
 await http(creator.idToken,path,undefined,403)
 await http(creator.idToken,`${f.base.path}/requests/${product.operationId}`,undefined,200)
})
test('alias create reassignment and stale request converge through the real request trigger',async()=>{
 const f=await fixture(),{localId:uid,idToken}=await user('alias-editor')
 await f.base.parent.parent.collection('members').doc(uid).set({active:true,role:'staff',permissions:['editProducts']})
 const createProduct=async title=>{
  const request=f.req(undefined,{title},{actorUid:uid})
  await http(idToken,`${f.base.path}/requests/${request.operationId}`,request,200)
  const result=await until(async()=>(await f.base.collection('results').doc(request.operationId).get()).data(),`alias target ${title}`)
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
  await http(idToken,`${f.base.path}/requests/${request.operationId}`,request,200)
  await until(async()=>(await f.base.collection('results').doc(request.operationId).get()).data()?.status==='applied',`console target ${title}`)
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
test('editor can submit atomic product and category opening command through real trigger',async()=> {
  const f=await fixture(),{localId:uid,idToken}=await user('opening-editor'),categoryId=randomUUID()
  await f.base.parent.parent.collection('members').doc(uid).set({active:true,role:'staff',permissions:['editProducts']})
  const r=f.req(undefined,{categoryAttributes:{categoryId,attributes:{}}},{actorUid:uid})
  r.kind='create-product';r.changes[0].fields.openingStock={quantity:'7',recordedAtMillis:'0'}
  r.changes.push({audience:'public',recordKey:`categories-${categoryId}`,fields:{name:'Atomic category',position:'0'},dependencies:[]})
  await http(idToken,`${f.base.path}/requests/${r.operationId}`,r,200)
  const result=await until(async()=>(await f.base.collection('results').doc(r.operationId).get()).data(),'authorized opening request')
  assert.equal(result.status,'applied')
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
async function financialFixture() {
  const f=await fixture(), administrator=await user('financial-admin'), shop=f.base.parent.parent
  await shop.collection('members').doc(administrator.localId).set({active:true,role:'admin',permissions:[]})
  const create=f.req(), key=create.changes[0].recordKey, productId=key.slice('products-'.length)
  async function submit(r) {
    await f.base.collection('requests').doc(r.operationId).create(r)
    return until(async()=>(await f.base.collection('results').doc(r.operationId).get()).data(),'financial lifecycle trigger')
  }
  assert.equal((await submit(create)).status,'applied')
  const head={datasetId:f.datasetId,onHand:4,revision:0,operationId:'',allocationDesignationId:'',allocatedQuantity:0}
  await shop.collection('stockBalances').doc(productId).set(head)
  async function remove() {
    const deletion=f.req(key,{}, {kind:'delete',editedAtMillis:String(Date.now()-1000)})
    assert.equal((await submit(deletion)).status,'applied')
    assert.equal((await f.base.collection('publicHeads').doc(key).get()).data().deleted,true)
  }
  return {...f,shop,administrator,create,key,productId,head,submit,remove}
}
async function arrival(f,expected=200) {
  const operationId=randomUUID(), actorUid=f.administrator.localId
  const receipt={actorUid,datasetId:f.datasetId,productId:f.productId,kind:'arrival',operationId,payloadJson:'{"quantity":3}',quantity:3,expectedBefore:4,beforeBalance:4,correctionKind:'',reason:'',saleId:'',designationId:'',outcome:'confirmed',conflict:'',resultBalance:7,resultRevision:1}
  await commit(f.administrator.idToken,f.shop.path,[[`stockBalances/${f.productId}`,{...f.head,onHand:7,revision:1,operationId}],[`stockOperations/${operationId}`,receipt]],expected)
  return operationId
}
test('active v2 tombstone rejects a malicious new arrival without changing retained financial data',async()=> {
  const f=await financialFixture()
  await f.shop.collection('sales').doc('retained').set({synthetic:'immutable receipt'})
  await f.shop.collection('stockOperations').doc('retained').set({synthetic:'immutable operation'})
  await f.remove()
  await arrival(f,403)
  assert.deepEqual((await f.shop.collection('stockBalances').doc(f.productId).get()).data(),f.head)
  assert.deepEqual((await f.shop.collection('sales').doc('retained').get()).data(),{synthetic:'immutable receipt'})
  assert.equal((await f.shop.collection('stockOperations').get()).size,1)
})
async function begin(f,{designationId='',secret,requested={[f.productId]:1},actorUid=f.administrator.localId,saleId=randomUUID(),reconciliationId=''}={}) {
  const payloadJson=JSON.stringify({saleId})
  const {createHash}=await import('node:crypto')
  const marker=(await f.shop.collection('sync').doc('live').get()).data()
  const attempt={actorUid,datasetId:f.datasetId,saleId,attemptId:randomUUID(),fingerprint:createHash('sha256').update(payloadJson).digest('hex'),designationId,reconciliationId,requested,lines:{},totalRupees:0,lastProductId:'',state:'pending',lifecycleEpoch:marker.epoch,lifecycleFence:marker.checkoutFence??0}
  const mutations=[[`stockCheckoutAttempts/${saleId}`,attempt,true]]
  if(secret)mutations.push([`stockCheckoutProofs/${saleId}`,{actorUid,attemptId:attempt.attemptId,secret}])
  await commit(f.administrator.idToken,f.shop.path,mutations)
  return {...attempt,startedAt:(await f.shop.collection('stockCheckoutAttempts').doc(saleId).get()).data().startedAt.toDate()}
}
async function stage(f,attempt,productId=f.productId,head=f.head,expected=200) {
  const allocatedAfter=head.allocatedQuantity-(attempt.designationId?1:0)
  const line={quantity:1,beforeBalance:head.onHand,resultBalance:head.onHand-1,resultRevision:head.revision+1,allocatedBefore:head.allocatedQuantity,allocatedAfter,allocationDesignationAfter:allocatedAfter===0?'':head.allocationDesignationId,receipt:{sku:`BP-${productId.toUpperCase()}`,title:'Pads',category:'Brakes',description:'',fitment:'',quotedPriceRupees:25}}
  const next={...attempt,lines:{...attempt.lines,[productId]:line},lastProductId:productId,totalRupees:attempt.totalRupees+25}
  await commit(f.administrator.idToken,f.shop.path,[[`stockCheckoutAttempts/${attempt.saleId}`,next],[`stockBalances/${productId}`,{...head,checkoutHold:{saleId:attempt.saleId,attemptId:attempt.attemptId,line}}]],expected)
  return next
}
async function finish(f,attempt,expected=200) {
  const {actorUid,datasetId,saleId,lines,totalRupees}=attempt
  const sale={actorUid,datasetId,saleId,operationId:saleId,payloadJson:JSON.stringify({saleId}),stockLines:lines,outcome:'confirmed',primaryProductId:Object.keys(lines)[0],receipt:{cartId:saleId,cartNumber:1,customer:'',recordedAt:0,cashRupees:totalRupees,totalRupees,changeRupees:0}}
  await commit(f.administrator.idToken,f.shop.path,[[`stockCheckoutAttempts/${saleId}`,{...attempt,state:'committed'}],[`sales/${saleId}`,sale]],expected)
  return sale
}
test('active v2 tombstone rejects a malicious new online checkout hold',async()=> {
  const f=await financialFixture();await f.remove()
  const attempt=await begin(f)
  await stage(f,attempt,f.productId,f.head,403)
  assert.deepEqual((await f.shop.collection('stockBalances').doc(f.productId).get()).data(),f.head)
  assert.equal((await f.shop.collection('sales').get()).size,0)
})
// Legacy fallback was removed in ADR 0010. All unavailable/mismatched
// lifecycle authority must fail closed, including a paused live marker.
test('v2 arrival fails closed for missing accepted product, other datasets and inactive markers',async()=> {
  for(const mode of ['missing','foreign-dataset','paused']) {
    const f=await financialFixture();await f.remove()
    if(mode==='missing')await f.base.collection('publicHeads').doc(f.key).delete()
    if(mode==='foreign-dataset')await f.shop.collection('sync').doc('live').update({datasetId:randomUUID()})
    if(mode==='paused')await f.shop.collection('sync').doc('live').update({state:'paused'})
    await arrival(f,403)
    assert.deepEqual((await f.shop.collection('stockBalances').doc(f.productId).get()).data(),f.head)
  }
})
test('explicit newer Admin restoration reopens arrivals and editors cannot restore through rules',async()=> {
  const f=await financialFixture();await f.remove()
  const editor=await user('restore-editor')
  await f.shop.collection('members').doc(editor.localId).set({active:true,role:'staff',permissions:['editProducts']})
  const restore=f.req(f.key,{}, {kind:'restore',actorUid:editor.localId,editedAtMillis:String(Date.now())})
  await http(editor.idToken,`${f.base.path}/requests/${restore.operationId}`,restore,403)
  const accepted={...restore,actorUid:f.administrator.localId,operationId:randomUUID()}
  await http(f.administrator.idToken,`${f.base.path}/requests/${accepted.operationId}`,accepted,200)
  const result=await until(async()=>(await f.base.collection('results').doc(accepted.operationId).get()).data(),'Admin restore')
  assert.equal(result.status,'applied')
  await arrival(f)
})
test('designated proof-backed offline sale still reconciles after deletion',async()=> {
  const f=await financialFixture(), {randomBytes,createHash}=await import('node:crypto')
  const secret=randomBytes(32).toString('hex'),designationId=createHash('sha256').update(secret).digest('hex')
  f.head={...f.head,allocationDesignationId:designationId,allocatedQuantity:2}
  await f.shop.collection('stockBalances').doc(f.productId).set(f.head)
  await f.shop.collection('offlineCheckout').doc('current').set({datasetId:f.datasetId,designationId})
  await f.remove()
  const attempt=await stage(f,await begin(f,{designationId,secret}))
  const sale=await finish(f,attempt)
  assert.deepEqual((await f.shop.collection('sales').doc(sale.saleId).get()).data(),sale)
})
test('committed checkout receipt recovery and hold materialization survive deletion without another sale',async()=> {
  const f=await financialFixture(), attempt=await stage(f,await begin(f)), sale=await finish(f,attempt)
  await f.remove()
  await http(f.administrator.idToken,`${f.shop.path}/sales/${sale.saleId}`,undefined,200)
  assert.deepEqual((await f.shop.collection('sales').doc(sale.saleId).get()).data(),sale)
  await finish(f,attempt,403)
  const line=attempt.lines[f.productId]
  await commit(f.administrator.idToken,f.shop.path,[[`stockBalances/${f.productId}`,{...f.head,onHand:line.resultBalance,revision:line.resultRevision,operationId:sale.saleId}]])
  assert.equal((await f.shop.collection('stockBalances').doc(f.productId).get()).data().onHand,3)
  assert.equal((await f.shop.collection('sales').get()).size,1)
})
test('accepted deletion after staging blocks the final online receipt',async()=> {
  const f=await financialFixture(), attempt=await stage(f,await begin(f))
  await f.remove()
  await finish(f,attempt,403)
  assert.equal((await f.shop.collection('sales').get()).size,0)
  assert.equal((await f.shop.collection('stockCheckoutAttempts').doc(attempt.saleId).get()).data().state,'pending')
})
test('unrelated deletion invalidates pending staging and finalization, and restoration never revives them',async()=> {
  const f=await financialFixture(), staged=await stage(f,await begin(f))
  const available=f.req(), availableId=available.changes[0].recordKey.slice('products-'.length)
  assert.equal((await f.submit(available)).status,'applied')
  await f.shop.collection('stockBalances').doc(availableId).set(f.head)
  const pending=await begin(f,{requested:{[availableId]:1}})
  const other=f.req(), key=other.changes[0].recordKey
  assert.equal((await f.submit(other)).status,'applied')
  const deletion=f.req(key,{}, {kind:'delete',editedAtMillis:String(Date.now()-1000)})
  assert.equal((await f.submit(deletion)).status,'applied')
  assert.equal((await f.shop.collection('sync').doc('live').get()).data().checkoutFence,1)
  // This attempt was prepared before the fence and has not staged any lines.
  await stage(f,pending,availableId,f.head,403)
  await finish(f,staged,403)
  assert.equal((await f.submit(f.req(key,{}, {kind:'restore',editedAtMillis:String(Date.now())}))).status,'applied')
  await finish(f,staged,403)
  await commit(f.administrator.idToken,f.shop.path,[[`stockCheckoutAttempts/${staged.saleId}`,{...staged,lifecycleFence:1}]],403)
  assert.equal((await f.shop.collection('sales').get()).size,0)
  // Cancellation/release is deliberately not gated; only a fresh invocation
  // captures the new revision and can create another online receipt.
  await commit(f.administrator.idToken,f.shop.path,[[`stockCheckoutAttempts/${staged.saleId}`,{...staged,state:'canceled'}]])
  await commit(f.administrator.idToken,f.shop.path,[[`stockBalances/${f.productId}`,f.head]])
  const fresh=await stage(f,await begin(f))
  assert.equal(fresh.lifecycleFence,1)
  await finish(f,fresh)
  assert.equal((await f.shop.collection('sales').get()).size,1)
})
test('active v2 rejects missing or spoofed lifecycle epoch, malformed fence and paused marker',async()=> {
  const f=await financialFixture(), attempt=await begin(f)
  const candidate=async(patch,expected=403)=> {
    const next={...attempt,saleId:randomUUID(),attemptId:randomUUID(),...patch}
    delete next.startedAt
    for(const key of Object.keys(next))if(next[key]===undefined)delete next[key]
    await commit(f.administrator.idToken,f.shop.path,[[`stockCheckoutAttempts/${next.saleId}`,next,true]],expected)
  }
  await candidate({lifecycleEpoch:undefined,lifecycleFence:undefined})
  await candidate({lifecycleEpoch:randomUUID()})
  for(const lifecycleFence of [-1,'0',null,1])await candidate({lifecycleFence})
  // Zero is the only fence default, but the epoch is required for active v2.
  await candidate({lifecycleFence:undefined},200)
  await http(f.administrator.idToken,`${f.shop.path}/sync/live`,{schemaVersion:2,datasetId:f.datasetId,epoch:f.epoch,state:'active',checkoutFence:0},403)
  await f.shop.collection('sync').doc('live').update({epoch:randomUUID()})
  await stage(f,attempt,f.productId,f.head,403)
  await f.shop.collection('sync').doc('live').update({state:'paused'})
  await candidate({lifecycleEpoch:undefined,lifecycleFence:undefined},403)
})
test('24-product active v2 checkout stays within staged rules lookup limits',async(t)=> {
  const f=await financialFixture(), products=[f.productId,...Array.from({length:23},()=>randomUUID())]
  for(const id of products.slice(1)) {
    await f.shop.collection('stockBalances').doc(id).set(f.head)
    await f.base.collection('publicHeads').doc(`products-${id}`).set({recordKey:`products-${id}`,deleted:false})
  }
  // Start through the same rules, with all requested identities captured up front.
  let attempt=await begin(f,{requested:Object.fromEntries(products.map(id=>[id,1]))})
  for(const id of products)attempt=await stage(f,attempt,id)
  const unrelated=f.req(), unrelatedKey=unrelated.changes[0].recordKey
  assert.equal((await f.submit(unrelated)).status,'applied')
  assert.equal((await f.submit(f.req(unrelatedKey,{}, {kind:'delete',editedAtMillis:String(Date.now()-1000)}))).status,'applied')
  await finish(f,attempt,403)
  assert.equal((await f.shop.collection('sales').get()).size,0)
  await commit(f.administrator.idToken,f.shop.path,[[`stockCheckoutAttempts/${attempt.saleId}`,{...attempt,state:'canceled'}]])
  for(const id of products)await commit(f.administrator.idToken,f.shop.path,[[`stockBalances/${id}`,f.head]])
  attempt=await begin(f,{requested:Object.fromEntries(products.map(id=>[id,1]))})
  assert.equal(attempt.lifecycleFence,1)
  for(const id of products)attempt=await stage(f,attempt,id)
  const sale=await finish(f,attempt)
  assert.equal(Object.keys((await f.shop.collection('sales').doc(sale.saleId).get()).data().stockLines).length,24)
  t.diagnostic('24 staged lines: stale final commit denied after unrelated deletion; cancellation, release, 24 fresh stages and final commit succeeded. Final lifecycle guard reads only sync/live (constant-size; no per-product reads).')
})
async function pendingOriginalReview() {
  const f=await financialFixture(), actor=await user('pending-original'), {randomBytes,createHash}=await import('node:crypto')
  const actorUid=actor.localId,secret=randomBytes(32).toString('hex'),designationId=createHash('sha256').update(secret).digest('hex')
  f.head={...f.head,allocationDesignationId:designationId,allocatedQuantity:2}
  await f.shop.collection('stockBalances').doc(f.productId).set(f.head)
  await f.shop.collection('offlineCheckout').doc('current').set({datasetId:f.datasetId,designationId})
  await f.shop.collection('members').doc(actorUid).set({active:true,role:'owner',permissions:['checkout']})
  const original=await stage({...f,administrator:actor},await begin({...f,administrator:actor},{designationId,secret}))
  await f.shop.collection('members').doc(actorUid).update({active:false})
  const review={actorUid,datasetId:f.datasetId,saleId:original.saleId,attemptId:randomUUID(),fingerprint:original.fingerprint,designationId,payloadJson:JSON.stringify({saleId:original.saleId}),state:'pending'}
  const proof={actorUid,attemptId:review.attemptId,secret}
  await commit(actor.idToken,f.shop.path,[[`offlineSaleReviews/${review.saleId}`,review],[`stockCheckoutProofs/${review.saleId}`,proof]])
  return {...f,actor,original,review,proof}
}
test('Admin verified review cancels only original pending attempt and reconciles with the review proof once',async()=> {
  const f=await pendingOriginalReview(), {original,review,proof}=f
  const ref=f.shop.collection('stockCheckoutAttempts').doc(original.saleId)
  const captured=(await ref.get()).data()
  const held=(await f.shop.collection('stockBalances').doc(f.productId).get()).data()
  // Admin has no installation secret: cancellation changes only state, never
  // adopts the old attempt ID or rewrites the captured review proof.
  await commit(f.administrator.idToken,f.shop.path,[[`stockCheckoutAttempts/${original.saleId}`,{...original,state:'canceled'}]])
  assert.deepEqual((await ref.get()).data(),{...captured,state:'canceled'})
  assert.deepEqual((await f.shop.collection('stockCheckoutProofs').doc(original.saleId).get()).data(),proof)
  assert.deepEqual((await f.shop.collection('stockBalances').doc(f.productId).get()).data(),held)
  assert.equal((await f.shop.collection('sales').get()).size,0)
  const fresh={...original,attemptId:review.attemptId,reconciliationId:review.saleId,lines:{},lastProductId:'',totalRupees:0,state:'pending'}
  delete fresh.startedAt
  await commit(f.administrator.idToken,f.shop.path,[[`stockCheckoutAttempts/${original.saleId}`,fresh,true]])
  fresh.startedAt=(await ref.get()).data().startedAt.toDate()
  // The new identity releases the old hold without spending its allocation.
  await commit(f.administrator.idToken,f.shop.path,[[`stockBalances/${f.productId}`,f.head]])
  const staged=await stage(f,fresh),sale=await finish(f,staged)
  await commit(f.administrator.idToken,f.shop.path,[[`offlineSaleReviews/${review.saleId}`,{...review,state:'confirmed',reviewedBy:f.administrator.localId}]])
  const line=staged.lines[f.productId]
  const settled={...f.head,onHand:line.resultBalance,revision:line.resultRevision,operationId:sale.saleId,allocatedQuantity:line.allocatedAfter,allocationDesignationId:line.allocationDesignationAfter}
  await commit(f.administrator.idToken,f.shop.path,[[`stockBalances/${f.productId}`,settled]])
  await finish(f,staged,403)
  assert.deepEqual((await f.shop.collection('stockBalances').doc(f.productId).get()).data(),settled)
  assert.equal(settled.onHand,3)
  assert.equal(settled.allocatedQuantity,1)
  assert.equal((await f.shop.collection('sales').get()).size,1)
  assert.deepEqual((await f.shop.collection('sales').doc(sale.saleId).get()).data(),sale)
  assert.deepEqual((await f.shop.collection('stockCheckoutProofs').doc(original.saleId).get()).data(),proof)
})
test('Admin cancellation rejects unrelated or invalid reviews without changing stock or sales',async()=> {
  const f=await pendingOriginalReview(), {original,review,proof}=f
  const attemptRef=f.shop.collection('stockCheckoutAttempts').doc(original.saleId)
  const reviewRef=f.shop.collection('offlineSaleReviews').doc(original.saleId)
  const proofRef=f.shop.collection('stockCheckoutProofs').doc(original.saleId)
  const designationRef=f.shop.collection('offlineCheckout').doc('current')
  const captured=(await attemptRef.get()).data(),held=(await f.shop.collection('stockBalances').doc(f.productId).get()).data()
  const designation={datasetId:f.datasetId,designationId:review.designationId}
  const cases=[
    ['missing review',reviewRef,null],
    ...Object.entries({actorUid:'another-actor',datasetId:randomUUID(),saleId:randomUUID(),fingerprint:'0'.repeat(64),designationId:'0'.repeat(64),state:'confirmed',attemptId:original.attemptId})
      .map(([key,value])=>[`review ${key}`,reviewRef,{...review,[key]:value}]),
    ['missing proof',proofRef,null],
    ...Object.entries({actorUid:'another-actor',attemptId:original.attemptId,secret:'0'.repeat(64)})
      .map(([key,value])=>[`proof ${key}`,proofRef,{...proof,[key]:value}]),
    ['retired designation',designationRef,{...designation,designationId:''}],
    ['replaced designation',designationRef,{...designation,designationId:'0'.repeat(64)}],
    ['foreign designation dataset',designationRef,{...designation,datasetId:randomUUID()}],
    ...Object.entries({actorUid:'another-actor',datasetId:randomUUID(),saleId:randomUUID(),fingerprint:'0'.repeat(64),designationId:'',reconciliationId:randomUUID(),state:'committed'})
      .map(([key,value])=>[`original ${key}`,attemptRef,{...captured,[key]:value}]),
  ]
  for(const [label,ref,data] of cases) {
    await attemptRef.set(captured);await reviewRef.set(review);await proofRef.set(proof);await designationRef.set(designation)
    if(data===null)await ref.delete();else await ref.set(data)
    const before=(await attemptRef.get()).data()
    await commit(f.administrator.idToken,f.shop.path,[[`stockCheckoutAttempts/${original.saleId}`,{...before,startedAt:before.startedAt.toDate(),state:'canceled'}]],403)
    assert.deepEqual((await attemptRef.get()).data(),before,label)
    assert.deepEqual((await f.shop.collection('stockBalances').doc(f.productId).get()).data(),held,label)
    assert.equal((await f.shop.collection('sales').get()).size,0,label)
  }
  await attemptRef.set(captured);await reviewRef.set(review);await proofRef.set(proof);await designationRef.set(designation)
  // Neither the revoked actor nor an active checkout owner gains Admin authority.
  const owner=await user('review-unrelated-owner')
  await f.shop.collection('members').doc(owner.localId).set({active:true,role:'owner',permissions:['checkout']})
  for(const actor of [f.actor,owner])await commit(actor.idToken,f.shop.path,[[`stockCheckoutAttempts/${original.saleId}`,{...original,state:'canceled'}]],403)
  // The exception must not allow editing the original captured identity/proof,
  // bypassing staging, or applying a stock deduction in the cancellation batch.
  await commit(f.administrator.idToken,f.shop.path,[[`stockCheckoutAttempts/${original.saleId}`,{...original,state:'canceled',attemptId:review.attemptId}]],403)
  await commit(f.administrator.idToken,f.shop.path,[[`stockCheckoutAttempts/${original.saleId}`,{...original,state:'canceled',reconciliationId:review.saleId}]],403)
  await finish(f,original,403)
  await commit(f.administrator.idToken,f.shop.path,[[`stockCheckoutAttempts/${original.saleId}`,{...original,state:'canceled'}],[`stockBalances/${f.productId}`,{...f.head,onHand:3,allocatedQuantity:1}]],403)
  assert.deepEqual((await attemptRef.get()).data(),captured)
  assert.deepEqual((await proofRef.get()).data(),proof)
  assert.deepEqual((await f.shop.collection('stockBalances').doc(f.productId).get()).data(),held)
  assert.equal((await f.shop.collection('sales').get()).size,0)
})
test('revoked designated actor can submit a deleted-product offline receipt for Admin reconciliation only',async()=> {
  const f=await financialFixture(), revoked=await user('deleted-revoked'), {randomBytes,createHash}=await import('node:crypto')
  const actorUid=revoked.localId,secret=randomBytes(32).toString('hex'),designationId=createHash('sha256').update(secret).digest('hex')
  f.head={...f.head,allocationDesignationId:designationId,allocatedQuantity:2}
  await f.shop.collection('stockBalances').doc(f.productId).set(f.head)
  await f.shop.collection('offlineCheckout').doc('current').set({datasetId:f.datasetId,designationId})
  await f.shop.collection('members').doc(actorUid).set({active:false,role:'staff',permissions:[]})
  await f.remove()
  const saleId=randomUUID(),payloadJson=JSON.stringify({saleId}),fingerprint=createHash('sha256').update(payloadJson).digest('hex'),attemptId=randomUUID()
  const review={actorUid,datasetId:f.datasetId,saleId,attemptId,fingerprint,designationId,payloadJson,state:'pending'}
  await commit(revoked.idToken,f.shop.path,[[`offlineSaleReviews/${saleId}`,review],[`stockCheckoutProofs/${saleId}`,{actorUid,attemptId,secret}]])
  let attempt=await begin(f,{actorUid,saleId,reconciliationId:saleId,designationId,secret})
  // The revoked actor cannot stage financial work; only the verified Admin can.
  await stage({...f,administrator:revoked},attempt,f.productId,f.head,403)
  attempt=await stage(f,attempt)
  const sale=await finish(f,attempt)
  assert.equal(sale.actorUid,actorUid)
  await commit(f.administrator.idToken,f.shop.path,[[`offlineSaleReviews/${saleId}`,{...review,state:'confirmed',reviewedBy:f.administrator.localId}]])
  assert.equal((await f.shop.collection('offlineSaleReviews').doc(saleId).get()).data().state,'confirmed')
  assert.equal((await f.shop.collection('sales').get()).size,1)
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
