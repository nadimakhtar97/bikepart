import test from 'node:test'
import assert from 'node:assert/strict'
import { createHash, randomUUID } from 'node:crypto'
import { fixture, db, project } from './helpers.mjs'
import { processRequest } from '../src/process-request.mjs'

const host=process.env.FIRESTORE_EMULATOR_HOST,auth=process.env.FIREBASE_AUTH_EMULATOR_HOST
const api=`http://${host}/v1/projects/${project}/databases/(default)/documents`
async function user(){
  const response=await fetch(`http://${auth}/identitytoolkit.googleapis.com/v1/accounts:signUp?key=synthetic-key`,{
    method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({email:`${randomUUID()}@example.test`,password:'synthetic-password-123',returnSecureToken:true})
  })
  assert.equal(response.status,200)
  return response.json()
}
function value(x){
  if(typeof x==='string')return {stringValue:x}
  if(typeof x==='number')return {integerValue:String(x)}
  if(typeof x==='boolean')return {booleanValue:x}
  if(Array.isArray(x))return {arrayValue:{values:x.map(value)}}
  return {mapValue:{fields:fields(x)}}
}
const fields=x=>Object.fromEntries(Object.entries(x).map(([k,v])=>[k,value(v)]))
async function commit(token,shop,mutations,expected){
  const writes=mutations.map(([path,data,start])=>({
    update:{name:`projects/${project}/databases/(default)/documents/shops/${shop}/${path}`,fields:fields(data)},
    ...(start?{updateTransforms:[{fieldPath:'startedAt',setToServerValue:'REQUEST_TIME'}]}:{})
  }))
  const response=await fetch(api+':commit',{method:'POST',headers:{Authorization:'Bearer '+token,'Content-Type':'application/json'},body:JSON.stringify({writes})})
  assert.equal(response.status,expected,await response.text())
}
test('authority records cannot be written by a client, and presence freezes direct legacy stock writes',async()=>{
  const f=await fixture(),admin=await user(),shop=`shops/${f.shopId}`
  await db.doc(shop+'/members/'+admin.localId).set({active:true,role:'admin',permissions:[]})
  const seed=f.req();assert.equal((await processRequest(db,f.shopId,seed)).status,'applied')
  const productId=seed.changes[0].recordKey.slice(9)
  const head={datasetId:f.datasetId,onHand:4,revision:0,operationId:'',allocationDesignationId:'',allocatedQuantity:0}
  const ref=db.doc(shop+'/stockBalances/'+productId)
  await ref.set(head)
  const authority={schemaVersion:1,state:'preparing',datasetId:f.datasetId,liveEpoch:f.epoch,authorityEpoch:1,
    primaryInstallationId:'a'.repeat(64),publicKeySpki:'opaque-test-only',lastConfirmedSequence:0}
  for(const path of ['checkoutAuthority/current','checkoutInstallations/'+randomUUID(),'checkoutEnrollmentChallenges/'+randomUUID(),'checkoutActivationChallenges/'+randomUUID(),'primaryCartTerminals/'+randomUUID(),'primaryStockCommits/'+randomUUID(),'primaryStockProjectionFeed/1/entries/0000000000000001','primaryCheckoutRequests/'+randomUUID(),'primaryCheckoutCartRequests/'+randomUUID(),'primaryCheckoutQueue/1/requests/'+randomUUID(),'primaryStockRequests/'+randomUUID(),'primaryStockQueue/1/requests/'+randomUUID()])
    await commit(admin.idToken,f.shopId,[[path,authority]],403)
  const privateFeedPath=shop+'/primaryStockProjectionFeed/1/entries/0000000000000001'
  await db.doc(privateFeedPath).set({sequence:1,private:'synthetic evidence'})
  assert.equal((await fetch(api+'/'+privateFeedPath,{headers:{Authorization:'Bearer '+admin.idToken}})).status,403)
  const designation={datasetId:f.datasetId,designationId:'b'.repeat(64)}
  await commit(admin.idToken,f.shopId,[['offlineCheckout/current',designation]],200)
  const attempt=()=>{
    const saleId=randomUUID()
    return {actorUid:admin.localId,datasetId:f.datasetId,saleId,attemptId:randomUUID(),fingerprint:createHash('sha256').update(saleId).digest('hex'),
      designationId:'',reconciliationId:'',requested:{[productId]:1},lines:{},totalRupees:0,lastProductId:'',state:'pending',lifecycleEpoch:f.epoch,lifecycleFence:0}
  }
  const before=attempt()
  await commit(admin.idToken,f.shopId,[[`stockCheckoutAttempts/${before.saleId}`,before,true]],200)
  await db.doc(shop+'/checkoutAuthority/current').set(authority)
  await commit(admin.idToken,f.shopId,[['offlineCheckout/current',{...designation,designationId:'c'.repeat(64)}]],403)
  const next=attempt()
  await commit(admin.idToken,f.shopId,[[`stockCheckoutAttempts/${next.saleId}`,next,true]],403)
  const operationId=randomUUID()
  const receipt={actorUid:admin.localId,datasetId:f.datasetId,productId,kind:'arrival',operationId,payloadJson:'{"quantity":3}',quantity:3,
    expectedBefore:4,beforeBalance:4,correctionKind:'',reason:'',saleId:'',designationId:'',outcome:'confirmed',conflict:'',resultBalance:7,resultRevision:1}
  await commit(admin.idToken,f.shopId,[[`stockBalances/${productId}`,{...head,onHand:7,revision:1,operationId}],[`stockOperations/${operationId}`,receipt]],403)
  assert.deepEqual((await ref.get()).data(),head)
  assert.equal((await db.doc(shop+'/stockOperations/'+operationId).get()).exists,false)
})
test('only active members can GET the one non-personal checkout wake document; no client writes or lists',async()=>{
  const f=await fixture(),admin=await user(),staff=await user(),pending=await user(),outsider=await user()
  const root='shops/'+f.shopId,path=root+'/primaryCheckoutSignals/current'
  await db.doc(root+'/members/'+admin.localId).set({active:true,role:'admin',permissions:[]})
  await db.doc(root+'/members/'+staff.localId).set({active:true,role:'staff',permissions:[]})
  await db.doc(root+'/members/'+pending.localId).set({active:false,role:'pendingApproval',permissions:[]})
  const get=async(account,url=path)=>(await fetch(api+'/'+url,{headers:{Authorization:'Bearer '+account.idToken}})).status
  assert.equal(await get(staff),404) // subscribe before the first signal exists
  const hint={schemaVersion:1,datasetId:f.datasetId,liveEpoch:f.epoch,checkoutFence:0,authorityEpoch:1,token:randomUUID()}
  await db.doc(path).set(hint)
  assert.equal(await get(admin),200);assert.equal(await get(staff),200)
  assert.equal(await get(pending),403);assert.equal(await get(outsider),403)
  assert.equal(await get(admin,root+'/primaryCheckoutSignals'),403)
  await commit(admin.idToken,f.shopId,[['primaryCheckoutSignals/current',{...hint,token:randomUUID()}]],403)
  await commit(staff.idToken,f.shopId,[['primaryCheckoutSignals/current',hint]],403)
  assert.deepEqual((await db.doc(path).get()).data(),hint)
  await db.doc(root+'/members/'+staff.localId).update({active:false})
  assert.equal(await get(staff),403)
})

