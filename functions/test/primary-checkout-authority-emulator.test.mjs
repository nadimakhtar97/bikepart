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
test('authority records and removed direct stock routes cannot be written by a client',async()=>{
  const f=await fixture(),admin=await user(),shop=`shops/${f.shopId}`
  await db.doc(shop+'/members/'+admin.localId).set({active:true,role:'admin',permissions:[]})
  const seed=f.req();assert.equal((await db.runTransaction(tx=>processAuthorizedPrimaryCatalog(tx,db,f.shopId,seed))).status,'applied')
  const productId=seed.changes[0].recordKey.slice(9)
  const head={datasetId:f.datasetId,onHand:4,revision:0,operationId:'',allocationDesignationId:'',allocatedQuantity:0}
  const ref=db.doc(shop+'/stockBalances/'+productId)
  await ref.set(head)
  const authority={schemaVersion:1,state:'preparing',datasetId:f.datasetId,liveEpoch:f.epoch,authorityEpoch:1,
    primaryInstallationId:'a'.repeat(64),publicKeySpki:'opaque-test-only',lastConfirmedSequence:0}
  for(const path of ['checkoutAuthority/current','checkoutAuthorityTransitions/1','checkoutInstallations/'+randomUUID(),'checkoutEnrollmentChallenges/'+randomUUID(),'checkoutActivationChallenges/'+randomUUID(),'primaryCartTerminals/'+randomUUID(),'primaryStockCommits/'+randomUUID(),'primaryStockProjectionFeed/0000000000000001','primaryCheckoutRequests/'+randomUUID(),'primaryCheckoutCartRequests/'+randomUUID(),'primaryCheckoutQueue/1/requests/'+randomUUID(),'primaryStockPrivateCosts/'+randomUUID(),'primaryStockRequests/'+randomUUID(),'primaryStockQueue/1/requests/'+randomUUID()])
    await commit(admin.idToken,f.shopId,[[path,authority]],403)
  const privateFeedPath=shop+'/primaryStockProjectionFeed/0000000000000001'
  await db.doc(privateFeedPath).set({sequence:1,private:'synthetic evidence'})
  assert.equal((await fetch(api+'/'+privateFeedPath,{headers:{Authorization:'Bearer '+admin.idToken}})).status,403)
  const designation={datasetId:f.datasetId,designationId:'b'.repeat(64)}
  await commit(admin.idToken,f.shopId,[['offlineCheckout/current',designation]],403)
  const attempt=()=>{
    const saleId=randomUUID()
    return {actorUid:admin.localId,datasetId:f.datasetId,saleId,attemptId:randomUUID(),fingerprint:createHash('sha256').update(saleId).digest('hex'),
      designationId:'',reconciliationId:'',requested:{[productId]:1},lines:{},totalRupees:0,lastProductId:'',state:'pending',lifecycleEpoch:f.epoch,lifecycleFence:0}
  }
  const before=attempt()
  await commit(admin.idToken,f.shopId,[[`stockCheckoutAttempts/${before.saleId}`,before,true]],403)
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
  const original=f.req();assert.equal((await db.runTransaction(tx=>processAuthorizedPrimaryCatalog(tx,db,f.shopId,original))).status,'applied')
  const key=original.changes[0].recordKey
  await db.doc(shop+'/checkoutAuthority/current').set({state:'preparing'})
  const opening=f.req();opening.kind='create-product';opening.changes[0].fields.openingStock={quantity:'2',recordedAtMillis:'0'}
  assert.equal((await processRequest(db,f.shopId,opening)).code,'primary-authority-required')
  assert.equal((await db.doc(shop+'/stockBalances/'+opening.changes[0].recordKey.slice(9)).get()).exists,false)
  assert.equal((await processRequest(db,f.shopId,f.req(key,{},{kind:'delete'}))).code,'primary-authority-required')
  assert.equal((await processRequest(db,f.shopId,f.req(key,{title:'Safe metadata'},{kind:'edit'}))).status,'applied')
  assert.equal((await f.base.collection('publicHeads').doc(key).get()).data().deleted,false)
})


test('raw history is unavailable to every client, including Admin',async()=>{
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
  assert.equal(await get(privateId),403)
  await member.set({active:true,role:'staff',permissions:['receiveStock']})
  assert.equal(await get(privateId),403)
  assert.equal(await get(plainId),403)
})


