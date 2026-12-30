import test from 'node:test'
import assert from 'node:assert/strict'
import { createHash, generateKeyPairSync, randomUUID, sign } from 'node:crypto'
import { initializeApp, deleteApp } from 'firebase-admin/app'
import { getAuth } from 'firebase-admin/auth'
import { processSecondaryStockRequest, processSecondaryCheckoutRequest, readDeviceKey, secondaryStockRequestProofBytes, secondaryRequestProofBytes, publishPrimaryMovement, authorityProofBytes, readPrimaryHistoryPage, requestPrimaryDrain, beginPrimarySeal, finishPrimarySeal, sealProofBytes, declarePrimaryLost, readLostRecoveryStatus, resolveLostRecoveryRequests, recordLostRecoveryCounts, readLostRecoveryCountPage, beginLostRecoveryVerification, verifyLostRecoveryPage } from '../src/primary-checkout-authority.mjs'
import { fixture, db, project } from './helpers.mjs'
import { processRequest, processAuthorizedPrimaryCatalog } from '../src/process-request.mjs'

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

test('final single writer fence is unconditional, including before primary selection',async()=>{
  const f=await fixture(),shop='shops/'+f.shopId
  const seed=f.req()
  // Trusted fixture creates a complete accepted catalog head; this is not an
  // external direct writer. The signed primary end-to-end suite covers real creation.
  assert.equal((await db.runTransaction(tx=>processAuthorizedPrimaryCatalog(tx,db,f.shopId,seed))).status,'applied')
  const key=seed.changes[0].recordKey,productId=key.slice(9)
  const head={datasetId:f.datasetId,onHand:4,revision:0,operationId:'',allocationDesignationId:'',allocatedQuantity:0}
  const ref=db.doc(shop+'/stockBalances/'+productId)
  await ref.set(head)
  const receiptId=randomUUID(),saleId=randomUUID()
  await db.doc(shop+'/stockOperations/'+receiptId).set({actorUid:'admin',kind:'arrival',payloadJson:'{"quantity":"1"}'})
  await db.doc(shop+'/sales/'+saleId).set({actorUid:'admin',payloadJson:'{"quantity":"1"}'})
  const actors=await Promise.all(['admin','owner','staff'].map(async role=>{
    const account=await user()
    await db.doc(shop+'/members/'+account.localId).set({active:true,role,permissions:['editProducts','receiveStock','correctStock','checkout','readSales']})
    return {role,account}
  }))
  for(const state of [null,'preparing','active','recovery-required']){
    if(state)await db.doc(shop+'/checkoutAuthority/current').set({state})
    for(const {role,account} of actors){
      const raw=async path=>(await fetch(api+'/'+shop+'/'+path,{headers:{Authorization:'Bearer '+account.idToken}})).status
      for(const path of ['stockBalances/'+productId,'stockOperations/'+receiptId,'sales/'+saleId])assert.equal(await raw(path),403,role+': '+state+': '+path)
      const operationId=randomUUID(),newSale=randomUUID()
      const operation={actorUid:account.localId,datasetId:f.datasetId,productId,kind:'arrival',operationId,payloadJson:'{"quantity":3}',quantity:3,
        expectedBefore:4,beforeBalance:4,correctionKind:'',reason:'',saleId:'',designationId:'',outcome:'confirmed',conflict:'',resultBalance:7,resultRevision:1}
      await commit(account.idToken,f.shopId,[[`stockBalances/${productId}`,{...head,onHand:7,revision:1,operationId}],[`stockOperations/${operationId}`,operation]],403)
      await commit(account.idToken,f.shopId,[['offlineCheckout/current',{datasetId:f.datasetId,designationId:'b'.repeat(64)}]],403)
      const attempt={actorUid:account.localId,datasetId:f.datasetId,saleId:newSale,attemptId:randomUUID(),fingerprint:createHash('sha256').update(newSale).digest('hex'),
        designationId:'',reconciliationId:'',requested:{[productId]:1},lines:{},totalRupees:0,lastProductId:'',state:'pending',lifecycleEpoch:f.epoch,lifecycleFence:0}
      await commit(account.idToken,f.shopId,[[`stockCheckoutAttempts/${newSale}`,attempt,true]],403)
      await commit(account.idToken,f.shopId,[[`operations/${randomUUID()}`,{actorUid:account.localId,deviceId:'phone',kind:'checkout',payload:{}}]],403)
    }
    for(const request of [f.req(),f.req(key,{},{kind:'delete'}),f.req(key,{archived:true},{kind:'edit'})]) {
      assert.equal((await processRequest(db,f.shopId,request)).code,'primary-authority-required',String(state))
    }
    const opening=f.req();opening.kind='create-product';opening.changes[0].fields.openingStock={quantity:'2',recordedAtMillis:'0'}
    assert.equal((await processRequest(db,f.shopId,opening)).code,'primary-authority-required',String(state))
    const metadata=f.req(key,{title:'Safe metadata '+state},{kind:'edit',editedAtMillis:String(Date.now())})
    assert.equal((await processRequest(db,f.shopId,metadata)).status,'applied')
    const missing=f.req();missing.kind='edit';delete missing.changes[0].fields.archived
    assert.equal((await processRequest(db,f.shopId,missing)).code,'missing-existing-product')
    assert.deepEqual((await ref.get()).data(),head)
  }
})

test('metadata for an existing product may atomically create lookup records without minting stock',async()=>{
  const f=await fixture(),seed=f.req()
  assert.equal((await db.runTransaction(tx=>processAuthorizedPrimaryCatalog(tx,db,f.shopId,seed))).status,'applied')
  const key=seed.changes[0].recordKey,locationId=randomUUID()
  const request=f.req(key,{}, {kind:'edit',editedAtMillis:String(Date.now())})
  request.kind='create'
  request.changes[0].fields={locations:[locationId]}
  request.changes.push({audience:'public',recordKey:'locations-'+locationId,fields:{name:'Synthetic rack',retired:false},dependencies:[]})
  assert.equal((await processRequest(db,f.shopId,request)).status,'applied')
  assert.deepEqual((await f.base.collection('publicHeads').doc(key).get()).data().fields.locations,[locationId])
  assert.equal((await db.doc('shops/'+f.shopId+'/stockBalances/'+key.slice(9)).get()).exists,false)
  const malicious=f.req()
  delete malicious.changes[0].fields.archived
  assert.equal((await processRequest(db,f.shopId,malicious)).code,'primary-authority-required')
})