test('server trigger fences opening stock and product deletion while preserving pure catalog changes',async()=>{
  const f=await fixture(),shop=`shops/${f.shopId}`
  const original=f.req();assert.equal((await processRequest(db,f.shopId,original)).status,'applied')
  const key=original.changes[0].recordKey
  await db.doc(shop+'/checkoutAuthority/current').set({state:'preparing'})
  const opening=f.req();opening.kind='create-product';opening.changes[0].fields.openingStock={quantity:'2',recordedAtMillis:'0'}
  assert.equal((await processRequest(db,f.shopId,opening)).code,'primary-authority-required')
  assert.equal((await db.doc(shop+'/stockBalances/'+opening.changes[0].recordKey.slice(9)).get()).exists,false)
  assert.equal((await processRequest(db,f.shopId,f.req(key,{},{kind:'delete'}))).code,'primary-authority-required')
  assert.equal((await processRequest(db,f.shopId,f.req(key,{title:'Safe metadata'},{kind:'edit'}))).status,'applied')
  assert.equal((await f.base.collection('publicHeads').doc(key).get()).data().deleted,false)
})


test('private primary arrival costs remain Admin-only after a member is demoted',async()=>{
  const f=await fixture(),account=await user(),shop='shops/'+f.shopId
  const member=db.doc(shop+'/members/'+account.localId)
  await member.set({active:true,role:'admin',permissions:[]})
  const privateId=randomUUID(),plainId=randomUUID()
  const root=db.doc(shop)
  await root.collection('stockOperations').doc(privateId).set({actorUid:account.localId,kind:'arrival',
    privateCostIncluded:true,payloadJson:'{"unitCostRupees":"10"}'})
  await root.collection('stockOperations').doc(plainId).set({actorUid:account.localId,kind:'arrival',
    privateCostIncluded:false,payloadJson:'{"quantity":"1"}'})
  const get=async id=>(await fetch(api+'/'+shop+'/stockOperations/'+id,{headers:{Authorization:'Bearer '+account.idToken}})).status
  assert.equal(await get(privateId),200)
  await member.set({active:true,role:'staff',permissions:['receiveStock']})
  assert.equal(await get(privateId),403)
  assert.equal(await get(plainId),200)
})