// Runs the real signed request processor, real emulator Auth token validation
// and real Firestore transactions independently of the HTTP Functions wrapper.
test('real delegated queue scan and concurrent cross-namespace reservations are bounded and atomic',async()=>{
  const f=await fixture(),owner=await user(),staff=await user(),shop=db.doc('shops/'+f.shopId)
  const authApp=initializeApp({projectId:project},randomUUID()), verifier=getAuth(authApp)
  try{
    const scope={projectId:project,shopId:f.shopId,datasetId:f.datasetId,liveEpoch:f.epoch,checkoutFence:0}
    const keys=generateKeyPairSync('ec',{namedCurve:'prime256v1'}),secondary=generateKeyPairSync('ec',{namedCurve:'prime256v1'})
    const primaryKey=keys.publicKey.export({type:'spki',format:'der'}).toString('base64url')
    const secondaryKey=secondary.publicKey.export({type:'spki',format:'der'}).toString('base64url')
    const primaryId=readDeviceKey(primaryKey).installationId, secondaryId=readDeviceKey(secondaryKey).installationId
    await shop.collection('members').doc(owner.localId).set({active:true,role:'owner',permissions:[]})
    await shop.collection('members').doc(staff.localId).set({active:true,role:'staff',permissions:['checkout','receiveStock','correctStock']})
    await shop.collection('checkoutAuthority').doc('current').set({schemaVersion:1,state:'active',datasetId:f.datasetId,
      liveEpoch:f.epoch,authorityEpoch:1,primaryInstallationId:primaryId,publicKeySpki:primaryKey,lastConfirmedSequence:0})
    await shop.collection('checkoutInstallations').doc(secondaryId).set({schemaVersion:1,installationId:secondaryId,
      publicKeySpki:secondaryKey,enrolledUid:staff.localId,datasetId:f.datasetId,liveEpoch:f.epoch})
    const make=(action,account,key,installationId,id,payload,stock=true)=>{
      const envelope={action,scope,authorityEpoch:1,installationId,actorUid:account.localId,requestId:id,
        payloadSha256:createHash('sha256').update(payload).digest('hex')}
      return {envelope,payload,signature:sign('sha256',(stock?secondaryStockRequestProofBytes:secondaryRequestProofBytes)(envelope),key.privateKey).toString('base64url')}
    }
    const call=(account,request,stock=true)=>(stock?processSecondaryStockRequest:processSecondaryCheckoutRequest)(
      {config:{projectId:project,shopId:f.shopId},db,auth:verifier,idToken:account.idToken},request)
    const productId=randomUUID()
    for(let i=1;i<=21;i++){
      const id=`00000000-0000-4000-8000-${String(i).padStart(12,'0')}`
      const body=JSON.stringify({schemaVersion:1,kind:'correction',operationId:id,productId,quantity:'3',expectedBalance:'3',
        correctionKind:'PhysicalCount',reason:'Synthetic count'})
      assert.equal((await call(staff,make('submit',staff,secondary,secondaryId,id,body))).state,'pending')
    }
    const arrivalId='ffffffff-ffff-4fff-8fff-ffffffffffff'
    const arrival=JSON.stringify({schemaVersion:1,kind:'arrival',operationId:arrivalId,productId,quantity:'1'})
    await call(staff,make('submit',staff,secondary,secondaryId,arrivalId,arrival))
    const page=await call(owner,make('list',owner,keys,primaryId,randomUUID(),''))
    assert.equal(page.requests.length,20)
    assert.ok(page.requests.every(row=>row.kind==='correction'&&row.payload===undefined))
    for(const row of page.requests){
      assert.equal((await call(owner,make('claim',owner,keys,primaryId,row.requestId,''))).state,'claimed')
      await call(owner,make('reject',owner,keys,primaryId,row.requestId,'stock-changed'))
    }
    const second=await call(owner,make('list',owner,keys,primaryId,randomUUID(),''))
    assert.equal(second.requests.length,2)
    assert.ok(second.requests.some(row=>row.requestId===arrivalId))
    assert.equal((await call(owner,make('claim',owner,keys,primaryId,arrivalId,''))).state,'claimed')
    await call(owner,make('reject',owner,keys,primaryId,arrivalId,'stock-changed'))
    assert.equal((await call(owner,make('list',owner,keys,primaryId,randomUUID(),''))).requests.length,1)
    // Both transaction paths read the opposing namespace. Concurrent submit
    // cannot reserve the same operation identity twice.
    const id=randomUUID(),stockBody=JSON.stringify({schemaVersion:1,kind:'arrival',operationId:id,productId,quantity:'1'})
    const cartBody=JSON.stringify({schemaVersion:1,cartId:randomUUID(),cartNumber:'1',editVersion:'1',originDeviceId:randomUUID(),
      originLabel:'Synthetic',customer:'',customerPhone:'',customerAddress:'',cashRupees:'1',lines:[{productId,quantity:'1',quotedPriceRupees:'1'}]})
    const both=await Promise.allSettled([call(staff,make('submit',staff,secondary,secondaryId,id,stockBody)),
      call(staff,make('submit',staff,secondary,secondaryId,id,cartBody,false),false)])
    assert.equal(both.filter(r=>r.status==='fulfilled').length,1)
    const [stock,checkout]=await Promise.all([shop.collection('primaryStockRequests').doc(id).get(),shop.collection('primaryCheckoutRequests').doc(id).get()])
    assert.notEqual(stock.exists,checkout.exists)
    assert.equal((await shop.collection('checkoutAuthority').doc('current').get()).data().lastConfirmedSequence,0)
    assert.equal((await shop.collection('stockBalances').doc(productId).get()).exists,false)
  }finally{await deleteApp(authApp)}
})


