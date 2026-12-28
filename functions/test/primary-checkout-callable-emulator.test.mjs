import test from 'node:test'
import assert from 'node:assert/strict'
import { randomUUID, generateKeyPairSync, sign, createHash } from 'node:crypto'
import { initializeApp } from 'firebase-admin/app'
import { getAuth } from 'firebase-admin/auth'
import { getFirestore } from 'firebase-admin/firestore'
import { enrollmentProofBytes, activationProofBytes, authorityProofBytes } from '../src/primary-checkout-authority.mjs'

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
async function call(action,actor,data){
  const r=await fetch('http://'+process.env.PRIMARY_CHECKOUT_CALLABLE_EMULATOR+'/'+projectId+'/asia-south2/primaryCheckout'+action,{
    method:'POST',headers:{'Content-Type':'application/json',...(actor?{Authorization:'Bearer '+actor.token}:{})},body:JSON.stringify({data})
  })
  return {status:r.status,payload:await r.json()}
}
test('real callable Auth: owner enrolls; admin selects preparation, activation and exactly-once ordered sale publication require correct installation proof',async()=>{
  const [owner,admin,staff]=await Promise.all([actor('owner'),actor('admin'),actor('staff')])
  await shop.collection('sync').doc('live').set({schemaVersion:2,minimumClientProtocol:2,datasetId:scope.datasetId,epoch:scope.liveEpoch,state:'active'})
  const first=generateKeyPairSync('ec',{namedCurve:'prime256v1'}),second=generateKeyPairSync('ec',{namedCurve:'prime256v1'})
  const publicKeySpki=first.publicKey.export({type:'spki',format:'der'}).toString('base64url')
  const initial=await call('AuthorityStatus',staff,{scope})
  assert.equal(initial.status,200);assert.equal(initial.payload.result.state,'unconfigured')
  const unauthenticated=await call('BeginEnrollment',null,{scope,publicKeySpki})
  assert.ok([401,403].includes(unauthenticated.status))
  assert.equal((await call('BeginEnrollment',staff,{scope,publicKeySpki})).status,403)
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
  await legacy.delete()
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
  await shop.collection('liveGenerations').doc(scope.liveEpoch).collection('publicHeads').doc('products-'+productId)
    .set({deleted:false,fields:{sku,archived:false}})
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
  await shop.collection('members').doc(owner.uid).update({active:false})
  assert.equal((await call('AuthorityStatus',owner,{scope})).status,403)
  assert.equal((await call('PublishSale',owner,request)).status,403)
})
