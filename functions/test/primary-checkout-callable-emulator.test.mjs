import test from 'node:test'
import assert from 'node:assert/strict'
import { randomUUID, generateKeyPairSync, sign, createHash } from 'node:crypto'
import { initializeApp } from 'firebase-admin/app'
import { getAuth } from 'firebase-admin/auth'
import { getFirestore } from 'firebase-admin/firestore'
import { approvalCreateProofBytes } from '../src/approval-device-proof.mjs'
import { enrollmentProofBytes, activationProofBytes, authorityProofBytes, secondaryRequestProofBytes, secondaryStockRequestProofBytes } from '../src/primary-checkout-authority.mjs'

const projectId='demo-bikepart-permissions',shopId='primary-checkout-callable-shop'
assert.match(process.env.FIRESTORE_EMULATOR_HOST??'',/^(127\.0\.0\.1|localhost):\d+$/)
assert.match(process.env.FIREBASE_AUTH_EMULATOR_HOST??'',/^(127\.0\.0\.1|localhost):\d+$/)
assert.equal(process.env.PRIMARY_CHECKOUT_CALLABLE_EMULATOR,'127.0.0.1:8387')
const app=initializeApp({projectId},randomUUID()),db=getFirestore(app),auth=getAuth(app)
const scope={projectId,shopId,datasetId:randomUUID(),liveEpoch:randomUUID(),checkoutFence:0}
const shop=db.doc('shops/'+shopId)
async function actor(role,permissions=[]){
  const email=randomUUID()+'@example.test',password='synthetic-password-only'
  const {uid}=await auth.createUser({email,password})
  await shop.collection('members').doc(uid).set({active:true,role,permissions})
  const r=await fetch('http://'+process.env.FIREBASE_AUTH_EMULATOR_HOST+'/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=fake',
    {method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({email,password,returnSecureToken:true})})
  assert.equal(r.status,200)
  return {uid,token:(await r.json()).idToken}
}
async function call(action,actor,data,family='primaryCheckout'){
  const r=await fetch('http://'+process.env.PRIMARY_CHECKOUT_CALLABLE_EMULATOR+'/'+projectId+'/asia-south2/'+family+action,{
    method:'POST',headers:{'Content-Type':'application/json',...(actor?{Authorization:'Bearer '+actor.token}:{})},body:JSON.stringify({data})
  })
  return {status:r.status,payload:await r.json()}
}
test('real callable Auth: owner enrolls; admin selects preparation, activation and exactly-once ordered sale publication require correct installation proof',async()=>{
  const [owner,admin,staff]=await Promise.all([actor('owner'),actor('admin'),actor('staff')])
  await shop.collection('sync').doc('live').set({schemaVersion:2,minimumClientProtocol:2,datasetId:scope.datasetId,epoch:scope.liveEpoch,state:'active'})
  const first=generateKeyPairSync('ec',{namedCurve:'prime256v1'}),second=generateKeyPairSync('ec',{namedCurve:'prime256v1'})
  const publicKeySpki=first.publicKey.export({type:'spki',format:'der'}).toString('base64url')
  const wakeRef=shop.collection('primaryCheckoutSignals').doc('current')
  const initial=await call('AuthorityStatus',staff,{scope})
  assert.equal((await wakeRef.get()).exists,false)
  assert.equal(initial.status,200);assert.equal(initial.payload.result.state,'unconfigured')
  const unauthenticated=await call('BeginEnrollment',null,{scope,publicKeySpki})
  assert.ok([401,403].includes(unauthenticated.status))
  assert.equal((await call('BeginEnrollment',staff,{scope,publicKeySpki})).status,403)
  await shop.collection('members').doc(staff.uid).update({permissions:['receiveStock']})
  const stockOnlyKey=generateKeyPairSync('ec',{namedCurve:'prime256v1'})
  const stockOnlyBegin=await call('BeginEnrollment',staff,{scope,publicKeySpki:stockOnlyKey.publicKey.export({type:'spki',format:'der'}).toString('base64url')})
  assert.equal(stockOnlyBegin.status,200)
  const stockOnlyChallenge=stockOnlyBegin.payload.result
  const stockOnlyFinish=await call('FinishEnrollment',staff,{scope,challengeId:stockOnlyChallenge.challengeId,
    signature:sign('sha256',enrollmentProofBytes(stockOnlyChallenge),stockOnlyKey.privateKey).toString('base64url')})
  assert.equal(stockOnlyFinish.status,200)
  assert.equal((await call('PrepareAuthority',admin,{scope,installationId:stockOnlyChallenge.installationId})).status,403)
  assert.equal((await call('AuthorityStatus',staff,{scope})).payload.result.state,'unconfigured')

  assert.equal((await call('BeginEnrollment',owner,{scope,publicKeySpki,actorUid:admin.uid})).status,400)
  const begun=await call('BeginEnrollment',owner,{scope,publicKeySpki})
  assert.equal(begun.status,200)
  const challenge=begun.payload.result
  assert.equal(challenge.actorUid,owner.uid)
  const finish=key=>({scope,challengeId:challenge.challengeId,signature:sign('sha256',enrollmentProofBytes(challenge),key).toString('base64url')})
  assert.equal((await call('FinishEnrollment',owner,finish(second.privateKey))).status,403)
  assert.equal((await call('FinishEnrollment',admin,finish(first.privateKey))).status,403)
  const enrolled=await call('FinishEnrollment',owner,finish(first.privateKey))
  assert.equal(enrolled.status,200);assert.deepEqual(enrolled.payload.result,{installationId:challenge.installationId})
  assert.equal((await call('PrepareAuthority',owner,{scope,installationId:challenge.installationId})).status,403)
  const legacy=shop.collection('stockBalances').doc(randomUUID())
  await legacy.set({onHand:1})
  assert.equal((await call('PrepareAuthority',admin,{scope,installationId:challenge.installationId})).status,400)
  assert.equal((await shop.collection('checkoutAuthority').doc('current').get()).exists,false)
  const primaryRequest=()=>({requestId:randomUUID(),type:'PRIMARY_DEVICE_SELECTION',policyVersion:1,scope,
    target:{installationId:challenge.installationId,deviceLabel:'Synthetic counter',prior:{state:'unconfigured',authorityEpoch:null,installationId:null}},reason:'Counter setup'})
  const signedApproval=request=>({request,signature:sign('sha256',approvalCreateProofBytes(request,owner.uid),first.privateKey).toString('base64url')})
  const review=request=>({requestId:request.requestId,expectedRevision:1,decision:'APPROVED',reason:''})
  const blockedRequest=primaryRequest()
  assert.equal((await call('Create',owner,signedApproval(blockedRequest),'approvalHub')).status,200)
  const blocked=await call('Decision',admin,review(blockedRequest),'approvalHub')
  assert.equal(blocked.status,200)
  assert.deepEqual(blocked.payload.result.effect,{state:'BLOCKED',reason:'authority-baseline-not-empty'})
  assert.equal((await shop.collection('checkoutAuthority').doc('current').get()).exists,false)
  await legacy.delete()
  const approval=primaryRequest()
  const submittedApproval=await call('Create',owner,signedApproval(approval),'approvalHub')
  assert.equal(submittedApproval.status,200);assert.equal(submittedApproval.payload.result.status,'PENDING')
  assert.equal((await call('Decision',owner,review(approval),'approvalHub')).status,403)
  assert.equal((await call('List',admin,{mode:'review',after:null,limit:10},'approvalHub')).payload.result.items.some(item=>item.requestId===approval.requestId),true)
  const approved=await call('Decision',admin,review(approval),'approvalHub')
  assert.equal(approved.status,200)
  assert.deepEqual(approved.payload.result.effect,{state:'COMPLETED',result:{kind:'PRIMARY_SELECTED',state:'preparing',authorityEpoch:1}})
  assert.deepEqual((await call('Decision',admin,review(approval),'approvalHub')).payload.result,approved.payload.result)
  assert.equal((await call('Detail',owner,{requestId:approval.requestId},'approvalHub')).payload.result.status,'APPROVED')
  // Existing direct Admin selection remains an idempotent read of the same preparation.
  const prepared=await call('PrepareAuthority',admin,{scope,installationId:challenge.installationId})
  assert.equal(prepared.status,200);assert.equal(prepared.payload.result.state,'preparing')
  assert.equal(prepared.payload.result.primaryInstallationId,challenge.installationId)
  assert.equal('publicKeySpki' in prepared.payload.result,false)
  const read=await call('AuthorityStatus',owner,{scope})
  assert.deepEqual(read.payload.result,prepared.payload.result)
  assert.equal((await shop.collection('stockBalances').get()).size,0)
  assert.equal((await shop.collection('sales').get()).size,0)
  const activation=await call('BeginActivation',owner,{scope})
  assert.equal(activation.status,200)
  const proof=key=>({scope,challengeId:activation.payload.result.challengeId,
    signature:sign('sha256',activationProofBytes(activation.payload.result),key).toString('base64url')})
  assert.equal((await call('FinishActivation',owner,proof(second.privateKey))).status,403)
  assert.equal((await call('FinishActivation',admin,proof(first.privateKey))).status,403)
  const product=shop.collection('liveGenerations').doc(scope.liveEpoch).collection('publicHeads').doc('products-'+randomUUID())
  await product.set({deleted:true})
  assert.equal((await call('FinishActivation',owner,proof(first.privateKey))).status,400)
  assert.equal((await product.get()).exists,true)
  assert.equal((await call('AuthorityStatus',owner,{scope})).payload.result.state,'preparing')
  await product.delete()
  const active=await call('FinishActivation',owner,proof(first.privateKey))
  assert.equal(active.status,200)
  assert.equal(active.payload.result.state,'active')
  assert.equal(active.payload.result.lastConfirmedSequence,0)
  assert.deepEqual((await call('FinishActivation',owner,proof(first.privateKey))).payload.result,active.payload.result)
  assert.equal((await call('BeginActivation',owner,{scope})).status,400)
  // Stock and accepted product are seeded explicitly by the local test only;
  // the real primary opening/arrival writer is a subsequent phase.
  const productId=randomUUID(),stock=shop.collection('stockBalances').doc(productId),deviceId=randomUUID()
  const sku='BP-'+productId.toUpperCase(),saleId=randomUUID()
  await stock.set({schemaVersion:1,datasetId:scope.datasetId,liveEpoch:scope.liveEpoch,authorityEpoch:1,
    onHand:'10',revision:0,operationId:randomUUID()})
  const seedHeads=shop.collection('liveGenerations').doc(scope.liveEpoch).collection('publicHeads')
  const seedCategoryId=randomUUID(),seedCategory='categories-'+seedCategoryId,seedProduct='products-'+productId
  await seedHeads.doc(seedCategory).set({recordKey:seedCategory,deleted:false,fields:{name:'Seed category',position:'0'},stamps:{},dependencies:[]})
  await seedHeads.doc(seedProduct).set({recordKey:seedProduct,deleted:false,fields:{title:'Seed part',description:'',sku,
    priceRupees:'25',threshold:null,archived:false,categoryAttributes:{categoryId:seedCategoryId,attributes:{}}},
    stamps:{},dependencies:[seedCategory]})
  const sale={schemaVersion:1,kind:'sale',cashierUid:owner.uid,saleId,cartId:saleId,cartNumber:'1',customer:'Synthetic',
    recordedAt:'12345',totalRupees:'50',cashRupees:'100',changeRupees:'50',originDeviceId:deviceId,originLabel:'Counter',
    deviceId,lines:[{productId,sku,title:'Part',category:'Synthetic',description:'',fitment:'',
      quantity:'2',quotedPriceRupees:'25',previousBalance:'10',resultingBalance:'8',movement:'-2'}]}
  const makeSale=(body=sale,sequence=1,key=first.privateKey)=>{
    const payload=JSON.stringify(body),envelope={purpose:'publish-stock',scope,authorityEpoch:1,
      installationId:challenge.installationId,actorUid:owner.uid,operationId:body.saleId,sequence,
      payloadSha256:createHash('sha256').update(payload).digest('hex')}
    return {envelope,payload,signature:sign('sha256',authorityProofBytes(envelope),key).toString('base64url')}
  }
  assert.equal((await call('PublishSale',owner,makeSale(sale,2))).status,400)
  assert.equal((await call('PublishSale',owner,makeSale(sale,1,second.privateKey))).status,403)
  const request=makeSale()
  const [one,two]=await Promise.all([call('PublishSale',owner,request),call('PublishSale',owner,request)])
  assert.equal(one.status,200);assert.equal(two.status,200)
  assert.deepEqual(one.payload.result,two.payload.result)
  assert.equal((await stock.get()).data().onHand,'8')
  assert.equal((await shop.collection('sales').doc(saleId).get()).data().payloadJson,request.payload)
  assert.equal((await shop.collection('primaryStockCommits').get()).size,1)
  assert.equal((await call('AuthorityStatus',owner,{scope})).payload.result.lastConfirmedSequence,1)
  assert.equal((await call('PublishSale',owner,makeSale({...sale,customer:'changed'}))).status,400)
  assert.equal((await stock.get()).data().onHand,'8')
  // A competing signed operation for the same sequence cannot both consume stock.
  const nextSale=()=>{const id=randomUUID();return {...sale,saleId:id,cartId:id,
    lines:[{...sale.lines[0],previousBalance:'8',resultingBalance:'6'}]}}
  const competitors=[makeSale(nextSale(),2),makeSale(nextSale(),2)]
  const results=await Promise.all(competitors.map(req=>call('PublishSale',owner,req)))
  assert.deepEqual(results.map(x=>x.status).sort(),[200,400])
  assert.equal((await stock.get()).data().onHand,'6')
  assert.equal((await shop.collection('primaryStockCommits').get()).size,2)
  assert.equal((await call('AuthorityStatus',owner,{scope})).payload.result.lastConfirmedSequence,2)
  assert.deepEqual((await call('PublishSale',owner,request)).payload.result,one.payload.result)
  assert.equal((await stock.get()).data().onHand,'6')
  const makeMovement=(body,sequence)=>{
    const payload=JSON.stringify(body),envelope={purpose:'publish-stock',scope,authorityEpoch:1,
      installationId:challenge.installationId,actorUid:owner.uid,operationId:body.operationId,sequence,
      payloadSha256:createHash('sha256').update(payload).digest('hex')}
    return {envelope,payload,signature:sign('sha256',authorityProofBytes(envelope),first.privateKey).toString('base64url')}
  }
  const arrival={schemaVersion:1,kind:'arrival',actorUid:owner.uid,operationId:randomUUID(),productId,
    quantity:'3',before:'6',after:'9',recordedAt:'12346'}
  const arrivalRequest=makeMovement(arrival,3)
  assert.equal((await call('PublishMovement',owner,arrivalRequest)).status,403)
  await shop.collection('members').doc(owner.uid).update({permissions:['receiveStock','correctStock']})
  assert.equal((await call('PublishMovement',owner,makeMovement({...arrival,unitCostRupees:'20'},3))).status,403)
  const [a1,a2]=await Promise.all([call('PublishMovement',owner,arrivalRequest),call('PublishMovement',owner,arrivalRequest)])
  assert.equal(a1.status,200);assert.equal(a2.status,200);assert.deepEqual(a1.payload.result,a2.payload.result)
  assert.equal((await stock.get()).data().onHand,'9')
  const correction={schemaVersion:1,kind:'correction',actorUid:owner.uid,operationId:randomUUID(),productId,
    quantity:'1',before:'9',after:'8',correctionKind:'Damage',reason:'Synthetic damage',recordedAt:'12347'}
  const corrected=await call('PublishMovement',owner,makeMovement(correction,4))
  assert.equal(corrected.status,200)
  assert.equal((await stock.get()).data().onHand,'8')
  assert.equal((await shop.collection('primaryStockCommits').get()).size,4)
  assert.equal((await shop.collection('stockOperations').get()).size,2)
  assert.equal((await call('AuthorityStatus',owner,{scope})).payload.result.lastConfirmedSequence,4)
  // Signed catalog opening and lifecycle share the same sequence, never
  // the old independent product opening writer.
  const generation=shop.collection('liveGenerations').doc(scope.liveEpoch)
  const newProduct=randomUUID(),categoryId=randomUUID(),category='categories-'+categoryId,
    productKey='products-'+newProduct,now=Date.now()-10000
  const openingRequest={schemaVersion:2,datasetId:scope.datasetId,epoch:scope.liveEpoch,operationId:randomUUID(),
    actorUid:owner.uid,deviceId,kind:'create-product',editedAtMillis:String(now),counter:'0',
    changes:[{audience:'public',recordKey:productKey,fields:{title:'Synthetic opening',sku:'BP-'+newProduct.toUpperCase(),
      description:'',priceRupees:'25',threshold:null,archived:false,categoryAttributes:{categoryId,attributes:{}},
      openingStock:{quantity:'10',recordedAtMillis:String(now)}},dependencies:[category]}]}
  const makeCatalog=(catalog,sequence)=>{
    const payload=JSON.stringify({schemaVersion:1,kind:'catalog-stock',actorUid:owner.uid,operationId:catalog.operationId,catalog})
    const envelope={purpose:'publish-stock',scope,authorityEpoch:1,installationId:challenge.installationId,
      actorUid:owner.uid,operationId:catalog.operationId,sequence,
      payloadSha256:createHash('sha256').update(payload).digest('hex')}
    return {envelope,payload,signature:sign('sha256',authorityProofBytes(envelope),first.privateKey).toString('base64url')}
  }
  await shop.collection('members').doc(owner.uid).update({permissions:['receiveStock','correctStock','editProducts']})
  const openingSigned=makeCatalog(openingRequest,5)
  const missing=await call('PublishCatalog',owner,openingSigned)
  assert.equal(missing.status,400);assert.equal(missing.payload.error.message,'authority-catalog-waiting')
  assert.equal((await generation.collection('results').doc(openingRequest.operationId).get()).exists,false)
  const stamp={editedAtMillis:'1000',counter:'0',actorId:owner.uid,operationId:randomUUID()}
  await generation.collection('publicHeads').doc(category).set({recordKey:category,
    fields:{name:'Synthetic category',position:'0'},stamps:{name:stamp,position:stamp},deleted:false,dependencies:[]})
  const [opened,openedAgain]=await Promise.all([call('PublishCatalog',owner,openingSigned),call('PublishCatalog',owner,openingSigned)])
  assert.equal(opened.status,200);assert.deepEqual(opened.payload.result,openedAgain.payload.result)
  const newStock=shop.collection('stockBalances').doc(newProduct)
  assert.equal((await newStock.get()).data().onHand,'10')
  assert.equal((await generation.collection('publicHeads').doc(productKey).get()).data().fields.title,'Synthetic opening')
  const lifecycle=(kind,counter,fields={})=>({...openingRequest,operationId:randomUUID(),kind,counter:String(counter),
    changes:[{audience:'public',recordKey:productKey,fields,dependencies:[]}]})
  assert.equal((await call('PublishCatalog',owner,makeCatalog(lifecycle('edit',1,{archived:true}),6))).status,400)
  const remove=lifecycle('delete',2)
  assert.equal((await call('PublishCatalog',owner,makeCatalog(remove,6))).status,200)
  assert.equal((await generation.collection('publicHeads').doc(productKey).get()).data().deleted,true)
  assert.equal((await newStock.get()).data().onHand,'10')
  const restore=lifecycle('restore',3)
  assert.equal((await call('PublishCatalog',owner,makeCatalog(restore,7))).status,403)
  await shop.collection('members').doc(owner.uid).update({role:'admin'})
  assert.equal((await call('PublishCatalog',owner,makeCatalog(restore,7))).status,200)
  assert.equal((await generation.collection('publicHeads').doc(productKey).get()).data().deleted,false)
  assert.equal((await newStock.get()).data().onHand,'10')
  const count={...correction,operationId:randomUUID(),productId:newProduct,correctionKind:'PhysicalCount',
    quantity:'0',before:'10',after:'0',reason:'Synthetic count'}
  assert.equal((await call('PublishMovement',owner,makeMovement(count,8))).status,200)
  assert.equal((await call('PublishCatalog',owner,makeCatalog(lifecycle('edit',4,{archived:true}),9))).status,200)
  assert.equal((await generation.collection('publicHeads').doc(productKey).get()).data().fields.archived,true)
  assert.equal((await newStock.get()).data().onHand,'0')
  assert.equal((await shop.collection('sync').doc('live').get()).data().checkoutFence??0,0)
  assert.equal((await call('AuthorityStatus',owner,{scope})).payload.result.lastConfirmedSequence,9)
  assert.deepEqual((await call('PublishCatalog',owner,openingSigned)).payload.result,opened.payload.result)
  assert.equal((await newStock.get()).data().onHand,'0')
  // Real distinct secondary keys, including another installation on the
  // exact same Auth UID, must never claim or mutate stock independently.
  await shop.collection('members').doc(staff.uid).update({permissions:['checkout']})
  const staffKey=generateKeyPairSync('ec',{namedCurve:'prime256v1'})
  async function enrollSecondary(actor,key){
    const begin=await call('BeginEnrollment',actor,{scope,publicKeySpki:key.publicKey.export({type:'spki',format:'der'}).toString('base64url')})
    assert.equal(begin.status,200)
    const c=begin.payload.result
    const end=await call('FinishEnrollment',actor,{scope,challengeId:c.challengeId,
      signature:sign('sha256',enrollmentProofBytes(c),key.privateKey).toString('base64url')})
    assert.equal(end.status,200)
    return end.payload.result.installationId
  }
  const staffInstall=await enrollSecondary(staff,staffKey),sameUidInstall=await enrollSecondary(owner,second)
  const cartId=randomUUID(),requestId=randomUUID(),cart={schemaVersion:1,cartId,cartNumber:'22',editVersion:'5',
    originDeviceId:randomUUID(),originLabel:'Secondary phone',customer:'Synthetic',customerPhone:'',customerAddress:'',
    cashRupees:'100',lines:[{productId,quantity:'2',quotedPriceRupees:'25'}]}
  const command=(action,actor,key,install,id=requestId,body=action==='submit'?JSON.stringify(cart):'')=>{
    const envelope={action,scope,authorityEpoch:1,installationId:install,actorUid:actor.uid,requestId:id,
      payloadSha256:createHash('sha256').update(body).digest('hex')}
    return {envelope,payload:body,signature:sign('sha256',secondaryRequestProofBytes(envelope),key.privateKey).toString('base64url')}
  }
  const secondaryCall=(action,id,body)=>call('SecondaryRequest',staff,command(action,staff,staffKey,staffInstall,id,body))
  const primaryCall=(action,id,body)=>call('SecondaryRequest',owner,command(action,owner,first,challenge.installationId,id,body))
  const beforeSubmit=(await wakeRef.get()).data()
  assert.deepEqual(Object.keys(beforeSubmit).sort(),['authorityEpoch','checkoutFence','datasetId','liveEpoch','schemaVersion','token'])
  assert.equal(beforeSubmit.datasetId,scope.datasetId)
  const submitted=await secondaryCall('submit')
  assert.equal(submitted.status,200);assert.equal(submitted.payload.result.state,'pending')
  const afterSubmit=(await wakeRef.get()).data()
  assert.notEqual(afterSubmit.token,beforeSubmit.token)
  assert.deepEqual((await secondaryCall('submit')).payload.result,submitted.payload.result)
  assert.deepEqual((await wakeRef.get()).data(),afterSubmit)
  assert.equal((await call('SecondaryRequest',owner,command('claim',owner,second,sameUidInstall))).status,403)
  assert.equal((await call('SecondaryRequest',owner,command('status',owner,second,sameUidInstall))).status,403)
  assert.equal((await primaryCall('list',randomUUID())).payload.result.requests.length,1)
  const [claim,cancel]=await Promise.all([primaryCall('claim'),secondaryCall('cancel')])
  assert.equal([claim.status,cancel.status].filter(status=>status===200).length,1)
  const status=await secondaryCall('status')
  if(status.payload.result.state==='claimed'){
    assert.equal((await secondaryCall('cancel')).status,400)
    assert.equal((await primaryCall('reject',requestId,'insufficient-stock')).status,200)
  }else assert.equal(status.payload.result.state,'cancelled')
  const retriedId=randomUUID()
  assert.equal((await secondaryCall('submit',retriedId)).status,200)
  assert.equal((await primaryCall('claim',retriedId)).payload.result.state,'claimed')
  assert.equal((await primaryCall('claim',retriedId)).payload.result.payload,JSON.stringify(cart))
  assert.equal((await primaryCall('reject',retriedId,'insufficient-stock')).payload.result.state,'rejected')
  assert.deepEqual((await primaryCall('list',randomUUID())).payload.result.requests,[])
  assert.equal((await shop.collection('stockBalances').doc(productId).get()).data().onHand,'8')
  assert.equal((await call('AuthorityStatus',owner,{scope})).payload.result.lastConfirmedSequence,9)
  const revokedId=randomUUID()
  assert.equal((await secondaryCall('submit',revokedId)).status,200)
  await shop.collection('members').doc(staff.uid).update({permissions:[]})
  const refused=await primaryCall('claim',revokedId)
  assert.equal(refused.status,200)
  assert.equal(refused.payload.result.rejectionReason,'permission-denied')
  assert.equal(refused.payload.result.payload,undefined)
  assert.deepEqual((await primaryCall('list',randomUUID())).payload.result.requests,[])
  await shop.collection('members').doc(staff.uid).update({permissions:['checkout']})
  assert.equal((await secondaryCall('status',revokedId)).payload.result.state,'rejected')
  const finalRequestId=randomUUID()
  const finalRequest=await secondaryCall('submit',finalRequestId)
  assert.equal(finalRequest.status,200)
  assert.equal((await primaryCall('claim',finalRequestId)).status,200)
  const mediated={...sale,cashierUid:staff.uid,saleId:cartId,cartId,cartNumber:cart.cartNumber,
    customer:cart.customer,customerPhone:cart.customerPhone,originDeviceId:cart.originDeviceId,originLabel:cart.originLabel,
    secondaryRequest:{requestId:finalRequestId,payloadSha256:finalRequest.payload.result.payloadSha256},
    lines:[{...sale.lines[0],previousBalance:'8',resultingBalance:'6'}]}
  const signedMediated=makeSale(mediated,10)
  assert.equal((await call('PublishSale',owner,makeSale({...mediated,customer:'Changed'},10))).status,403)
  await shop.collection('members').doc(staff.uid).update({active:false})
  assert.equal((await call('PublishSale',owner,signedMediated)).status,403)
  await shop.collection('members').doc(staff.uid).update({active:true})
  const beforeSale=(await wakeRef.get()).data()
  const [med1,med2]=await Promise.all([call('PublishSale',owner,signedMediated),call('PublishSale',owner,signedMediated)])
  assert.equal(med1.status,200);assert.equal(med2.status,200);assert.deepEqual(med1.payload.result,med2.payload.result)
  const afterSale=(await wakeRef.get()).data()
  assert.notEqual(afterSale.token,beforeSale.token)
  assert.equal((await call('PublishSale',owner,signedMediated)).status,200)
  assert.deepEqual((await wakeRef.get()).data(),afterSale)
  assert.equal((await stock.get()).data().onHand,'6')
  const receipt=(await shop.collection('sales').doc(cartId).get()).data()
  assert.equal(receipt.actorUid,staff.uid);assert.equal(receipt.executorUid,owner.uid)
  assert.equal((await shop.collection('primaryCartTerminals').doc(cartId).get()).data().requestId,finalRequestId)
  const recovered=await secondaryCall('status',finalRequestId)
  assert.equal(recovered.payload.result.state,'confirmed')
  assert.equal(recovered.payload.result.receipt.payload,signedMediated.payload)
  assert.equal(recovered.payload.result.receipt.payloadSha256,signedMediated.envelope.payloadSha256)
  assert.equal((await secondaryCall('cancel',finalRequestId)).status,400)
  const lateId=randomUUID(),late=await secondaryCall('submit',lateId)
  assert.equal(late.status,200)
  assert.equal(late.payload.result.rejectionReason,'cart-already-sold')
  const lateStatus=await secondaryCall('status',lateId)
  assert.equal(lateStatus.payload.result.receipt,undefined)
  assert.equal(lateStatus.payload.result.terminal.saleId,cartId)
  assert.deepEqual((await primaryCall('list',randomUUID())).payload.result.requests,[])
  assert.equal((await call('AuthorityStatus',owner,{scope})).payload.result.lastConfirmedSequence,10)
  const raceCartId=randomUUID(),raceRequestId=randomUUID()
  const raceCart={...cart,cartId:raceCartId,cartNumber:'23'}
  assert.equal((await secondaryCall('submit',raceRequestId,JSON.stringify(raceCart))).status,200)
  assert.equal((await primaryCall('claim',raceRequestId)).status,200)
  assert.equal((await primaryCall('reject',raceRequestId,'cart-already-sold')).status,400)
  const direct={...sale,cashierUid:owner.uid,saleId:raceCartId,cartId:raceCartId,cartNumber:raceCart.cartNumber,
    originDeviceId:raceCart.originDeviceId,originLabel:raceCart.originLabel,customer:raceCart.customer,
    lines:[{...sale.lines[0],previousBalance:'6',resultingBalance:'4'}]}
  const signedDirect=makeSale(direct,11)
  assert.equal((await call('PublishSale',owner,signedDirect)).status,200)
  const terminal=await secondaryCall('status',raceRequestId)
  assert.equal(terminal.status,200)
  assert.equal(terminal.payload.result.rejectionReason,'cart-already-sold')
  assert.equal(terminal.payload.result.receipt,undefined)
  assert.deepEqual(terminal.payload.result.terminal,{saleId:raceCartId,sequence:11,payloadSha256:signedDirect.envelope.payloadSha256})
  assert.equal((await stock.get()).data().onHand,'4')
  await shop.collection('members').doc(staff.uid).update({permissions:[]})
  let cursor=0
  const sequences=[]
  while(cursor<11){
    const page=await call('ProjectionPage',staff,{scope,authorityEpoch:1,afterSequence:cursor,limit:2})
    assert.equal(page.status,200)
    const result=page.payload.result
    assert.equal(result.afterSequence,cursor)
    assert.equal(result.lastConfirmedSequence,11)
    assert.ok(result.nextSequence>cursor&&result.nextSequence<=cursor+2)
    for(const entry of result.entries){
      assert.deepEqual(Object.keys(entry).sort(),['operationId','productIds','sequence'])
      sequences.push(entry.sequence)
    }
    assert.ok(result.stockHeads.length<=200)
    const current=result.stockHeads.find(h=>h.productId===productId)
    if(current)assert.equal(current.onHand,'4')
    cursor=result.nextSequence
  }
  assert.deepEqual(sequences,Array.from({length:11},(_,i)=>i+1))
  assert.deepEqual((await call('ProjectionPage',staff,{scope,authorityEpoch:1,afterSequence:11,limit:2})).payload.result.entries,[])
  // Fresh follower stock snapshot pages by stable product ID, not the 11
  // historical movements. Capture fixed sequence 11, then switch to feed.
  let snapshotSequence=null,afterProductId=null,done=false
  const snapshotIds=[]
  while(!done){
    const page=await call('StockSnapshotPage',staff,{scope,authorityEpoch:1,snapshotSequence,afterProductId,limit:1})
    assert.equal(page.status,200)
    const result=page.payload.result
    assert.equal(result.snapshotSequence,11)
    assert.equal(result.afterProductId,afterProductId)
    assert.ok(result.stockHeads.length<=1)
    for(const head of result.stockHeads){
      snapshotIds.push(head.productId)
      if(head.productId===productId)assert.equal(head.onHand,'4')
    }
    snapshotSequence=result.snapshotSequence;afterProductId=result.nextProductId;done=result.done
  }
  assert.deepEqual(snapshotIds,(await shop.collection('stockBalances').get()).docs.map(doc=>doc.id).sort())
  await shop.collection('members').doc(staff.uid).update({permissions:['checkout']})
  const history=await call('HistoryPage',staff,{scope,authorityEpoch:1,afterSequence:0,limit:20,audienceKey:null})
  assert.equal(history.status,200)
  const restricted=history.payload.result
  assert.deepEqual(restricted.entries.map(e=>e.sequence),Array.from({length:11},(_,i)=>i+1))
  assert.equal(restricted.entries[9].payload,signedMediated.payload)
  assert.deepEqual(restricted.entries[10],{sequence:11,authorityEpoch:1,kind:'hidden'})
  assert.equal(JSON.parse(restricted.entries[2].payload).actorUid,undefined)
  await shop.collection('members').doc(staff.uid).update({permissions:['checkout','']})
  const unchangedAudience=await call('HistoryPage',staff,{scope,authorityEpoch:1,afterSequence:11,limit:20,audienceKey:restricted.audienceKey})
  assert.equal(unchangedAudience.status,200)
  assert.deepEqual(unchangedAudience.payload.result.entries,[])
  await shop.collection('members').doc(staff.uid).update({permissions:['checkout','readSales']})
  assert.equal((await call('HistoryPage',staff,{scope,authorityEpoch:1,afterSequence:11,limit:20,audienceKey:restricted.audienceKey})).status,400)
  const full=await call('HistoryPage',staff,{scope,authorityEpoch:1,afterSequence:0,limit:20,audienceKey:null})
  assert.equal(full.status,200)
  assert.equal(full.payload.result.entries[10].payload,signedDirect.payload)
  // Inventory intents use a different proof domain and never mutate stock.
  await shop.collection('members').doc(staff.uid).update({permissions:['checkout','receiveStock','correctStock']})
  const stockRequest=randomUUID()
  const stockIntent=JSON.stringify({schemaVersion:1,kind:'arrival',operationId:stockRequest,productId,quantity:'3'})
  const stockCommand=(action,actor,key,installationId,id=stockRequest,payload=action==='submit'?stockIntent:'')=>{
    const envelope={action,scope,authorityEpoch:1,installationId,actorUid:actor.uid,requestId:id,
      payloadSha256:createHash('sha256').update(payload).digest('hex')}
    return {envelope,payload,signature:sign('sha256',secondaryStockRequestProofBytes(envelope),key.privateKey).toString('base64url')}
  }
  const stockSubmit=stockCommand('submit',staff,staffKey,staffInstall)
  const posted=await call('SecondaryStockRequest',staff,stockSubmit)
  assert.equal(posted.status,200);assert.equal(posted.payload.result.state,'pending')
  assert.deepEqual((await call('SecondaryStockRequest',staff,stockSubmit)).payload.result,posted.payload.result)
  assert.equal((await call('SecondaryStockRequest',staff,stockCommand('claim',staff,staffKey,staffInstall))).status,403)
  const listedStock=await call('SecondaryStockRequest',owner,stockCommand('list',owner,first,challenge.installationId,randomUUID()))
  assert.equal(listedStock.status,200);assert.equal(listedStock.payload.result.requests[0].payload,undefined)
  const claimStock=await call('SecondaryStockRequest',owner,stockCommand('claim',owner,first,challenge.installationId))
  assert.equal(claimStock.status,200);assert.equal(claimStock.payload.result.payload,stockIntent)
  assert.equal((await call('SecondaryStockRequest',staff,stockCommand('cancel',staff,staffKey,staffInstall))).status,400)
  assert.equal((await call('SecondaryStockRequest',owner,stockCommand('reject',owner,first,challenge.installationId,stockRequest,'stock-changed'))).status,200)
  assert.equal((await stock.get()).data().onHand,'4')
  assert.equal((await call('AuthorityStatus',owner,{scope})).payload.result.lastConfirmedSequence,11)
  const medStockId=randomUUID(),medStockIntent=JSON.stringify({schemaVersion:1,kind:'arrival',operationId:medStockId,productId,quantity:'2'})
  const intentReply=await call('SecondaryStockRequest',staff,stockCommand('submit',staff,staffKey,staffInstall,medStockId,medStockIntent))
  assert.equal(intentReply.status,200)
  const medMovement={schemaVersion:1,kind:'arrival',actorUid:staff.uid,operationId:medStockId,productId,
    quantity:'2',before:'4',after:'6',recordedAt:'12349',secondaryRequest:{requestId:medStockId,payloadSha256:intentReply.payload.result.payloadSha256}}
  const signedStock=makeMovement(medMovement,12)
  assert.equal((await call('PublishMovement',owner,signedStock)).status,403)
  assert.equal((await call('SecondaryStockRequest',owner,stockCommand('claim',owner,first,challenge.installationId,medStockId))).status,200)
  const stockConfirmed=await call('PublishMovement',owner,signedStock)
  assert.equal(stockConfirmed.status,200)
  assert.deepEqual((await call('PublishMovement',owner,signedStock)).payload.result,stockConfirmed.payload.result)
  assert.equal((await stock.get()).data().onHand,'6')
  const mediatedStockRecord=(await shop.collection('stockOperations').doc(medStockId).get()).data()
  assert.equal(mediatedStockRecord.actorUid,staff.uid);assert.equal(mediatedStockRecord.executorUid,owner.uid)
  const confirmedStatus=await call('SecondaryStockRequest',staff,stockCommand('status',staff,staffKey,staffInstall,medStockId))
  assert.equal(confirmedStatus.status,200);assert.equal(confirmedStatus.payload.result.state,'confirmed')
  assert.deepEqual(confirmedStatus.payload.result.confirmation,{operationId:medStockId,sequence:12,payloadSha256:signedStock.envelope.payloadSha256})
  // A checkout-only selected Owner can drain all exact authorized stock
  // requests, without changing the Owner's direct stock permissions.
  await shop.collection('members').doc(owner.uid).update({role:'owner',permissions:[]})
  for(let i=1;i<=21;i++){
    const id=`00000000-0000-4000-8000-${String(i).padStart(12,'0')}`
    const intent=JSON.stringify({schemaVersion:1,kind:'correction',operationId:id,productId,quantity:'6',
      expectedBalance:'6',correctionKind:'PhysicalCount',reason:'Synthetic count'})
    assert.equal((await call('SecondaryStockRequest',staff,stockCommand('submit',staff,staffKey,staffInstall,id,intent))).status,200)
  }
  const eligible='ffffffff-ffff-4fff-8fff-ffffffffffff'
  const publicArrival=JSON.stringify({schemaVersion:1,kind:'arrival',operationId:eligible,productId,quantity:'1'})
  assert.equal((await call('SecondaryStockRequest',staff,stockCommand('submit',staff,staffKey,staffInstall,eligible,publicArrival))).status,200)
  const bounded=await call('SecondaryStockRequest',owner,stockCommand('list',owner,first,challenge.installationId,randomUUID()))
  assert.equal(bounded.status,200);assert.equal(bounded.payload.result.requests.length,20)
  assert.ok(bounded.payload.result.requests.every(row=>row.kind==='correction'&&row.payload===undefined))
  for(const row of bounded.payload.result.requests){
    assert.equal((await call('SecondaryStockRequest',owner,stockCommand('claim',owner,first,challenge.installationId,row.requestId))).status,200)
    assert.equal((await call('SecondaryStockRequest',owner,stockCommand('reject',owner,first,challenge.installationId,row.requestId,'stock-changed'))).status,200)
  }
  const nextPage=await call('SecondaryStockRequest',owner,stockCommand('list',owner,first,challenge.installationId,randomUUID()))
  assert.equal(nextPage.status,200);assert.equal(nextPage.payload.result.requests.length,2)
  assert.ok(nextPage.payload.result.requests.some(row=>row.requestId===eligible))
  assert.equal((await call('SecondaryStockRequest',owner,stockCommand('claim',owner,first,challenge.installationId,eligible))).status,200)
  assert.equal((await call('SecondaryStockRequest',owner,stockCommand('reject',owner,first,challenge.installationId,eligible,'stock-changed'))).status,200)
  assert.equal((await stock.get()).data().onHand,'6')
  assert.equal((await call('AuthorityStatus',owner,{scope})).payload.result.lastConfirmedSequence,12)
  // Admin's exact cost is withheld from the public primary execution, while
  // the confirmed private history retains it for the original authorized Admin.
  await shop.collection('members').doc(staff.uid).update({role:'admin',permissions:[]})
  const privateId=randomUUID(),costStamp={editedAtMillis:String(Date.now()),counter:'0'},
    privateIntent=JSON.stringify({schemaVersion:1,kind:'arrival',operationId:privateId,productId,quantity:'1',unitCostRupees:'0',costStamp})
  const privateSubmit=await call('SecondaryStockRequest',staff,stockCommand('submit',staff,staffKey,staffInstall,privateId,privateIntent))
  assert.equal(privateSubmit.status,200)
  const redacted=await call('SecondaryStockRequest',owner,stockCommand('claim',owner,first,challenge.installationId,privateId))
  assert.equal(redacted.status,200)
  assert.equal(JSON.parse(redacted.payload.result.payload).unitCostRupees,undefined)
  assert.equal(JSON.parse(redacted.payload.result.payload).costStamp,undefined)
  assert.equal(redacted.payload.result.executionPayloadSha256,createHash('sha256').update(redacted.payload.result.payload).digest('hex'))
  const privateMovement={schemaVersion:1,kind:'arrival',actorUid:staff.uid,operationId:privateId,productId,quantity:'1',
    before:'6',after:'7',recordedAt:'12350',secondaryRequest:{requestId:privateId,payloadSha256:privateSubmit.payload.result.payloadSha256,
      executionPayloadSha256:redacted.payload.result.executionPayloadSha256}}
  const signedPrivate=makeMovement(privateMovement,13)
  assert.equal((await call('PublishMovement',owner,signedPrivate)).status,200)
  assert.equal((await stock.get()).data().onHand,'7')
  const currentCost=(await shop.collection('liveGenerations').doc(scope.liveEpoch).collection('privateHeads').doc('productCosts-'+productId).get()).data()
  assert.equal(currentCost.fields.buyingPrice,'0')
  assert.deepEqual(currentCost.stamps.buyingPrice,{...costStamp,actorId:staff.uid,operationId:privateId})
  assert.equal((await call('PublishMovement',owner,signedPrivate)).status,200)
  assert.equal((await stock.get()).data().onHand,'7')
  for(const [actor,expected] of [[owner,undefined],[staff,'0']]){
    const result=await call('HistoryPage',actor,{scope,authorityEpoch:1,afterSequence:0,limit:20,audienceKey:null})
    assert.equal(result.status,200)
    assert.equal(JSON.parse(result.payload.result.entries.find(entry=>entry.sequence===13).payload).unitCostRupees,expected)
  }
  // Actual Owner with checkout only executes original Admin lifecycle requests.
  // Use the previously created accepted catalog product, not an incomplete seed.
  let lifecycleSequence=14
  for(const kind of ['delete','restore']){
    const id=randomUUID(),intent=JSON.stringify({schemaVersion:1,kind,operationId:id,productId:newProduct})
    const submitted=await call('SecondaryStockRequest',staff,stockCommand('submit',staff,staffKey,staffInstall,id,intent))
    assert.equal(submitted.status,200)
    const claimed=await call('SecondaryStockRequest',owner,stockCommand('claim',owner,first,challenge.installationId,id))
    assert.equal(claimed.status,200)
    assert.equal(claimed.payload.result.payload,intent)
    const catalog={schemaVersion:2,datasetId:scope.datasetId,epoch:scope.liveEpoch,operationId:id,actorUid:staff.uid,
      deviceId:challenge.installationId,kind,editedAtMillis:String(Date.now()),counter:String(lifecycleSequence),
      changes:[{audience:'public',recordKey:'products-'+newProduct,fields:{},dependencies:[]}]}
    const body={schemaVersion:1,kind:'catalog-stock',actorUid:staff.uid,operationId:id,catalog,
      secondaryRequest:{requestId:id,payloadSha256:submitted.payload.result.payloadSha256}}
    const signed=makeMovement(body,lifecycleSequence++)
    const result=await call('PublishCatalog',owner,signed)
    assert.equal(result.status,200)
    assert.equal((await generation.collection('publicHeads').doc(productKey).get()).data().deleted,kind==='delete')
    assert.equal((await newStock.get()).data().onHand,'0')
    assert.equal((await call('PublishCatalog',owner,signed)).status,200)
    const status=await call('SecondaryStockRequest',staff,stockCommand('status',staff,staffKey,staffInstall,id))
    assert.equal(status.status,200);assert.equal(status.payload.result.state,'confirmed')
    assert.equal(status.payload.result.confirmation.payloadSha256,signed.envelope.payloadSha256)
    const operation=(await shop.collection('stockOperations').doc(id).get()).data()
    assert.equal(operation.actorUid,staff.uid);assert.equal(operation.executorUid,owner.uid)
  }
  const delegatedId=randomUUID(),delegatedKey='products-'+delegatedId,openedAt=String(Date.now()),
    defId=randomUUID(),optionId=randomUUID()
  const delegatedCatalog={schemaVersion:2,datasetId:scope.datasetId,epoch:scope.liveEpoch,operationId:delegatedId,
    actorUid:staff.uid,deviceId:staffInstall,kind:'create-product',editedAtMillis:openedAt,counter:'0',
    changes:[{audience:'public',recordKey:delegatedKey,fields:{title:'Synthetic delegated opening',
      sku:'BP-'+delegatedId.toUpperCase(),description:'',priceRupees:'30',threshold:null,archived:false,
      categoryAttributes:{categoryId,attributes:{[defId]:{choices:[optionId]}}},openingStock:{quantity:'4',recordedAtMillis:openedAt}},
      dependencies:[category,'attributes-'+defId,'options-'+optionId]},
      {audience:'public',recordKey:'attributes-'+defId,
        fields:{owner:{categoryId,productId:delegatedId},name:'Variant',type:'SingleChoice',required:true,unit:'',retired:false},
        dependencies:[category,delegatedKey]},
      {audience:'public',recordKey:'options-'+optionId,fields:{definitionId:defId,name:'A',retired:false},dependencies:['attributes-'+defId]}]}
  // A bounded rich catalog must not be rejected by the old 12 KiB
  // stock-only callable transport cap.
  for(let i=0;i<4;i++){
    const field=randomUUID()
    delegatedCatalog.changes[0].fields.categoryAttributes.attributes[field]={text:'X'.repeat(3500)}
    delegatedCatalog.changes[0].dependencies.push('attributes-'+field)
    delegatedCatalog.changes.push({audience:'public',recordKey:'attributes-'+field,
      fields:{owner:{categoryId,productId:delegatedId},name:'Specification '+i,type:'Text',required:true,unit:'',retired:false},
      dependencies:[category,delegatedKey]})
  }
  const delegatedIntent=JSON.stringify({schemaVersion:1,kind:'opening',operationId:delegatedId,productId:delegatedId,
    catalog:delegatedCatalog,unitCostRupees:'17'})
  assert.ok(Buffer.byteLength(delegatedIntent,'utf8')>12000)
  const delegatedSubmit=await call('SecondaryStockRequest',staff,stockCommand('submit',staff,staffKey,staffInstall,delegatedId,delegatedIntent))
  assert.equal(delegatedSubmit.status,200)
  const delegatedClaim=await call('SecondaryStockRequest',owner,stockCommand('claim',owner,first,challenge.installationId,delegatedId))
  assert.equal(delegatedClaim.status,200)
  assert.equal(JSON.parse(delegatedClaim.payload.result.payload).unitCostRupees,undefined)
  const delegatedBody={schemaVersion:1,kind:'catalog-stock',actorUid:staff.uid,operationId:delegatedId,catalog:delegatedCatalog,
    secondaryRequest:{requestId:delegatedId,payloadSha256:delegatedSubmit.payload.result.payloadSha256,
      executionPayloadSha256:delegatedClaim.payload.result.executionPayloadSha256}}
  const delegatedSigned=makeMovement(delegatedBody,lifecycleSequence++)
  assert.equal((await call('PublishCatalog',owner,delegatedSigned)).status,200)
  assert.equal((await shop.collection('stockBalances').doc(delegatedId).get()).data().onHand,'4')
  assert.deepEqual((await generation.collection('publicHeads').doc(delegatedKey).get()).data().fields.categoryAttributes.attributes[defId],{choices:[optionId]})
  assert.equal((await generation.collection('privateHeads').doc('productCosts-'+delegatedId).get()).data().fields.buyingPrice,'17')
  assert.equal((await generation.collection('privateHeads').doc('openingCosts-'+delegatedId).get()).data().fields.buyingPrice,'17')
  assert.equal((await call('PublishCatalog',owner,delegatedSigned)).status,200)
  assert.equal((await call('SecondaryStockRequest',staff,stockCommand('status',staff,staffKey,staffInstall,delegatedId))).payload.result.state,'confirmed')
  await shop.collection('members').doc(staff.uid).update({active:false})
  assert.equal((await call('HistoryPage',staff,{scope,authorityEpoch:1,afterSequence:0,limit:20,audienceKey:null})).status,403)
  assert.equal((await call('ProjectionPage',staff,{scope,authorityEpoch:1,afterSequence:0,limit:2})).status,403)
  assert.equal((await call('StockSnapshotPage',staff,{scope,authorityEpoch:1,snapshotSequence:null,afterProductId:null,limit:1})).status,403)
  await shop.collection('members').doc(owner.uid).update({active:false})
  assert.equal((await call('AuthorityStatus',owner,{scope})).status,403)
  assert.equal((await call('PublishSale',owner,request)).status,403)
})