test('redacted private arrival is atomically published and only Admin history receives the original zero cost',async()=>{
  const f=await fixture(),owner=await user(),admin=await user(),shop=db.doc('shops/'+f.shopId)
  const authApp=initializeApp({projectId:project},randomUUID()),verifier=getAuth(authApp)
  try{
    const scope={projectId:project,shopId:f.shopId,datasetId:f.datasetId,liveEpoch:f.epoch,checkoutFence:0}
    const primaryKeys=generateKeyPairSync('ec',{namedCurve:'prime256v1'}),adminKeys=generateKeyPairSync('ec',{namedCurve:'prime256v1'})
    const primaryKey=primaryKeys.publicKey.export({type:'spki',format:'der'}).toString('base64url'),adminKey=adminKeys.publicKey.export({type:'spki',format:'der'}).toString('base64url')
    const primaryId=readDeviceKey(primaryKey).installationId,adminId=readDeviceKey(adminKey).installationId
    await shop.collection('members').doc(owner.localId).set({active:true,role:'owner',permissions:['receiveStock']})
    await shop.collection('members').doc(admin.localId).set({active:true,role:'admin',permissions:[]})
    await shop.collection('checkoutAuthority').doc('current').set({schemaVersion:1,state:'active',datasetId:f.datasetId,liveEpoch:f.epoch,
      authorityEpoch:1,primaryInstallationId:primaryId,publicKeySpki:primaryKey,lastConfirmedSequence:0})
    await shop.collection('checkoutInstallations').doc(adminId).set({schemaVersion:1,installationId:adminId,publicKeySpki:adminKey,
      enrolledUid:admin.localId,datasetId:f.datasetId,liveEpoch:f.epoch})
    const productId=randomUUID(),id=randomUUID(),balance=shop.collection('stockBalances').doc(productId)
    await balance.set({schemaVersion:1,datasetId:f.datasetId,liveEpoch:f.epoch,authorityEpoch:1,onHand:'10',revision:0,operationId:randomUUID()})
    const categoryId=randomUUID(),category='categories-'+categoryId,key='products-'+productId
    await f.base.collection('publicHeads').doc(category).set({recordKey:category,deleted:false,fields:{name:'Synthetic category',position:'0'},stamps:{},dependencies:[]})
    await f.base.collection('publicHeads').doc(key).set({recordKey:key,deleted:false,fields:{title:'Synthetic part',
      description:'',sku:'BP-'+productId.toUpperCase(),priceRupees:'25',threshold:null,archived:false,
      categoryAttributes:{categoryId,attributes:{}}},stamps:{},dependencies:[category]})
    const options=account=>({config:{projectId:project,shopId:f.shopId},db,auth:verifier,idToken:account.idToken})
    const make=(action,account,key,installationId,payload)=>{
      const envelope={action,scope,authorityEpoch:1,installationId,actorUid:account.localId,requestId:id,
        payloadSha256:createHash('sha256').update(payload).digest('hex')}
      return {envelope,payload,signature:sign('sha256',secondaryStockRequestProofBytes(envelope),key.privateKey).toString('base64url')}
    }
    const costStamp={editedAtMillis:String(Date.now()),counter:'0'}
    const raw=JSON.stringify({schemaVersion:1,kind:'arrival',operationId:id,productId,quantity:'3',unitCostRupees:'0',costStamp})
    const submitted=await processSecondaryStockRequest(options(admin),make('submit',admin,adminKeys,adminId,raw))
    const claim=await processSecondaryStockRequest(options(owner),make('claim',owner,primaryKeys,primaryId,''))
    assert.equal(JSON.parse(claim.payload).unitCostRupees,undefined)
    assert.equal(JSON.parse(claim.payload).costStamp,undefined)
    assert.equal(claim.payloadSha256,submitted.payloadSha256)
    assert.equal(claim.executionPayloadSha256,createHash('sha256').update(claim.payload).digest('hex'))
    const payload=JSON.stringify({schemaVersion:1,kind:'arrival',actorUid:admin.localId,operationId:id,productId,quantity:'3',
      before:'10',after:'13',recordedAt:'12345',secondaryRequest:{requestId:id,payloadSha256:claim.payloadSha256,
        executionPayloadSha256:claim.executionPayloadSha256}})
    const envelope={purpose:'publish-stock',scope,authorityEpoch:1,installationId:primaryId,actorUid:owner.localId,operationId:id,
      sequence:1,payloadSha256:createHash('sha256').update(payload).digest('hex')}
    const signed={envelope,payload,signature:sign('sha256',authorityProofBytes(envelope),primaryKeys.privateKey).toString('base64url')}
    const confirmed=await publishPrimaryMovement(options(owner),signed)
    assert.deepEqual(await publishPrimaryMovement(options(owner),signed),confirmed)
    assert.equal((await balance.get()).data().onHand,'13')
    const current=f.base.collection('privateHeads').doc('productCosts-'+productId)
    const cost=(await current.get()).data()
    assert.equal(cost.fields.buyingPrice,'0')
    assert.deepEqual(cost.stamps.buyingPrice,{...costStamp,actorId:admin.localId,operationId:id})
    assert.equal((await fetch(api+'/'+current.path,{headers:{Authorization:'Bearer '+owner.idToken}})).status,403)
    const evidence=(await shop.collection('primaryStockPrivateCosts').doc(id).get()).data()
    assert.equal(JSON.parse(evidence.originalPayloadJson).unitCostRupees,'0')
    const history=account=>readPrimaryHistoryPage(options(account),{scope,authorityEpoch:1,afterSequence:0,limit:20,audienceKey:null})
    assert.equal(JSON.parse((await history(owner)).entries[0].payload).unitCostRupees,undefined)
    assert.equal(JSON.parse((await history(admin)).entries[0].payload).unitCostRupees,'0')
    for(const account of [owner,admin])assert.equal((await fetch(api+'/'+shop.path+'/primaryStockPrivateCosts/'+id,
      {headers:{Authorization:'Bearer '+account.idToken}})).status,403)
    assert.equal((await processSecondaryStockRequest(options(admin),make('status',admin,adminKeys,adminId,''))).state,'confirmed')
  }finally{await deleteApp(authApp)}
})

test('real Auth and Firestore drain retires the selected signing key only after both queues empty',async()=>{
  const f=await fixture(),admin=await user(),owner=await user(),shop=db.doc('shops/'+f.shopId)
  const authApp=initializeApp({projectId:project},randomUUID()),verifier=getAuth(authApp)
  try{
    const scope={projectId:project,shopId:f.shopId,datasetId:f.datasetId,liveEpoch:f.epoch,checkoutFence:0}
    const keys=generateKeyPairSync('ec',{namedCurve:'prime256v1'}),publicKeySpki=keys.publicKey.export({type:'spki',format:'der'}).toString('base64url')
    const installationId=readDeviceKey(publicKeySpki).installationId,authorityEpoch=1
    await shop.collection('members').doc(admin.localId).set({active:true,role:'admin',permissions:[]})
    await shop.collection('members').doc(owner.localId).set({active:true,role:'owner',permissions:[]})
    const current=shop.collection('checkoutAuthority').doc('current')
    await current.set({schemaVersion:1,state:'active',datasetId:f.datasetId,liveEpoch:f.epoch,authorityEpoch,
      primaryInstallationId:installationId,publicKeySpki,lastConfirmedSequence:0})
    const options=account=>({config:{projectId:project,shopId:f.shopId},db,auth:verifier,idToken:account.idToken})
    const drain=account=>requestPrimaryDrain(options(account),{scope,authorityEpoch,installationId})
    await assert.rejects(drain(owner))
    assert.equal((await drain(admin)).state,'draining')
    const queue=shop.collection('primaryStockQueue').doc('1').collection('requests').doc(randomUUID())
    await queue.set({state:'pending'})
    await assert.rejects(beginPrimarySeal(options(owner),{scope}))
    await queue.delete()
    const challenge=await beginPrimarySeal(options(owner),{scope})
    const signature=sign('sha256',sealProofBytes(challenge),keys.privateKey).toString('base64url')
    assert.equal((await finishPrimarySeal(options(owner),{scope,challenge,signature})).state,'retired')
    assert.equal((await finishPrimarySeal(options(owner),{scope,challenge,signature})).state,'retired')
    assert.equal((await current.get()).data().lastConfirmedSequence,0)
    const transition=shop.collection('checkoutAuthorityTransitions').doc('1')
    assert.equal((await transition.get()).data().sealedSequence,0)
    assert.equal((await fetch(api+'/'+transition.path,{headers:{Authorization:'Bearer '+admin.idToken}})).status,403)
  }finally{await deleteApp(authApp)}
})


test('real Auth and Firestore lost recovery verifies both catalog and stock across multiple pages before retirement',async()=>{
  const f=await fixture(),admin=await user(),owner=await user(),shop=db.doc('shops/'+f.shopId)
  const authApp=initializeApp({projectId:project},randomUUID()),verifier=getAuth(authApp)
  try{
    const scope={projectId:project,shopId:f.shopId,datasetId:f.datasetId,liveEpoch:f.epoch,checkoutFence:0},epoch=1
    const key=generateKeyPairSync('ec',{namedCurve:'prime256v1'}).publicKey.export({type:'spki',format:'der'}).toString('base64url')
    const installationId=readDeviceKey(key).installationId
    await shop.collection('members').doc(admin.localId).set({active:true,role:'admin',permissions:[]})
    await shop.collection('members').doc(owner.localId).set({active:true,role:'owner',permissions:[]})
    await shop.collection('checkoutAuthority').doc('current').set({schemaVersion:1,state:'active',datasetId:f.datasetId,
      liveEpoch:f.epoch,authorityEpoch:epoch,primaryInstallationId:installationId,publicKeySpki:key,lastConfirmedSequence:1})
    const counts=[],batch=db.batch()
    for(let i=1;i<=101;i++){
      const productId='00000000-0000-4000-8000-'+String(i).padStart(12,'0')
      batch.set(shop.collection('stockBalances').doc(productId),{schemaVersion:1,datasetId:f.datasetId,liveEpoch:f.epoch,
        authorityEpoch:epoch,onHand:'1',revision:1,operationId:randomUUID()})
      batch.set(f.base.collection('publicHeads').doc('products-'+productId),{deleted:false,fields:{sku:'BP-'+productId.toUpperCase(),archived:false,title:'Synthetic part '+i}})
      counts.push({productId,quantity:i===1?'0':'1',requestId:randomUUID(),expectedCountVersion:null})
    }
    await batch.commit()
    const options=account=>({config:{projectId:project,shopId:f.shopId},db,auth:verifier,idToken:account.idToken})
    const declaration={scope,authorityEpoch:epoch,installationId,physicalRetirementAcknowledged:true,unsyncedSalesAcknowledged:true}
    await assert.rejects(declarePrimaryLost(options(owner),declaration))
    const lost=await declarePrimaryLost(options(admin),declaration),recovery={scope,authorityEpoch:epoch,recoveryId:lost.recoveryId}
    for(let i=0;i<counts.length;i+=40)await recordLostRecoveryCounts(options(admin),{...recovery,counts:counts.slice(i,i+40)})
    await beginLostRecoveryVerification(options(admin),recovery)
    let pages=0,result
    do{result=await verifyLostRecoveryPage(options(admin),recovery);pages++;assert.ok(pages<=4)}while(result.state==='verifying')
    assert.equal(result.state,'retired');assert.equal(pages,4);assert.equal(result.verifiedStock,101);assert.equal(result.verifiedCatalog,101)
    assert.equal(result.lastConfirmedSequence,2)
    const count=shop.collection('checkoutAuthorityTransitions').doc('1').collection('counts').doc(counts[0].productId)
    assert.equal((await count.get()).data().actualQuantity,'0')
    assert.equal((await fetch(api+'/'+count.path,{headers:{Authorization:'Bearer '+admin.idToken}})).status,403)
    assert.equal((await shop.collection('stockBalances').doc(counts[1].productId).get()).data().revision,1)
  }finally{await deleteApp(authApp)}
})
