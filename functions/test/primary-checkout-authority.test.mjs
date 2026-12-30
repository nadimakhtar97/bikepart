import test from 'node:test'
import assert from 'node:assert/strict'
import { createHash, generateKeyPairSync, randomUUID, sign } from 'node:crypto'
import {
  readDeviceKey, authorityProofBytes, verifyAuthorityProof,
  requireAuthorityScope, requireCheckoutMember, authorizePrimaryPublication, beginPrimaryEnrollment, finishPrimaryEnrollment, preparePrimaryAuthority, enrollmentProofBytes,
} from '../src/primary-checkout-authority.mjs'
import * as authority from '../src/primary-checkout-authority.mjs'
import { memoryStore } from './memory-store.mjs'

function fixture() {
  const keys=generateKeyPairSync('ec',{namedCurve:'prime256v1'})
  const other=generateKeyPairSync('ec',{namedCurve:'prime256v1'})
  const key=keys.publicKey.export({type:'spki',format:'der'}).toString('base64url')
  const scope={projectId:'demo-bikepart-permissions',shopId:'synthetic-shop',datasetId:randomUUID(),liveEpoch:randomUUID(),checkoutFence:7}
  const authorityEpoch=3
  const device=readDeviceKey(key)
  const envelope={purpose:'publish-stock',scope,authorityEpoch,installationId:device.installationId,actorUid:'owner',operationId:randomUUID(),sequence:1,payloadSha256:'a'.repeat(64)}
  const proof=sign('sha256',authorityProofBytes(envelope),keys.privateKey).toString('base64url')
  return {keys,other,key,scope,authorityEpoch,device,envelope,proof}
}

test('P-256 SPKI proves possession rather than trusting a public device code',()=>{
  const f=fixture()
  assert.match(f.device.installationId,/^[a-f0-9]{64}$/)
  assert.equal(verifyAuthorityProof(f.key,f.envelope,f.proof),true)
  const otherProof=sign('sha256',authorityProofBytes(f.envelope),f.other.privateKey).toString('base64url')
  assert.equal(verifyAuthorityProof(f.key,f.envelope,otherProof),false)
  assert.equal(verifyAuthorityProof(f.other.publicKey.export({type:'spki',format:'der'}).toString('base64url'),f.envelope,f.proof),false)
})

test('proof binds project, shop, dataset, live fence, authority epoch, original operation and payload',()=>{
  const f=fixture()
  const changed=[
    {...f.envelope,scope:{...f.scope,projectId:'other-project'}},
    {...f.envelope,scope:{...f.scope,shopId:'other-shop'}},
    {...f.envelope,scope:{...f.scope,datasetId:randomUUID()}},
    {...f.envelope,scope:{...f.scope,liveEpoch:randomUUID()}},
    {...f.envelope,scope:{...f.scope,checkoutFence:8}},
    {...f.envelope,authorityEpoch:4},
    {...f.envelope,operationId:randomUUID()},
    {...f.envelope,actorUid:'someone-else'},
    {...f.envelope,sequence:2},
    {...f.envelope,payloadSha256:'b'.repeat(64)},
  ]
  for(const envelope of changed) assert.equal(verifyAuthorityProof(f.key,envelope,f.proof),false)
})

test('malformed or unsupported keys and noncanonical proof envelope fail closed',()=>{
  const f=fixture()
  assert.throws(()=>readDeviceKey('not-a-der-key'))
  const rsa=generateKeyPairSync('rsa',{modulusLength:2048}).publicKey
  assert.throws(()=>readDeviceKey(rsa.export({type:'spki',format:'der'}).toString('base64url')))
  const p384=generateKeyPairSync('ec',{namedCurve:'secp384r1'}).publicKey
  assert.throws(()=>readDeviceKey(p384.export({type:'spki',format:'der'}).toString('base64url')))
  assert.throws(()=>authorityProofBytes({...f.envelope,sequence:0}))
  assert.throws(()=>authorityProofBytes({...f.envelope,extra:true}))
  assert.throws(()=>authorityProofBytes({...f.envelope,payloadSha256:'A'.repeat(64)}))
  assert.equal(verifyAuthorityProof(f.key,f.envelope,'junk'),false)
})

test('scope fence requires a live active epoch; primary installation and owner membership are separate',()=>{
  const f=fixture()
  const live={schemaVersion:2,minimumClientProtocol:2,state:'active',datasetId:f.scope.datasetId,epoch:f.scope.liveEpoch,checkoutFence:7}
  const config={projectId:f.scope.projectId,shopId:f.scope.shopId}
  assert.doesNotThrow(()=>requireAuthorityScope(config,live,f.scope))
  for(const next of [{...live,state:'preparing'},{...live,epoch:randomUUID()},{...live,checkoutFence:8},{...live,checkoutFence:null}])
    assert.throws(()=>requireAuthorityScope(config,next,f.scope))
  assert.throws(()=>requireAuthorityScope({...config,shopId:'other-shop'},live,f.scope))
  assert.throws(()=>requireAuthorityScope(config,{...live,checkoutFence:null},{...f.scope,checkoutFence:0}))
  assert.doesNotThrow(()=>requireCheckoutMember({active:true,role:'owner',permissions:[]}))
  assert.doesNotThrow(()=>requireCheckoutMember({active:true,role:'staff',permissions:['checkout']}))
  assert.doesNotThrow(()=>requireCheckoutMember({active:true,role:'admin',permissions:[]}))
  assert.throws(()=>requireCheckoutMember({active:false,role:'owner',permissions:[]}))
  assert.throws(()=>requireCheckoutMember({active:true,role:'staff',permissions:['readSales']}))
})


function publicationFixture(){
  const f=fixture(),db=memoryStore()
  const config={projectId:f.scope.projectId,shopId:f.scope.shopId}
  const base='shops/'+config.shopId
  const marker=base+'/sync/live',membership=base+'/members/owner',authority=base+'/checkoutAuthority/current'
  const record={state:'active',schemaVersion:1,datasetId:f.scope.datasetId,liveEpoch:f.scope.liveEpoch,
    authorityEpoch:f.authorityEpoch,primaryInstallationId:f.device.installationId,publicKeySpki:f.key,lastConfirmedSequence:0}
  db.rows.set(marker,{schemaVersion:2,minimumClientProtocol:2,state:'active',datasetId:f.scope.datasetId,epoch:f.scope.liveEpoch,checkoutFence:7})
  db.rows.set(membership,{active:true,role:'owner',permissions:[]})
  db.rows.set(authority,record)
  const payload=Buffer.from('{"stockChange":"synthetic"}')
  const envelope={...f.envelope,payloadSha256:createHash('sha256').update(payload).digest('hex')}
  const proof=sign('sha256',authorityProofBytes(envelope),f.keys.privateKey).toString('base64url')
  const attempt=(options={})=>db.runTransaction(tx=>authorizePrimaryPublication(tx,db,config,{
    authenticatedUid:'owner',envelope,payloadBytes:payload,signature:proof,...options,
  }))
  return {f,db,config,marker,membership,authority,record,payload,envelope,proof,attempt}
}

test('transactional publication gate checks current device, authenticated actor, epoch and exact payload',async()=>{
  const p=publicationFixture(), initial=structuredClone(p.db.rows)
  const granted=await p.attempt()
  assert.equal(granted.authorityRef.path,p.authority)
  assert.equal(granted.authority.lastConfirmedSequence,0)
  // The gate is read-only; a later transaction commits sequence and stock together.
  assert.deepEqual(p.db.rows,initial)
  await assert.rejects(p.attempt({authenticatedUid:'different-user'}))
  await assert.rejects(p.attempt({payloadBytes:Buffer.from('changed')}))
  const otherProof=sign('sha256',authorityProofBytes(p.envelope),p.f.other.privateKey).toString('base64url')
  await assert.rejects(p.attempt({signature:otherProof}))
  p.db.rows.set(p.authority,{...p.record,state:'retired'})
  await assert.rejects(p.attempt())
  p.db.rows.set(p.authority,{...p.record,authorityEpoch:p.record.authorityEpoch+1})
  await assert.rejects(p.attempt())
  p.db.rows.set(p.authority,{...p.record,lastConfirmedSequence:1})
  await assert.rejects(p.attempt()) // duplicate is never reapplied; receipt lookup is separate.
  p.db.rows.set(p.authority,p.record)
  p.db.rows.set(p.membership,{active:false,role:'owner',permissions:[]})
  await assert.rejects(p.attempt())
})

test('direct sequence jump is denied even with a valid primary signature',async()=>{
  const p=publicationFixture()
  const envelope={...p.envelope,sequence:2}
  const proof=sign('sha256',authorityProofBytes(envelope),p.f.keys.privateKey).toString('base64url')
  await assert.rejects(p.attempt({envelope,signature:proof}))
})

test('canonical proof vector is stable and transport fields cannot inject alternate JSON',()=>{
  const scope={projectId:'demo-bikepart-permissions',shopId:'test-shop',datasetId:'00000000-0000-0000-0000-000000000001',
    liveEpoch:'00000000-0000-0000-0000-000000000002',checkoutFence:7}
  const envelope={purpose:'publish-stock',scope,authorityEpoch:3,installationId:'a'.repeat(64),actorUid:'owner',
    operationId:'00000000-0000-0000-0000-000000000003',sequence:1,payloadSha256:'b'.repeat(64)}
  assert.equal(authorityProofBytes(envelope).toString('utf8'),
    '["bikepart-primary-stock-proof-v1","publish-stock","demo-bikepart-permissions","test-shop","00000000-0000-0000-0000-000000000001","00000000-0000-0000-0000-000000000002",7,3,"'+
    'a'.repeat(64)+'","owner","00000000-0000-0000-0000-000000000003",1,"'+'b'.repeat(64)+'"]')
  assert.throws(()=>authorityProofBytes({...envelope,actorUid:'x","injected'}))
})

function enrollmentFixture(){
  const f=fixture(),db=memoryStore(),config={projectId:f.scope.projectId,shopId:f.scope.shopId},base='shops/'+config.shopId
  db.rows.set(base+'/sync/live',{schemaVersion:2,minimumClientProtocol:2,state:'active',datasetId:f.scope.datasetId,epoch:f.scope.liveEpoch,checkoutFence:7})
  db.rows.set(base+'/members/owner',{active:true,role:'owner',permissions:[]})
  db.rows.set(base+'/members/admin',{active:true,role:'admin',permissions:[]})
  db.rows.set(base+'/members/staff',{active:true,role:'staff',permissions:['checkout']})
  let time=1000
  const auth={app:{options:{projectId:config.projectId}},verifyIdToken:async(token,revocation)=>{
    assert.equal(revocation,true)
    if(!['admin','owner','staff'].includes(token))throw Error('invalid token')
    return {aud:config.projectId,uid:token}
  }}
  const options={config,db,auth,idToken:'owner',now:()=>time}
  const begin=()=>beginPrimaryEnrollment(options,{scope:f.scope,publicKeySpki:f.key})
  const finish=(challenge,overrides={},key=f.keys.privateKey)=>finishPrimaryEnrollment({...options,...overrides},{
    scope:f.scope,challengeId:challenge.challengeId,signature:sign('sha256',enrollmentProofBytes(challenge),key).toString('base64url')})
  const select=(id,uid='admin')=>preparePrimaryAuthority({...options,idToken:uid},{scope:f.scope,installationId:id})
  return {f,db,base,options,begin,finish,select,setTime:t=>time=t}
}

test('owner proves installation possession; only admin can select it; preparation grants no stock authority',async()=>{
  const e=enrollmentFixture(),challenge=await e.begin()
  assert.equal(challenge.actorUid,'owner')
  assert.equal(challenge.installationId,e.f.device.installationId)
  await assert.rejects(e.finish(challenge,{},e.f.other.privateKey))
  await assert.rejects(e.finish(challenge,{idToken:'staff'}))
  const device=await e.finish(challenge)
  assert.equal(device.installationId,e.f.device.installationId)
  assert.deepEqual(await e.finish(challenge),device) // same proof identity may be looked up.
  await assert.rejects(e.select(device.installationId,'owner'))
  const next=await e.select(device.installationId)
  assert.equal(next.state,'preparing')
  assert.equal(next.authorityEpoch,1)
  const wake=e.db.rows.get(e.base+'/primaryCheckoutSignals/current')
  assert.deepEqual(Object.keys(wake).sort(),['authorityEpoch','checkoutFence','datasetId','liveEpoch','schemaVersion','token'])
  assert.equal(wake.datasetId,e.f.scope.datasetId)
  assert.equal(wake.checkoutFence,e.f.scope.checkoutFence)
  assert.deepEqual(await e.select(device.installationId),next)
  assert.deepEqual(e.db.rows.get(e.base+'/primaryCheckoutSignals/current'),wake)
  assert.equal(e.db.rows.get(e.base+'/checkoutAuthority/current').primaryInstallationId,device.installationId)
  assert.equal(e.db.rows.get(e.base+'/checkoutAuthority/current').state,'preparing')
})

test('expired, changed-scope and revoked enrollment cannot establish device authority',async()=>{
  const e=enrollmentFixture(),one=await e.begin()
  e.setTime(one.expiresAt)
  await assert.rejects(e.finish(one))
  e.setTime(2000)
  const two=await e.begin()
  e.db.rows.set(e.base+'/members/owner',{active:false,role:'owner',permissions:[]})
  await assert.rejects(e.finish(two))
  e.db.rows.set(e.base+'/members/owner',{active:true,role:'owner',permissions:[]})
  const live=e.db.rows.get(e.base+'/sync/live')
  e.db.rows.set(e.base+'/sync/live',{...live,checkoutFence:8})
  await assert.rejects(e.finish(two))
  assert.equal(e.db.rows.has(e.base+'/checkoutAuthority/current'),false)
})

test('admin cannot replace an active primary or select a device that has not proved possession',async()=>{
  const e=enrollmentFixture(),challenge=await e.begin()
  await assert.rejects(e.select(challenge.installationId))
  const device=await e.finish(challenge)
  await e.select(device.installationId)
  const path=e.base+'/checkoutAuthority/current',old=e.db.rows.get(path)
  e.db.rows.set(path,{...old,state:'active'})
  await assert.rejects(e.select(device.installationId))
  assert.equal(e.db.rows.get(path).state,'active')
})

test('enrollment canonical vector matches the Android serializer',()=>{
  const scope={projectId:'demo-bikepart-permissions',shopId:'test-shop',datasetId:'00000000-0000-0000-0000-000000000001',
    liveEpoch:'00000000-0000-0000-0000-000000000002',checkoutFence:7}
  const challenge={challengeId:'00000000-0000-0000-0000-000000000004',scope,actorUid:'owner',
    installationId:'a'.repeat(64),nonce:'c'.repeat(64),expiresAt:301000}
  assert.equal(enrollmentProofBytes(challenge).toString('utf8'),
    '["bikepart-primary-enrollment-v1","00000000-0000-0000-0000-000000000004","demo-bikepart-permissions","test-shop","00000000-0000-0000-0000-000000000001","00000000-0000-0000-0000-000000000002",7,"owner","'+
    'a'.repeat(64)+'","'+'c'.repeat(64)+'",301000]')
})


async function activationFixture(){
  const e=enrollmentFixture(),enrollment=await e.begin()
  await e.finish(enrollment)
  await e.select(enrollment.installationId)
  const start=(overrides={})=>authority.beginPrimaryActivation({...e.options,...overrides},{scope:e.f.scope})
  const finish=(challenge,key=e.f.keys.privateKey,overrides={})=>authority.finishPrimaryActivation({...e.options,...overrides},{
    scope:e.f.scope,challengeId:challenge.challengeId,signature:sign('sha256',authority.activationProofBytes(challenge),key).toString('base64url')})
  return {...e,start,finish,path:e.base+'/checkoutAuthority/current'}
}

test('clean activation requires selected key, current member, live fence and immutable first epoch',async()=>{
  const e=await activationFixture(),challenge=await e.start()
  assert.equal(challenge.installationId,e.f.device.installationId)
  assert.equal(challenge.authorityEpoch,1)
  await assert.rejects(e.finish(challenge,e.f.other.privateKey))
  await assert.rejects(e.finish(challenge,e.f.keys.privateKey,{idToken:'admin'}))
  assert.equal(e.db.rows.get(e.path).state,'preparing')
  const before=e.db.rows.get(e.base+'/primaryCheckoutSignals/current').token
  const active=await e.finish(challenge)
  const after=e.db.rows.get(e.base+'/primaryCheckoutSignals/current').token
  assert.notEqual(after,before)
  assert.equal(active.state,'active')
  assert.equal(active.lastConfirmedSequence,0)
  assert.deepEqual(await e.finish(challenge),active)
  assert.equal(e.db.rows.get(e.base+'/primaryCheckoutSignals/current').token,after)
  await assert.rejects(e.start())
  assert.equal(e.db.rows.get(e.path).authorityEpoch,1)
})

test('nonempty baseline is rejected before preparation and again before activation',async()=>{
  const e=enrollmentFixture(),challenge=await e.begin()
  await e.finish(challenge)
  const stock=e.base+'/stockBalances/'+randomUUID()
  e.db.rows.set(stock,{onHand:1})
  await assert.rejects(e.select(challenge.installationId),/authority-baseline-not-empty/)
  assert.equal(e.db.rows.has(e.base+'/checkoutAuthority/current'),false)
  e.db.rows.delete(stock)
  await e.select(challenge.installationId)
  const activation=await authority.beginPrimaryActivation(e.options,{scope:e.f.scope})
  const baseline=e.base+'/liveGenerations/'+e.f.scope.liveEpoch+'/publicHeads/products-'+randomUUID()
  e.db.rows.set(baseline,{deleted:true})
  const finish=()=>authority.finishPrimaryActivation(e.options,{scope:e.f.scope,challengeId:activation.challengeId,
    signature:sign('sha256',authority.activationProofBytes(activation),e.f.keys.privateKey).toString('base64url')})
  await assert.rejects(finish(),/authority-baseline-not-empty/)
  assert.equal(e.db.rows.get(e.base+'/checkoutAuthority/current').state,'preparing')
  assert.equal(e.db.rows.has(baseline),true)
})

test('activation expiry, permission revocation, and changed checkout fence are fail closed',async()=>{
  const e=await activationFixture(),challenge=await e.start()
  e.setTime(challenge.expiresAt)
  await assert.rejects(e.finish(challenge))
  e.setTime(2000)
  const next=await e.start(),member=e.base+'/members/owner',live=e.base+'/sync/live'
  e.db.rows.set(member,{active:false,role:'owner',permissions:[]})
  await assert.rejects(e.finish(next))
  e.db.rows.set(member,{active:true,role:'owner',permissions:[]})
  e.db.rows.set(live,{...e.db.rows.get(live),checkoutFence:8})
  await assert.rejects(e.finish(next))
  assert.equal(e.db.rows.get(e.path).state,'preparing')
})


function saleFixture(){
  const p=publicationFixture(),base='shops/'+p.config.shopId
  const productId=randomUUID(),saleId=randomUUID(),deviceId=randomUUID()
  const stock=base+'/stockBalances/'+productId
  const head=base+'/liveGenerations/'+p.f.scope.liveEpoch+'/publicHeads/products-'+productId
  const record={schemaVersion:1,datasetId:p.f.scope.datasetId,liveEpoch:p.f.scope.liveEpoch,authorityEpoch:p.record.authorityEpoch,
    onHand:'10',revision:0,operationId:randomUUID()}
  p.db.rows.set(stock,record)
  p.db.rows.set(head,{deleted:false,fields:{sku:'BP-'+productId.toUpperCase(),archived:false}})
  const sale={schemaVersion:1,kind:'sale',cashierUid:'owner',saleId,cartId:saleId,cartNumber:'1',customer:'Synthetic',
    recordedAt:'12345',totalRupees:'50',cashRupees:'100',changeRupees:'50',originDeviceId:deviceId,originLabel:'Counter',
    deviceId,lines:[{productId,sku:'BP-'+productId.toUpperCase(),title:'Part',category:'Synthetic',description:'',fitment:'',
      quantity:'2',quotedPriceRupees:'25',previousBalance:'10',resultingBalance:'8',movement:'-2'}]}
  const options={config:p.config,db:p.db,auth:{app:{options:{projectId:p.config.projectId}},verifyIdToken:async()=>({uid:'owner',aud:p.config.projectId})},idToken:'owner'}
  const request=(payload=sale,overrides={},key=p.f.keys.privateKey)=>{
    const body=JSON.stringify(payload),envelope={...p.envelope,operationId:payload.saleId,payloadSha256:createHash('sha256').update(body).digest('hex'),...overrides}
    return {envelope,payload:body,signature:sign('sha256',authorityProofBytes(envelope),key).toString('base64url')}
  }
  const publish=(req=request())=>authority.publishPrimarySale(options,req)
  return {...p,base,stock,head,record,sale,request,publish}
}

test('primary sale commits exact stock, immutable receipt and sequence once; retries return same confirmation',async()=>{
  const p=saleFixture(),req=p.request()
  const result=await p.publish(req)
  assert.deepEqual(result,{outcome:'confirmed',operationId:p.sale.saleId,sequence:1,payloadSha256:req.envelope.payloadSha256})
  assert.equal(p.db.rows.get(p.stock).onHand,'8')
  assert.equal(p.db.rows.get(p.authority).lastConfirmedSequence,1)
  const saved=p.db.rows.get(p.base+'/sales/'+p.sale.saleId)
  assert.equal(saved.actorUid,'owner')
  assert.equal(saved.payloadJson,req.payload)
  const after=structuredClone(p.db.rows)
  assert.deepEqual(await p.publish(req),result)
  await assert.rejects(p.publish(p.request({...p.sale,customer:'altered'})))
  assert.deepEqual(p.db.rows,after)
})

test('primary publication rejects sequence jumps, stale/invalid balances, modified payload, incorrect cashier and totals without partial writes',async()=>{
  const p=saleFixture(),initial=structuredClone(p.db.rows)
  const invalid=[p.request(p.sale,{sequence:2}),p.request(p.sale,{},p.f.other.privateKey),
    p.request({...p.sale,cashierUid:'different'}),p.request({...p.sale,totalRupees:'51'}),
    p.request({...p.sale,lines:[{...p.sale.lines[0],previousBalance:'11',resultingBalance:'9'}]}),
    p.request({...p.sale,lines:[p.sale.lines[0],p.sale.lines[0]]}),
    {...p.request(),payload:JSON.stringify({...p.sale,customer:'altered'})}]
  for(const req of invalid){await assert.rejects(p.publish(req));assert.deepEqual(p.db.rows,initial)}
  p.db.rows.set(p.head,{deleted:true,fields:{sku:p.sale.lines[0].sku,archived:false}})
  await assert.rejects(p.publish())
  assert.equal(p.db.rows.get(p.stock).onHand,'10')
  assert.equal(p.db.rows.get(p.authority).lastConfirmedSequence,0)
})

test('primary publication retains exact signed 64-bit quantities and denies a retired epoch',async()=>{
  const p=saleFixture(),large='9007199254740993',remaining='9007199254740991'
  p.db.rows.set(p.stock,{...p.record,onHand:large})
  const sale={...p.sale,lines:[{...p.sale.lines[0],previousBalance:large,resultingBalance:remaining}]}
  const req=p.request(sale)
  await p.publish(req)
  assert.equal(p.db.rows.get(p.stock).onHand,remaining)
  p.db.rows.set(p.authority,{...p.db.rows.get(p.authority),state:'retired'})
  await assert.rejects(p.publish(req))
})


function movementFixture(){
  const p=saleFixture(),productId=p.sale.lines[0].productId
  p.db.rows.set(p.membership,{active:true,role:'owner',permissions:['receiveStock','correctStock']})
  const arrival={schemaVersion:1,kind:'arrival',actorUid:'owner',operationId:randomUUID(),productId,quantity:'3',
    before:'10',after:'13',recordedAt:'12345'}
  const correction={schemaVersion:1,kind:'correction',actorUid:'owner',operationId:randomUUID(),productId,quantity:'2',
    correctionKind:'Damage',reason:'Synthetic damage',before:'13',after:'11',recordedAt:'12346'}
  const options={config:p.config,db:p.db,auth:{app:{options:{projectId:p.config.projectId}},verifyIdToken:async()=>({uid:'owner',aud:p.config.projectId})},idToken:'owner'}
  const request=(body=arrival,sequence=1,key=p.f.keys.privateKey)=>{
    const payload=JSON.stringify(body),envelope={...p.envelope,operationId:body.operationId,sequence,
      payloadSha256:createHash('sha256').update(payload).digest('hex')}
    return {envelope,payload,signature:sign('sha256',authorityProofBytes(envelope),key).toString('base64url')}
  }
  const publish=req=>authority.publishPrimaryMovement(options,req)
  return {...p,arrival,correction,request,publish,requestSale:(payload,sequence)=>p.request(payload,{sequence})}
}
test('primary arrival and correction share the ordered stock writer with sales; retries never duplicate movements',async()=>{
  const p=movementFixture(),a=p.request(),c=p.request(p.correction,2)
  const arrival=await p.publish(a)
  assert.equal(p.db.rows.get(p.stock).onHand,'13')
  assert.deepEqual(await p.publish(a),arrival)
  await p.publish(c)
  assert.equal(p.db.rows.get(p.stock).onHand,'11')
  assert.equal(p.db.rows.get(p.authority).lastConfirmedSequence,2)
  const sale={...p.sale,lines:[{...p.sale.lines[0],previousBalance:'11',resultingBalance:'9'}]}
  // Verify the sale shares exactly the same sequence gate.
  await authority.publishPrimarySale({config:p.config,db:p.db,auth:{app:{options:{projectId:p.config.projectId}},
    verifyIdToken:async()=>({uid:'owner',aud:p.config.projectId})},idToken:'owner'},p.requestSale(sale,3))
  assert.equal(p.db.rows.get(p.stock).onHand,'9')
  assert.equal(p.db.rows.get(p.authority).lastConfirmedSequence,3)
  assert.deepEqual(await p.publish(a),arrival)
  assert.equal(p.db.rows.get(p.base+'/stockOperations/'+p.arrival.operationId).payloadJson,a.payload)
  assert.equal(p.db.rows.get(p.base+'/stockOperations/'+p.correction.operationId).kind,'correction')
})
test('stock movement requires operation-specific permission, exact balances and nonnegative safe arithmetic',async()=>{
  const p=movementFixture(),req=p.request()
  p.db.rows.set(p.membership,{active:true,role:'owner',permissions:[]})
  await assert.rejects(p.publish(req))
  p.db.rows.set(p.membership,{active:true,role:'owner',permissions:['receiveStock','correctStock']})
  const initial=structuredClone(p.db.rows)
  for(const request of [p.request({...p.arrival,after:'14'}),p.request({...p.arrival,quantity:'0',after:'10'}),
    p.request({...p.arrival,unitCostRupees:'20'}),p.request({...p.arrival,actorUid:'another'}),
    p.request({...p.arrival,before:'11',after:'14'}),p.request(p.arrival,2),
    p.request({...p.correction,before:'10',after:'0',quantity:'11'}),p.request(p.arrival,1,p.f.other.privateKey)]){
    await assert.rejects(p.publish(request));assert.deepEqual(p.db.rows,initial)
  }
  p.db.rows.set(p.head,{deleted:false,fields:{sku:p.sale.lines[0].sku,archived:true}})
  await assert.rejects(p.publish(req))
  assert.equal(p.db.rows.get(p.stock).onHand,'10')
})
test('admin can publish exact arrival cost; physical count can set zero without negative movements',async()=>{
  const p=movementFixture()
  p.db.rows.set(p.membership,{active:true,role:'admin',permissions:[]})
  const a={...p.arrival,unitCostRupees:'9007199254740993'}
  await p.publish(p.request(a))
  assert.equal(p.db.rows.get(p.base+'/stockOperations/'+a.operationId).privateCostIncluded,true)
  const count={...p.correction,correctionKind:'PhysicalCount',quantity:'0',after:'0',reason:'Physical count'}
  await p.publish(p.request(count,2))
  assert.equal(p.db.rows.get(p.stock).onHand,'0')
  assert.equal(p.db.rows.get(p.authority).lastConfirmedSequence,2)
})


test('a staff seller without checkout can publish only explicitly permitted primary stock movements',async()=>{
  const p=movementFixture()
  p.db.rows.set(p.membership,{active:true,role:'staff',permissions:['receiveStock']})
  await p.publish(p.request())
  assert.equal(p.db.rows.get(p.stock).onHand,'13')
  await assert.rejects(p.publish(p.request(p.correction,2)))
  const sale={...p.sale,lines:[{...p.sale.lines[0],previousBalance:'13',resultingBalance:'11'}]}
  await assert.rejects(authority.publishPrimarySale({config:p.config,db:p.db,auth:{app:{options:{projectId:p.config.projectId}},
    verifyIdToken:async()=>({uid:'owner',aud:p.config.projectId})},idToken:'owner'},p.requestSale(sale,2)))
  assert.equal(p.db.rows.get(p.stock).onHand,'13')
})


function catalogFixture(){
  const p=publicationFixture(),base='shops/'+p.config.shopId,generation=base+'/liveGenerations/'+p.f.scope.liveEpoch
  const categoryId=randomUUID(),productId=randomUUID(),category='categories-'+categoryId,key='products-'+productId
  const now=Date.now()-10000
  p.db.rows.set(p.membership,{active:true,role:'admin',permissions:[]})
  const categoryHead={recordKey:category,fields:{name:'Synthetic category',position:'0'},stamps:{
    name:{editedAtMillis:'1000',counter:'0',actorId:'owner',operationId:randomUUID()},
    position:{editedAtMillis:'1000',counter:'0',actorId:'owner',operationId:randomUUID()}},deleted:false,dependencies:[]}
  p.db.rows.set(generation+'/publicHeads/'+category,categoryHead)
  const opening={schemaVersion:2,datasetId:p.f.scope.datasetId,epoch:p.f.scope.liveEpoch,operationId:randomUUID(),
    actorUid:'owner',deviceId:randomUUID(),kind:'create-product',editedAtMillis:String(now),counter:'0',
    changes:[{audience:'public',recordKey:key,fields:{title:'Synthetic part',sku:'BP-'+productId.toUpperCase(),
      description:'',priceRupees:'25',threshold:null,archived:false,categoryAttributes:{categoryId,attributes:{}},
      openingStock:{quantity:'10',recordedAtMillis:String(now)}},dependencies:[category]}]}
  const options={config:p.config,db:p.db,auth:{app:{options:{projectId:p.config.projectId}},verifyIdToken:async()=>({uid:'owner',aud:p.config.projectId})},idToken:'owner'}
  const signed=(catalog,sequence=1,keyPair=p.f.keys.privateKey)=>{
    const body={schemaVersion:1,kind:'catalog-stock',actorUid:catalog.actorUid,operationId:catalog.operationId,catalog}
    const payload=JSON.stringify(body),envelope={...p.envelope,operationId:body.operationId,sequence,
      payloadSha256:createHash('sha256').update(payload).digest('hex')}
    return {envelope,payload,signature:sign('sha256',authorityProofBytes(envelope),keyPair).toString('base64url')}
  }
  const lifecycle=(kind,counter,fields={})=>({...opening,kind,operationId:randomUUID(),counter:String(counter),
    changes:[{audience:'public',recordKey:key,fields,dependencies:[]}]})
  return {...p,base,generation,key,category,categoryHead,productId,opening,lifecycle,signed,
    publish:req=>authority.publishPrimaryCatalog(options,req),stock:base+'/stockBalances/'+productId}
}
test('signed first product opening publishes catalog, exact stock and next primary sequence atomically',async()=>{
  const p=catalogFixture(),req=p.signed(p.opening)
  const result=await p.publish(req)
  assert.equal(p.db.rows.get(p.stock).onHand,'10')
  assert.equal(p.db.rows.get(p.stock).authorityEpoch,p.record.authorityEpoch)
  assert.equal(p.db.rows.get(p.generation+'/publicHeads/'+p.key).fields.title,'Synthetic part')
  assert.equal(p.db.rows.get(p.authority).lastConfirmedSequence,1)
  const receipt=p.db.rows.get(p.base+'/stockOperations/'+p.opening.operationId)
  assert.equal(receipt.kind,'opening')
  assert.equal(JSON.parse(receipt.payloadJson).quantity,'10')
  const before=structuredClone(p.db.rows)
  assert.deepEqual(await p.publish(req),result)
  assert.deepEqual(p.db.rows,before)
  await assert.rejects(p.publish(p.signed({...p.opening,changes:[{...p.opening.changes[0],
    fields:{...p.opening.changes[0].fields,openingStock:{quantity:'11',recordedAtMillis:'1'}}}]})))
  assert.deepEqual(p.db.rows,before)
})
test('direct primary Admin opening allows its later private cost only from exact signed opening evidence',async()=>{
  const {processRequest}=await import('../src/process-request.mjs')
  const p=catalogFixture(),req=p.signed(p.opening)
  await p.publish(req)
  const costKey='openingCosts-'+p.productId,dependency=[p.key]
  const cost={...p.opening,kind:'edit',operationId:randomUUID(),counter:'1',changes:[
    {audience:'private',recordKey:'productCosts-'+p.productId,fields:{buyingPrice:'100'},dependencies:dependency},
    {audience:'private',recordKey:costKey,fields:{openingOperationId:p.opening.operationId,buyingPrice:'100'},dependencies:dependency}]}
  // Removing the signed commit must make a legacy-shaped operation insufficient.
  const commitKey=p.base+'/primaryStockCommits/'+p.opening.operationId,original=p.db.rows.get(commitKey)
  p.db.rows.delete(commitKey)
  const forged={...cost,operationId:randomUUID()}
  assert.equal((await processRequest(p.db,p.config.shopId,forged)).code,'invalid-opening-cost-evidence')
  assert.equal(p.db.rows.has(p.generation+'/privateHeads/'+costKey),false)
  p.db.rows.set(commitKey,original)
  const result=await processRequest(p.db,p.config.shopId,cost)
  assert.equal(result.status,'applied')
  assert.equal(p.db.rows.get(p.generation+'/privateHeads/'+costKey).fields.buyingPrice,'100')
  assert.deepEqual(await processRequest(p.db,p.config.shopId,cost),result)
  assert.equal(p.db.rows.get(p.stock).onHand,'10')
  assert.equal(p.db.rows.get(p.authority).lastConfirmedSequence,1)
})

test('missing dependencies and unauthorized opening do not advance stock sequence or leave partial catalog',async()=>{
  const p=catalogFixture(),req=p.signed(p.opening)
  p.db.rows.delete(p.generation+'/publicHeads/'+p.category)
  const before=structuredClone(p.db.rows)
  await assert.rejects(p.publish(req))
  assert.deepEqual(p.db.rows,before)
  p.db.rows.set(p.generation+'/publicHeads/'+p.category,p.categoryHead)
  p.db.rows.set(p.membership,{active:true,role:'owner',permissions:[]})
  await assert.rejects(p.publish(req))
  p.db.rows.set(p.membership,{active:true,role:'owner',permissions:['editProducts']})
  await p.publish(req)
  assert.equal(p.db.rows.get(p.stock).onHand,'10')
})
test('ordered primary delete/restore retain stock and do not invalidate the live fence',async()=>{
  const p=catalogFixture()
  await p.publish(p.signed(p.opening))
  await assert.rejects(p.publish(p.signed(p.lifecycle('edit',1,{archived:true}),2)))
  assert.equal(p.db.rows.get(p.authority).lastConfirmedSequence,1)
  const remove=p.lifecycle('delete',2)
  await p.publish(p.signed(remove,2))
  assert.equal(p.db.rows.get(p.generation+'/publicHeads/'+p.key).deleted,true)
  assert.equal(p.db.rows.get(p.stock).onHand,'10')
  assert.equal(p.db.rows.get(p.marker).checkoutFence,7)
  const restore=p.lifecycle('restore',3)
  p.db.rows.set(p.membership,{active:true,role:'owner',permissions:['editProducts']})
  await assert.rejects(p.publish(p.signed(restore,3)))
  p.db.rows.set(p.membership,{active:true,role:'admin',permissions:[]})
  await p.publish(p.signed(restore,3))
  assert.equal(p.db.rows.get(p.generation+'/publicHeads/'+p.key).deleted,false)
  assert.equal(p.db.rows.get(p.stock).onHand,'10')
  assert.equal(p.db.rows.get(p.marker).checkoutFence,7)
  assert.equal(p.db.rows.get(p.authority).lastConfirmedSequence,3)
})


function secondaryRequestFixture(){
  const p=publicationFixture()
  const secondary=generateKeyPairSync('ec',{namedCurve:'prime256v1'})
  const secondaryKey=secondary.publicKey.export({type:'spki',format:'der'}).toString('base64url')
  const installationId=readDeviceKey(secondaryKey).installationId
  const base='shops/'+p.config.shopId
  const staff='secondary-cashier'
  p.db.rows.set(base+'/members/'+staff,{active:true,role:'staff',permissions:['checkout']})
  p.db.rows.set(base+'/checkoutInstallations/'+installationId,{schemaVersion:1,installationId,publicKeySpki:secondaryKey,
    enrolledUid:staff,datasetId:p.f.scope.datasetId,liveEpoch:p.f.scope.liveEpoch})
  const requestId=randomUUID(),cartId=randomUUID(),productId=randomUUID()
  const cart={schemaVersion:1,cartId,cartNumber:'7',editVersion:'3',originDeviceId:randomUUID(),originLabel:'Secondary',
    customer:'Synthetic customer',customerPhone:'',customerAddress:'',cashRupees:'100',
    lines:[{productId,quantity:'2',quotedPriceRupees:'25'}]}
  const make=(action,uid=staff,id=requestId,payload=action==='submit'?JSON.stringify(cart):'',key=uid==='owner'?p.f.keys:secondary,
    install=uid==='owner'?p.f.device.installationId:installationId)=>{
      const envelope={action,scope:p.f.scope,authorityEpoch:p.record.authorityEpoch,installationId:install,actorUid:uid,
        requestId:id,payloadSha256:createHash('sha256').update(payload).digest('hex')}
      return {envelope,payload,signature:sign('sha256',authority.secondaryRequestProofBytes(envelope),key.privateKey).toString('base64url')}
  }
  const call=(request,uid=request.envelope.actorUid)=>authority.processSecondaryCheckoutRequest({config:p.config,db:p.db,
    auth:{app:{options:{projectId:p.config.projectId}},verifyIdToken:async()=>({uid,aud:p.config.projectId})},idToken:uid},request)
  return {...p,base,secondary,secondaryKey,installationId,staff,requestId,cartId,cart,make,call}
}

test('secondary submit is immutable, does not reserve stock, and exact retry recovers original state',async()=>{
  const p=secondaryRequestFixture(),submit=p.make('submit')
  const result=await p.call(submit)
  assert.equal(result.state,'pending')
  assert.equal(result.requestId,p.requestId)
  assert.equal(result.cartId,p.cartId)
  assert.equal(p.db.rows.get(p.authority).lastConfirmedSequence,0)
  assert.equal([...p.db.rows.keys()].some(key=>key.includes('/stockBalances/')||key.includes('/sales/')),false)
  const before=structuredClone(p.db.rows)
  assert.deepEqual(await p.call(submit),result)
  assert.deepEqual(p.db.rows,before)
  await assert.rejects(p.call(p.make('submit',p.staff,p.requestId,JSON.stringify({...p.cart,cashRupees:'110'}))))
  await assert.rejects(p.call(p.make('submit',p.staff,randomUUID())))
  assert.deepEqual(p.db.rows,before)
})

test('cancellation races durable primary claim; same UID on another key cannot claim',async()=>{
  const p=secondaryRequestFixture()
  await p.call(p.make('submit'))
  // A cashier can submit, but neither a secondary key nor a stolen UID is primary authority.
  await assert.rejects(p.call(p.make('claim')))
  await assert.rejects(p.call(p.make('claim','owner',p.requestId,'',p.secondary,p.installationId)))
  assert.equal((await p.call(p.make('claim','owner'))).state,'claimed')
  assert.equal((await p.call(p.make('claim','owner'))).state,'claimed')
  await assert.rejects(p.call(p.make('cancel')))
  assert.equal((await p.call(p.make('status'))).state,'claimed')
  assert.equal((await p.call(p.make('reject','owner',p.requestId,'insufficient-stock'))).state,'rejected')
  assert.equal((await p.call(p.make('submit',p.staff,randomUUID()))).state,'pending')
  assert.equal(p.db.rows.get(p.authority).lastConfirmedSequence,0)
})

test('cancelled attempt permits retry, but stale attempt cannot take newer cart pointer',async()=>{
  const p=secondaryRequestFixture()
  await p.call(p.make('submit'))
  assert.equal((await p.call(p.make('cancel'))).state,'cancelled')
  assert.equal((await p.call(p.make('cancel'))).state,'cancelled')
  const retry=randomUUID()
  await p.call(p.make('submit',p.staff,retry))
  await assert.rejects(p.call(p.make('claim','owner')))
  assert.equal((await p.call(p.make('status'))).state,'cancelled')
  assert.equal((await p.call(p.make('claim','owner',retry))).state,'claimed')
})

test('secondary proof binds original installation, actor, payload, action, epoch and current membership',async()=>{
  const p=secondaryRequestFixture(),submit=p.make('submit')
  await assert.rejects(p.call({...submit,payload:JSON.stringify({...p.cart,cashRupees:'101'})}))
  await assert.rejects(p.call({...submit,envelope:{...submit.envelope,action:'claim'}}))
  await assert.rejects(p.call({...submit,envelope:{...submit.envelope,authorityEpoch:99}}))
  await assert.rejects(p.call(submit,'owner'))
  p.db.rows.set(p.base+'/members/'+p.staff,{active:false,role:'staff',permissions:['checkout']})
  await assert.rejects(p.call(submit))
  p.db.rows.set(p.base+'/members/'+p.staff,{active:true,role:'staff',permissions:['checkout']})
  await p.call(submit)
  p.db.rows.set(p.base+'/members/'+p.staff,{active:false,role:'staff',permissions:['checkout']})
  const denied=await p.call(p.make('claim','owner'))
  assert.equal(denied.state,'rejected')
  assert.equal(denied.rejectionReason,'permission-denied')
  assert.equal(denied.payload,undefined)
  assert.deepEqual((await p.call(p.make('list','owner',randomUUID()))).requests,[])
  assert.deepEqual(await p.call(p.make('claim','owner')),denied)
  assert.equal(p.db.rows.get(p.authority).lastConfirmedSequence,0)
})

test('only the primary key can list a bounded active queue; cancelled or rejected entries disappear',async()=>{
  const p=secondaryRequestFixture()
  await p.call(p.make('submit'))
  await assert.rejects(p.call(p.make('list')))
  const listed=await p.call(p.make('list','owner',randomUUID()))
  assert.deepEqual(listed.requests.map(r=>r.requestId),[p.requestId])
  assert.equal(listed.requests[0].payload,undefined)
  await p.call(p.make('cancel'))
  assert.deepEqual((await p.call(p.make('list','owner',randomUUID()))).requests,[])
  const next=randomUUID()
  await p.call(p.make('submit',p.staff,next))
  await p.call(p.make('claim','owner',next))
  assert.equal((await p.call(p.make('list','owner',randomUUID()))).requests[0].state,'claimed')
  await p.call(p.make('reject','owner',next,'insufficient-stock'))
  assert.deepEqual((await p.call(p.make('list','owner',randomUUID()))).requests,[])
})


function mediatedSaleFixture(){
  const p=secondaryRequestFixture(),productId=p.cart.lines[0].productId,stock=p.base+'/stockBalances/'+productId
  const head=p.base+'/liveGenerations/'+p.f.scope.liveEpoch+'/publicHeads/products-'+productId
  p.db.rows.set(stock,{schemaVersion:1,datasetId:p.f.scope.datasetId,liveEpoch:p.f.scope.liveEpoch,authorityEpoch:p.record.authorityEpoch,
    onHand:'10',revision:0,operationId:randomUUID()})
  const sku='BP-'+productId.toUpperCase()
  p.db.rows.set(head,{deleted:false,fields:{sku,archived:false}})
  const sale={schemaVersion:1,kind:'sale',cashierUid:p.staff,saleId:p.cartId,cartId:p.cartId,cartNumber:p.cart.cartNumber,
    customer:p.cart.customer,customerPhone:p.cart.customerPhone,recordedAt:'12345',totalRupees:'50',cashRupees:'100',changeRupees:'50',
    originDeviceId:p.cart.originDeviceId,originLabel:p.cart.originLabel,deviceId:randomUUID(),
    secondaryRequest:{requestId:p.requestId,payloadSha256:p.make('submit').envelope.payloadSha256},
    lines:[{productId,sku,title:'Synthetic part',category:'Synthetic',description:'',fitment:'',
      quantity:'2',quotedPriceRupees:'25',previousBalance:'10',resultingBalance:'8',movement:'-2'}]}
  const options={config:p.config,db:p.db,auth:{app:{options:{projectId:p.config.projectId}},
    verifyIdToken:async()=>({uid:'owner',aud:p.config.projectId})},idToken:'owner'}
  const signed=(body=sale,sequence=1)=>{
    const payload=JSON.stringify(body),envelope={...p.envelope,operationId:body.saleId,sequence,
      payloadSha256:createHash('sha256').update(payload).digest('hex')}
    return {envelope,payload,signature:sign('sha256',authorityProofBytes(envelope),p.f.keys.privateKey).toString('base64url')}
  }
  const publish=(req=signed())=>authority.publishPrimarySale(options,req)
  return {...p,stock,head,sale,signed,publish}
}
test('non-personal wake hint changes only on actual committed request and stock transitions',async()=>{
  const p=mediatedSaleFixture(),path=p.base+'/primaryCheckoutSignals/current'
  const read=()=>p.db.rows.get(path)
  await p.call(p.make('submit'))
  const submitted=read()
  assert.deepEqual(Object.keys(submitted).sort(),['authorityEpoch','checkoutFence','datasetId','liveEpoch','schemaVersion','token'])
  assert.equal(submitted.authorityEpoch,p.record.authorityEpoch)
  assert.equal(submitted.datasetId,p.f.scope.datasetId)
  assert.equal(submitted.liveEpoch,p.f.scope.liveEpoch)
  assert.equal(JSON.stringify(submitted).includes(p.cartId),false)
  await p.call(p.make('submit'))
  assert.deepEqual(read(),submitted)
  await p.call(p.make('claim','owner'))
  const claimed=read()
  assert.notEqual(claimed.token,submitted.token)
  await p.call(p.make('claim','owner'))
  assert.deepEqual(read(),claimed)
  await p.publish()
  const committed=read()
  assert.notEqual(committed.token,claimed.token)
  await p.publish()
  assert.deepEqual(read(),committed)
  await assert.rejects(p.call(p.make('cancel')))
  assert.deepEqual(read(),committed)
})
test('claimed secondary sale confirms exact stock, original cashier, request and receipt atomically',async()=>{
  const p=mediatedSaleFixture()
  await p.call(p.make('submit'))
  await assert.rejects(p.publish()) // no claim
  await p.call(p.make('claim','owner'))
  const req=p.signed()
  const result=await p.publish(req)
  assert.equal(p.db.rows.get(p.stock).onHand,'8')
  assert.equal(p.db.rows.get(p.authority).lastConfirmedSequence,1)
  const receipt=p.db.rows.get(p.base+'/sales/'+p.cartId)
  assert.equal(receipt.actorUid,p.staff)
  assert.equal(receipt.executorUid,'owner')
  assert.equal(receipt.payloadJson,req.payload)
  const state=await p.call(p.make('status'))
  assert.equal(state.state,'confirmed')
  assert.equal(state.receipt.payload,req.payload)
  assert.equal(state.receipt.payloadSha256,req.envelope.payloadSha256)
  assert.equal(state.receipt.sequence,1)
  assert.equal(state.receipt.stockHeads[0].onHand,'8')
  assert.equal(state.receipt.stockHeads[0].revision,1)
  assert.equal(state.receipt.stockHeads[0].operationId,p.cartId)
  assert.deepEqual((await p.call(p.make('list','owner',randomUUID()))).requests,[])
  const after=structuredClone(p.db.rows)
  assert.deepEqual(await p.publish(req),result)
  assert.deepEqual(p.db.rows,after)
  const lateId=randomUUID(),late=await p.call(p.make('submit',p.staff,lateId))
  assert.equal(late.state,'rejected')
  assert.equal(late.rejectionReason,'cart-already-sold')
  const lateStatus=await p.call(p.make('status',p.staff,lateId))
  assert.equal(lateStatus.receipt,undefined)
  assert.equal(lateStatus.terminal.saleId,p.cartId)
  assert.equal(p.db.rows.get(p.stock).onHand,'8')
  await assert.rejects(p.call(p.make('reject','owner',p.requestId,'insufficient-stock')))
})
test('confirmed status reads later authoritative stock without rewriting historical receipt',async()=>{
  const p=mediatedSaleFixture()
  await p.call(p.make('submit'))
  await p.call(p.make('claim','owner'))
  const req=p.signed()
  await p.publish(req)
  p.db.rows.set(p.stock,{...p.db.rows.get(p.stock),onHand:'5',revision:2,operationId:randomUUID()})
  p.db.rows.set(p.authority,{...p.db.rows.get(p.authority),lastConfirmedSequence:2})
  const status=await p.call(p.make('status'))
  assert.equal(status.receipt.payload,req.payload)
  assert.equal(status.receipt.sequence,1)
  assert.equal(status.receipt.stockHeads[0].onHand,'5')
  assert.equal(status.receipt.stockHeads[0].revision,2)
  p.db.rows.set(p.stock,{...p.db.rows.get(p.stock),authorityEpoch:9})
  await assert.rejects(p.call(p.make('status')))
})
test('stock projection page exposes only current public stock and contiguous sequence evidence',async()=>{
  const p=mediatedSaleFixture()
  await p.call(p.make('submit'))
  await p.call(p.make('claim','owner'))
  const req=p.signed()
  await p.publish(req)
  const options={config:p.config,db:p.db,auth:{app:{options:{projectId:p.config.projectId}},
    verifyIdToken:async token=>({uid:token,aud:p.config.projectId})},idToken:p.staff}
  const scope=p.f.scope
  const read=(afterSequence=0,limit=20,epoch=p.record.authorityEpoch,override={})=>authority.readPrimaryProjectionPage({...options,...override},
    {scope,authorityEpoch:epoch,afterSequence,limit})
  const first=await read()
  assert.equal(first.afterSequence,0)
  assert.equal(first.nextSequence,1)
  assert.equal(first.lastConfirmedSequence,1)
  assert.equal(first.entries.length,1)
  assert.equal(first.stockHeads.length,1)
  assert.equal(first.stockHeads[0].onHand,'8')
  assert.equal(first.entries[0].operationId,p.cartId)
  assert.deepEqual(first.entries[0].productIds,[p.sale.lines[0].productId])
  assert.equal(first.entries[0].stock,undefined)
  assert.equal(first.entries[0].kind,undefined)
  assert.equal(JSON.stringify(first).includes(p.cart.customer),false)
  assert.deepEqual((await read(1)).entries,[])
  await assert.rejects(read(2))
  await assert.rejects(read(0,21))
  await assert.rejects(read(0,20,2))
  p.db.rows.set(p.base+'/members/'+p.staff,{active:false,role:'staff',permissions:['checkout']})
  await assert.rejects(read())
})
test('projection caps each page at 200 distinct products, rejects gaps and returns latest absolute heads',async()=>{
  const p=publicationFixture(),base='shops/'+p.config.shopId,scope=p.f.scope,epoch=p.record.authorityEpoch
  const options={config:p.config,db:p.db,auth:{app:{options:{projectId:p.config.projectId}},
    verifyIdToken:async()=>({uid:'owner',aud:p.config.projectId})},idToken:'owner'}
  const ids=Array.from({length:201},()=>randomUUID())
  const set=(sequence,productIds,after)=>{
    const operationId=randomUUID()
    p.db.rows.set(base+'/primaryStockProjectionFeed/'+String(sequence).padStart(16,'0'),
      {schemaVersion:1,datasetId:scope.datasetId,liveEpoch:scope.liveEpoch,checkoutFence:scope.checkoutFence,
        authorityEpoch:epoch,sequence,operationId,payloadSha256:'a'.repeat(64),kind:'correction',
        stock:productIds.map(productId=>({productId,before:'10',after}))})
    for(const productId of productIds)p.db.rows.set(base+'/stockBalances/'+productId,{schemaVersion:1,
      datasetId:scope.datasetId,liveEpoch:scope.liveEpoch,authorityEpoch:epoch,onHand:after,revision:sequence,operationId})
  }
  set(1,ids.slice(0,200),'9');set(2,ids.slice(200),'8');set(3,[ids[0]],'7')
  p.db.rows.set(p.authority,{...p.record,lastConfirmedSequence:3})
  const read=afterSequence=>authority.readPrimaryProjectionPage(options,{scope,authorityEpoch:epoch,afterSequence,limit:20})
  const first=await read(0)
  assert.equal(first.nextSequence,1)
  assert.equal(first.stockHeads.length,200)
  assert.equal(first.stockHeads.find(h=>h.productId===ids[0]).onHand,'7')
  assert.equal(first.stockHeads.find(h=>h.productId===ids[0]).revision,3)
  const second=await read(1)
  assert.equal(second.nextSequence,3);assert.equal(second.stockHeads.length,2)
  assert.deepEqual((await read(3)).stockHeads,[])
  p.db.rows.delete(base+'/primaryStockProjectionFeed/'+String(2).padStart(16,'0'))
  await assert.rejects(read(1))
})
test('fresh stock snapshot pages by stable product ID and catches late inserts through feed cursor',async()=>{
  const p=publicationFixture(),base='shops/'+p.config.shopId,scope=p.f.scope,epoch=p.record.authorityEpoch
  const options={config:p.config,db:p.db,auth:{app:{options:{projectId:p.config.projectId}},
    verifyIdToken:async()=>({uid:'owner',aud:p.config.projectId})},idToken:'owner'}
  const id=n=>'00000000-0000-4000-8000-'+String(n).padStart(12,'0')
  const head=(productId,revision,onHand,operationId=randomUUID())=>p.db.rows.set(base+'/stockBalances/'+productId,
    {schemaVersion:1,datasetId:scope.datasetId,liveEpoch:scope.liveEpoch,authorityEpoch:epoch,onHand,revision,operationId})
  head(id(10),1,'10');head(id(20),2,'20');head(id(30),3,'30')
  p.db.rows.set(p.authority,{...p.record,lastConfirmedSequence:3})
  const read=(snapshotSequence=null,afterProductId=null,limit=2)=>authority.readPrimaryStockSnapshotPage(options,
    {scope,authorityEpoch:epoch,snapshotSequence,afterProductId,limit})
  const first=await read()
  assert.equal(first.snapshotSequence,3);assert.equal(first.done,false);assert.equal(first.nextProductId,id(20))
  assert.deepEqual(first.stockHeads.map(h=>h.productId),[id(10),id(20)])
  const operationId=randomUUID()
  head(id(5),4,'5',operationId)
  p.db.rows.set(base+'/primaryStockProjectionFeed/'+String(4).padStart(16,'0'),
    {schemaVersion:1,datasetId:scope.datasetId,liveEpoch:scope.liveEpoch,checkoutFence:scope.checkoutFence,
      authorityEpoch:epoch,sequence:4,operationId,payloadSha256:'b'.repeat(64),kind:'opening',
      stock:[{productId:id(5),before:'0',after:'5'}]})
  p.db.rows.set(p.authority,{...p.record,lastConfirmedSequence:4})
  const second=await read(first.snapshotSequence,first.nextProductId)
  assert.equal(second.snapshotSequence,3);assert.equal(second.lastConfirmedSequence,4);assert.equal(second.done,true)
  assert.deepEqual(second.stockHeads.map(h=>h.productId),[id(30)])
  const incremental=await authority.readPrimaryProjectionPage(options,{scope,authorityEpoch:epoch,afterSequence:3,limit:20})
  assert.equal(incremental.stockHeads[0].productId,id(5))
  assert.equal(incremental.stockHeads[0].onHand,'5')
  await assert.rejects(read(null,id(20)))
  await assert.rejects(read(5,id(20)))
  await assert.rejects(read(3,id(20),201))
})
test('empty initial snapshot is valid only before any authoritative stock commit',async()=>{
  const p=publicationFixture(),scope=p.f.scope
  const options={config:p.config,db:p.db,auth:{app:{options:{projectId:p.config.projectId}},
    verifyIdToken:async()=>({uid:'owner',aud:p.config.projectId})},idToken:'owner'}
  const read=()=>authority.readPrimaryStockSnapshotPage(options,{scope,authorityEpoch:p.record.authorityEpoch,
    snapshotSequence:null,afterProductId:null,limit:200})
  assert.deepEqual(await read(),{authorityEpoch:p.record.authorityEpoch,snapshotSequence:0,lastConfirmedSequence:0,
    afterProductId:null,nextProductId:null,done:true,stockHeads:[]})
  p.db.rows.set(p.authority,{...p.record,lastConfirmedSequence:1})
  await assert.rejects(read())
})
test('history audience permits own receipt but conceals other cashier and resets after readSales grant',async()=>{
  const p=mediatedSaleFixture()
  await p.call(p.make('submit'));await p.call(p.make('claim','owner'))
  const first=p.signed()
  await p.publish(first)
  const {secondaryRequest,...direct}=p.sale,id=randomUUID()
  const second=p.signed({...direct,saleId:id,cartId:id,cashierUid:'owner',
    lines:[{...direct.lines[0],previousBalance:'8',resultingBalance:'6'}]},2)
  await p.publish(second)
  const scope=p.f.scope,epoch=p.record.authorityEpoch
  const options={config:p.config,db:p.db,auth:{app:{options:{projectId:p.config.projectId}},
    verifyIdToken:async()=>({uid:p.staff,aud:p.config.projectId})},idToken:p.staff}
  const read=(afterSequence=0,audienceKey=null)=>authority.readPrimaryHistoryPage(options,
    {scope,authorityEpoch:epoch,afterSequence,limit:20,audienceKey})
  const restricted=await read()
  assert.equal(restricted.entries[0].payload,first.payload)
  assert.deepEqual(restricted.entries[1],{sequence:2,authorityEpoch:p.record.authorityEpoch,kind:'hidden'})
  assert.equal(restricted.nextSequence,2)
  assert.deepEqual((await read(2,restricted.audienceKey)).entries,[])
  // Android ignores legacy empty/unknown names; the effective audience must match.
  p.db.rows.set(p.base+'/members/'+p.staff,{active:true,role:'staff',permissions:['checkout','']})
  assert.deepEqual((await read(2,restricted.audienceKey)).entries,[])
  p.db.rows.set(p.base+'/members/'+p.staff,{active:true,role:'staff',permissions:['checkout','readSales']})
  await assert.rejects(read(2,restricted.audienceKey))
  const full=await read()
  assert.notEqual(full.audienceKey,restricted.audienceKey)
  assert.equal(full.entries[1].payload,second.payload)
  p.db.rows.set(p.base+'/members/'+p.staff,{active:false,role:'staff',permissions:['checkout','readSales']})
  await assert.rejects(read())
})
test('history preserves stock movements but redacts private buying cost for stock-only members',async()=>{
  const p=movementFixture(),scope=p.f.scope,epoch=p.record.authorityEpoch
  p.db.rows.set(p.membership,{active:true,role:'admin',permissions:[]})
  await p.publish(p.request({...p.arrival,unitCostRupees:'20'}))
  const viewer='stock-viewer'
  p.db.rows.set(p.base+'/members/'+viewer,{active:true,role:'staff',permissions:[]})
  const read=uid=>authority.readPrimaryHistoryPage({config:p.config,db:p.db,auth:{app:{options:{projectId:p.config.projectId}},
    verifyIdToken:async()=>({uid,aud:p.config.projectId})},idToken:uid},{scope,authorityEpoch:epoch,afterSequence:0,limit:20,audienceKey:null})
  const publicEntry=(await read(viewer)).entries[0]
  const publicBody=JSON.parse(publicEntry.payload)
  assert.equal(publicBody.quantity,'3')
  assert.equal(publicBody.unitCostRupees,undefined)
  assert.equal(publicBody.actorUid,undefined)
  assert.equal(createHash('sha256').update(publicEntry.payload).digest('hex'),publicEntry.payloadSha256)
  const adminBody=JSON.parse((await read('owner')).entries[0].payload)
  assert.equal(adminBody.unitCostRupees,'20')
  assert.equal(adminBody.actorUid,undefined)
})
test('claimed request rejects changed cashier, quote, customer, cash, revoked permission and request fingerprint',async()=>{
  const p=mediatedSaleFixture()
  await p.call(p.make('submit'))
  await p.call(p.make('claim','owner'))
  const snapshot=structuredClone(p.db.rows)
  for(const body of [{...p.sale,cashierUid:'owner'},{...p.sale,customer:'Modified'},
    {...p.sale,cashRupees:'101',changeRupees:'51'},
    {...p.sale,secondaryRequest:{...p.sale.secondaryRequest,payloadSha256:'a'.repeat(64)}},
    {...p.sale,lines:[{...p.sale.lines[0],quotedPriceRupees:'26'}],totalRupees:'52',changeRupees:'48'}]){
    await assert.rejects(p.publish(p.signed(body)))
    assert.deepEqual(p.db.rows,snapshot)
  }
  p.db.rows.set(p.base+'/members/'+p.staff,{active:false,role:'staff',permissions:['checkout']})
  await assert.rejects(p.publish())
  assert.equal(p.db.rows.get(p.stock).onHand,'10')
})
test('direct primary sale on the same shared cart settles secondary attempt without a duplicate sale',async()=>{
  const p=mediatedSaleFixture()
  await p.call(p.make('submit'))
  const {secondaryRequest,...direct}=p.sale
  await p.publish(p.signed({...direct,cashierUid:'owner'}))
  const result=await p.call(p.make('status'))
  assert.equal(result.state,'rejected')
  assert.equal(result.rejectionReason,'cart-already-sold')
  assert.equal(result.receipt,undefined)
  assert.deepEqual(result.terminal,{saleId:p.cartId,sequence:1,payloadSha256:p.db.rows.get(p.base+'/sales/'+p.cartId).payloadSha256})
  assert.deepEqual((await p.call(p.make('list','owner',randomUUID()))).requests,[])
  await assert.rejects(p.publish())
  assert.equal(p.db.rows.get(p.stock).onHand,'8')
})

test('first secondary submission after a direct sale recoverably closes only the matching origin cart',async()=>{
  const p=mediatedSaleFixture(),{secondaryRequest,...direct}=p.sale
  const signed=p.signed({...direct,cashierUid:'owner'})
  await p.publish(signed)
  const snapshot=structuredClone(p.db.rows)
  await assert.rejects(p.call(p.make('submit',p.staff,randomUUID(),JSON.stringify({...p.cart,originDeviceId:randomUUID()}))))
  assert.deepEqual(p.db.rows,snapshot)
  await assert.rejects(p.call(p.make('submit',p.staff,randomUUID(),JSON.stringify({...p.cart,cartNumber:'99'}))))
  assert.deepEqual(p.db.rows,snapshot)
  const submit=p.make('submit')
  const rejected=await p.call(submit)
  assert.equal(rejected.state,'rejected')
  assert.equal(rejected.rejectionReason,'cart-already-sold')
  assert.deepEqual(await p.call(submit),rejected)
  const recovered=await p.call(p.make('status'))
  assert.equal(recovered.receipt,undefined)
  assert.deepEqual(recovered.terminal,{saleId:p.cartId,sequence:1,payloadSha256:signed.envelope.payloadSha256})
  assert.deepEqual((await p.call(p.make('list','owner',randomUUID()))).requests,[])
  assert.equal(p.db.rows.get(p.stock).onHand,'8')
})
test('permission revocation after a claim never discards a potentially local sale',async()=>{
  const p=mediatedSaleFixture()
  await p.call(p.make('submit'))
  await p.call(p.make('claim','owner'))
  p.db.rows.set(p.base+'/members/'+p.staff,{active:false,role:'staff',permissions:['checkout']})
  const snapshot=structuredClone(p.db.rows)
  await assert.rejects(p.call(p.make('claim','owner')))
  assert.deepEqual(p.db.rows,snapshot)
  assert.equal((await p.call(p.make('list','owner',randomUUID()))).requests[0].state,'claimed')
  await assert.rejects(p.publish())
  assert.equal(p.db.rows.get(p.stock).onHand,'10')
})
test('already-sold rejection cannot close a cart before a matching server sale commits',async()=>{
  const p=mediatedSaleFixture()
  await p.call(p.make('submit'))
  await p.call(p.make('claim','owner'))
  await assert.rejects(p.call(p.make('reject','owner',p.requestId,'cart-already-sold')))
  assert.equal((await p.call(p.make('status'))).state,'claimed')
  const {secondaryRequest,...direct}=p.sale
  await p.publish(p.signed({...direct,cashierUid:'owner'}))
  const result=await p.call(p.make('status'))
  assert.equal(result.state,'rejected')
  assert.equal(result.terminal.saleId,p.cartId)
  p.db.rows.delete(p.base+'/primaryCartTerminals/'+p.cartId)
  await assert.rejects(p.call(p.make('status')))
})
test('accepted shared cart snapshot must match checkout; pending and confirmed carts cannot be edited',async()=>{
  const p=mediatedSaleFixture(),base=p.base+'/liveGenerations/'+p.f.scope.liveEpoch
  const key='carts-'+p.cartId
  const fields={cartId:p.cartId,number:p.cart.cartNumber,customer:p.cart.customer,editVersion:p.cart.editVersion,
    originDeviceId:p.cart.originDeviceId,originLabel:p.cart.originLabel,lines:p.cart.lines,terminal:false}
  const stamp={editedAtMillis:'1000',counter:'0',actorId:'owner',operationId:randomUUID()}
  const head={recordKey:key,fields,stamps:Object.fromEntries(Object.keys(fields).map(k=>[k,stamp])),deleted:false,dependencies:[]}
  p.db.rows.set(base+'/cartHeads/'+key,{...head,fields:{...fields,editVersion:'9'}})
  await assert.rejects(p.call(p.make('submit')))
  p.db.rows.set(base+'/cartHeads/'+key,head)
  await p.call(p.make('submit'))
  p.db.rows.set(p.membership,{active:true,role:'admin',permissions:[]})
  const edit=()=>({schemaVersion:2,datasetId:p.f.scope.datasetId,epoch:p.f.scope.liveEpoch,operationId:randomUUID(),
    actorUid:'owner',deviceId:randomUUID(),kind:'edit',editedAtMillis:String(Date.now()),counter:'0',
    changes:[{audience:'cart',recordKey:key,fields:{...fields,customer:'Changed',editVersion:'4'},dependencies:[]}]})
  const {processRequest}=await import('../src/process-request.mjs')
  assert.equal((await processRequest(p.db,p.config.shopId,edit())).code,'cart-checkout-pending')
  await p.call(p.make('claim','owner'))
  await p.publish()
  assert.equal((await processRequest(p.db,p.config.shopId,edit())).code,'cart-terminal')
  assert.equal(p.db.rows.get(p.stock).onHand,'8')
})

test('mediated receipt retains the exact original daily draft display label',async()=>{
  const p=mediatedSaleFixture()
  const draftDisplay={version:1,day:'2026-12-29',ordinal:'7'}
  const original=JSON.stringify({...p.cart,draftDisplay})
  await assert.rejects(p.call(p.make('submit',p.staff,p.requestId,JSON.stringify({...p.cart,draftDisplay:{...draftDisplay,day:'2026-02-30'}}))))
  const submitted=await p.call(p.make('submit',p.staff,p.requestId,original))
  await p.call(p.make('claim','owner'))
  const sale={...p.sale,draftDisplay,secondaryRequest:{requestId:p.requestId,payloadSha256:submitted.payloadSha256}}
  await assert.rejects(p.publish(p.signed({...sale,draftDisplay:{...draftDisplay,ordinal:'8'}})))
  await p.publish(p.signed(sale))
  assert.deepEqual(JSON.parse((await p.call(p.make('status'))).receipt.payload).draftDisplay,draftDisplay)
})

function secondaryStockFixture(){
  const p=secondaryRequestFixture()
  const productId=randomUUID(),requestId=randomUUID()
  p.db.rows.set(p.base+'/members/'+p.staff,{active:true,role:'staff',permissions:['checkout','receiveStock','correctStock']})
  p.db.rows.set(p.membership,{active:true,role:'owner',permissions:['receiveStock','correctStock']})
  const arrival={schemaVersion:1,kind:'arrival',operationId:requestId,productId,quantity:'3'}
  const correction={schemaVersion:1,kind:'correction',operationId:requestId,productId,quantity:'6',
    expectedBalance:'10',correctionKind:'PhysicalCount',reason:'Synthetic counted stock'}
  const make=(action,uid=p.staff,id=requestId,payload=action==='submit'?JSON.stringify(arrival):'',key=uid==='owner'?p.f.keys:p.secondary,
    install=uid==='owner'?p.f.device.installationId:p.installationId)=>{
    const envelope={action,scope:p.f.scope,authorityEpoch:p.record.authorityEpoch,installationId:install,actorUid:uid,
      requestId:id,payloadSha256:createHash('sha256').update(payload).digest('hex')}
    return {envelope,payload,signature:sign('sha256',authority.secondaryStockRequestProofBytes(envelope),key.privateKey).toString('base64url')}
  }
  const call=(request,uid=request.envelope.actorUid)=>authority.processSecondaryStockRequest({config:p.config,db:p.db,
    auth:{app:{options:{projectId:p.config.projectId}},verifyIdToken:async()=>({uid,aud:p.config.projectId})},idToken:uid},request)
  return {...p,requestId,productId,arrival,correction,make,call}
}

test('secondary stock command is immutable and submission never changes stock or sequence',async()=>{
  const p=secondaryStockFixture(),submit=p.make('submit')
  const result=await p.call(submit)
  assert.equal(result.state,'pending')
  assert.equal(result.kind,'arrival')
  assert.equal(result.requestId,p.requestId)
  assert.equal(result.payload,undefined)
  assert.equal(p.db.rows.get(p.authority).lastConfirmedSequence,0)
  assert.equal([...p.db.rows.keys()].some(key=>key.includes('/stockBalances/')||key.includes('/stockOperations/')),false)
  const before=structuredClone(p.db.rows)
  assert.deepEqual(await p.call(submit),result)
  await assert.rejects(p.call(p.make('submit',p.staff,p.requestId,JSON.stringify({...p.arrival,quantity:'4'}))))
  await assert.rejects(p.call(p.make('submit',p.staff,randomUUID()))) // operation ID must match request ID
  await assert.rejects(p.call({...p.make('submit'),signature:p.make('submit').signature+'x'}))
  assert.deepEqual(p.db.rows,before)
})

test('stock proof is domain separated and only the selected key can claim or list',async()=>{
  const p=secondaryStockFixture(),submit=p.make('submit')
  const checkoutSignature=sign('sha256',authority.secondaryRequestProofBytes(submit.envelope),p.secondary.privateKey).toString('base64url')
  await assert.rejects(p.call({...submit,signature:checkoutSignature}))
  await p.call(submit)
  await assert.rejects(p.call(p.make('claim')))
  await assert.rejects(p.call(p.make('claim','owner',p.requestId,'',p.secondary,p.installationId)))
  const listed=await p.call(p.make('list','owner',randomUUID()))
  assert.equal(listed.requests.length,1)
  assert.equal(listed.requests[0].payload,undefined)
  const claim=await p.call(p.make('claim','owner'))
  assert.equal(claim.state,'claimed')
  assert.equal(claim.payload,submit.payload)
  assert.equal(claim.requesterUid,p.staff)
  assert.deepEqual(await p.call(p.make('claim','owner')),claim)
  await assert.rejects(p.call(p.make('cancel')))
  assert.equal((await p.call(p.make('status'))).state,'claimed')
  assert.equal(p.db.rows.get(p.authority).lastConfirmedSequence,0)
  await p.call(p.make('reject','owner',p.requestId,'stock-changed'))
  assert.deepEqual((await p.call(p.make('list','owner',randomUUID()))).requests,[])
})

test('correction is exact and stock permission is rechecked before claiming; private cost cannot leak',async()=>{
  const p=secondaryStockFixture()
  await assert.rejects(p.call(p.make('submit',p.staff,p.requestId,JSON.stringify({...p.arrival,unitCostRupees:'20'}))))
  await assert.rejects(p.call(p.make('submit',p.staff,p.requestId,JSON.stringify({...p.correction,expectedBalance:undefined}))))
  const correction=p.make('submit',p.staff,p.requestId,JSON.stringify(p.correction))
  await p.call(correction)
  p.db.rows.set(p.membership,{active:true,role:'staff',permissions:['receiveStock']})
  await assert.rejects(p.call(p.make('claim','owner')))
  assert.equal((await p.call(p.make('status'))).state,'pending')
  p.db.rows.set(p.membership,{active:true,role:'owner',permissions:[]})
  p.db.rows.set(p.base+'/members/'+p.staff,{active:true,role:'staff',permissions:['checkout','receiveStock']})
  const denied=await p.call(p.make('claim','owner'))
  assert.equal(denied.state,'rejected')
  assert.equal(denied.rejectionReason,'permission-denied')
  assert.equal(denied.payload,undefined)
  assert.equal(p.db.rows.get(p.authority).lastConfirmedSequence,0)
})

function mediatedMovementFixture(){
  const p=secondaryStockFixture(),scope=p.f.scope,stock=p.base+'/stockBalances/'+p.productId
  p.db.rows.set(stock,{schemaVersion:1,datasetId:scope.datasetId,liveEpoch:scope.liveEpoch,authorityEpoch:p.record.authorityEpoch,
    onHand:'10',revision:0,operationId:randomUUID()})
  p.db.rows.set(p.base+'/liveGenerations/'+scope.liveEpoch+'/publicHeads/products-'+p.productId,
    {deleted:false,fields:{sku:'BP-'+p.productId.toUpperCase(),archived:false}})
  const submit=p.make('submit')
  const arrival={schemaVersion:1,kind:'arrival',actorUid:p.staff,operationId:p.requestId,productId:p.productId,quantity:'3',
    before:'10',after:'13',recordedAt:'12345',secondaryRequest:{requestId:p.requestId,payloadSha256:submit.envelope.payloadSha256}}
  const signed=(body=arrival,sequence=1)=>{
    const payload=JSON.stringify(body),envelope={...p.envelope,operationId:body.operationId,sequence,
      payloadSha256:createHash('sha256').update(payload).digest('hex')}
    return {envelope,payload,signature:sign('sha256',authorityProofBytes(envelope),p.f.keys.privateKey).toString('base64url')}
  }
  const publish=(request=signed())=>authority.publishPrimaryMovement({config:p.config,db:p.db,
    auth:{app:{options:{projectId:p.config.projectId}},verifyIdToken:async()=>({uid:'owner',aud:p.config.projectId})},idToken:'owner'},request)
  return {...p,stock,submit,movement:arrival,signed,publish}
}
test('mediated stock publication consumes only the exact claimed operation and preserves requester identity',async()=>{
  const p=mediatedMovementFixture()
  await p.call(p.submit)
  const direct={...p.movement,actorUid:'owner'};delete direct.secondaryRequest
  await assert.rejects(p.publish(p.signed(direct))) // reserved request ID, even if primary signs direct
  await assert.rejects(p.publish()) // not claimed
  await p.call(p.make('claim','owner'))
  const changed={...p.movement,quantity:'4',after:'14'}
  await assert.rejects(p.publish(p.signed(changed)))
  assert.equal(p.db.rows.get(p.stock).onHand,'10')
  const committed=await p.publish()
  assert.equal(p.db.rows.get(p.stock).onHand,'13')
  assert.equal(p.db.rows.get(p.authority).lastConfirmedSequence,1)
  const operation=p.db.rows.get(p.base+'/stockOperations/'+p.requestId)
  assert.equal(operation.actorUid,p.staff);assert.equal(operation.executorUid,'owner');assert.equal(operation.requestId,p.requestId)
  assert.deepEqual(await p.publish(),committed)
  assert.equal(p.db.rows.get(p.stock).onHand,'13')
  const status=await p.call(p.make('status'))
  assert.equal(status.state,'confirmed')
  assert.deepEqual(status.confirmation,{operationId:p.requestId,sequence:1,payloadSha256:committed.payloadSha256})
  assert.equal(status.payload,undefined)
  assert.deepEqual((await p.call(p.make('list','owner',randomUUID()))).requests,[])
  await assert.rejects(p.call(p.make('reject','owner',p.requestId,'stock-changed')))
})
test('mediated physical count cannot restore sold units using a stale reviewed balance, and revocation never discards a claim',async()=>{
  const p=mediatedMovementFixture(),submitted=p.make('submit',p.staff,p.requestId,JSON.stringify(p.correction))
  await p.call(submitted);await p.call(p.make('claim','owner'))
  const body={schemaVersion:1,kind:'correction',actorUid:p.staff,operationId:p.requestId,productId:p.productId,
    quantity:'6',before:'9',after:'6',recordedAt:'12345',correctionKind:'PhysicalCount',reason:p.correction.reason,
    secondaryRequest:{requestId:p.requestId,payloadSha256:submitted.envelope.payloadSha256}}
  p.db.rows.set(p.stock,{...p.db.rows.get(p.stock),onHand:'9'})
  await assert.rejects(p.publish(p.signed(body)))
  assert.equal(p.db.rows.get(p.stock).onHand,'9')
  p.db.rows.set(p.stock,{...p.db.rows.get(p.stock),onHand:'10'})
  p.db.rows.set(p.base+'/members/'+p.staff,{active:true,role:'staff',permissions:['checkout']})
  await assert.rejects(p.publish(p.signed({...body,before:'10'})))
  assert.equal(p.db.rows.get(p.stock).onHand,'10')
  assert.equal(p.db.rows.get(p.base+'/primaryStockRequests/'+p.requestId).state,'claimed')
  assert.equal(p.db.rows.get(p.authority).lastConfirmedSequence,0)
})


test('stock request IDs cannot reserve a known shared cart or previous catalog operation',async()=>{
  const p=secondaryStockFixture(),scope=p.f.scope
  for(const path of [p.base+'/primaryCheckoutCartRequests/'+p.requestId,
    p.base+'/liveGenerations/'+scope.liveEpoch+'/cartHeads/carts-'+p.requestId,
    p.base+'/liveGenerations/'+scope.liveEpoch+'/results/'+p.requestId]){
    p.db.rows.set(path,{schemaVersion:1})
    const before=structuredClone(p.db.rows)
    await assert.rejects(p.call(p.make('submit')))
    assert.deepEqual(p.db.rows,before)
    p.db.rows.delete(path)
  }
})

test('stock-only staff can enroll for inventory commands but cannot be designated as checkout primary',async()=>{
  const e=enrollmentFixture(),scope=e.f.scope,path=e.base+'/members/staff'
  e.db.rows.set(path,{active:true,role:'staff',permissions:['receiveStock']})
  const challenge=await beginPrimaryEnrollment({...e.options,idToken:'staff'},{scope,publicKeySpki:e.f.key})
  const enrolled=await e.finish(challenge,{idToken:'staff'})
  assert.equal(enrolled.installationId,e.f.device.installationId)
  assert.equal(e.db.rows.get(e.base+'/checkoutInstallations/'+enrolled.installationId).enrolledUid,'staff')
  await assert.rejects(e.select(enrolled.installationId))
  e.db.rows.set(path,{active:true,role:'staff',permissions:['readSales']})
  await assert.rejects(beginPrimaryEnrollment({...e.options,idToken:'staff'},{scope,publicKeySpki:e.f.key}))
  await assert.rejects(e.finish(challenge,{idToken:'staff'}))
  assert.equal(e.db.rows.has(e.base+'/checkoutAuthority/current'),false)
})

test('bounded stock queue drains every authorized request for a checkout-only primary',async()=>{
  const p=secondaryStockFixture()
  p.db.rows.set(p.membership,{active:true,role:'owner',permissions:[]})
  const corrections=[]
  for(let i=1;i<=25;i++){
    const id=`00000000-0000-4000-8000-${String(i).padStart(12,'0')}`
    corrections.push(id)
    await p.call(p.make('submit',p.staff,id,JSON.stringify({...p.correction,operationId:id})))
  }
  const arrival='ffffffff-ffff-4fff-8fff-ffffffffffff'
  await p.call(p.make('submit',p.staff,arrival,JSON.stringify({...p.arrival,operationId:arrival})))
  const first=await p.call(p.make('list','owner',randomUUID()))
  assert.deepEqual(first.requests.map(r=>r.requestId),corrections.slice(0,20))
  assert.ok(first.requests.every(r=>r.payload===undefined))
  for(const id of corrections.slice(0,20)){
    await p.call(p.make('claim','owner',id))
    await p.call(p.make('reject','owner',id,'stock-changed'))
  }
  const second=await p.call(p.make('list','owner',randomUUID()))
  assert.deepEqual(second.requests.map(r=>r.requestId),[...corrections.slice(20),arrival])
  p.db.rows.set(p.membership,{active:true,role:'staff',permissions:['receiveStock','correctStock']})
  await assert.rejects(p.call(p.make('list','owner',randomUUID())))
  await assert.rejects(p.call(p.make('claim','owner',arrival)))
  assert.equal(p.db.rows.get(p.authority).lastConfirmedSequence,0)
})

test('private-cost arrivals become eligible for an Owner only through redacted claims',async()=>{
  const p=secondaryStockFixture()
  p.db.rows.set(p.base+'/members/'+p.staff,{active:true,role:'admin',permissions:[]})
  p.db.rows.set(p.membership,{active:true,role:'owner',permissions:['receiveStock']})
  const privateIds=[]
  for(let i=1;i<=22;i++){
    const id=`00000000-0000-4000-8000-${String(i).padStart(12,'0')}`
    privateIds.push(id)
    await p.call(p.make('submit',p.staff,id,JSON.stringify({...p.arrival,operationId:id,unitCostRupees:'41'})))
  }
  const publicId='ffffffff-ffff-4fff-8fff-ffffffffffff'
  await p.call(p.make('submit',p.staff,publicId,JSON.stringify({...p.arrival,operationId:publicId})))
  const result=await p.call(p.make('list','owner',randomUUID()))
  assert.deepEqual(result.requests.map(r=>r.requestId),privateIds.slice(0,20))
  assert.ok(result.requests.every(r=>r.payload===undefined&&r.unitCostRupees===undefined))
  const claimed=await p.call(p.make('claim','owner',privateIds[0]))
  assert.equal(JSON.parse(claimed.payload).unitCostRupees,undefined)
  assert.equal(claimed.executionPayloadSha256,createHash('sha256').update(claimed.payload).digest('hex'))
  assert.notEqual(claimed.executionPayloadSha256,claimed.payloadSha256)
  assert.deepEqual(await p.call(p.make('claim','owner',privateIds[0])),claimed)
  p.db.rows.set(p.membership,{active:true,role:'admin',permissions:[]})
  // A new login on the same selected phone must receive the same execution bytes.
  assert.deepEqual(await p.call(p.make('claim','owner',privateIds[0])),claimed)
})

test('checkout and stock request namespaces reject a common request ID before either can be claimed',async()=>{
  for(const stockFirst of [true,false]){
    const p=secondaryStockFixture()
    const payload=JSON.stringify(p.cart),envelope={action:'submit',scope:p.f.scope,authorityEpoch:p.record.authorityEpoch,
      installationId:p.installationId,actorUid:p.staff,requestId:p.requestId,
      payloadSha256:createHash('sha256').update(payload).digest('hex')}
    const checkout={envelope,payload,signature:sign('sha256',authority.secondaryRequestProofBytes(envelope),p.secondary.privateKey).toString('base64url')}
    const checkoutCall=()=>authority.processSecondaryCheckoutRequest({config:p.config,db:p.db,
      auth:{app:{options:{projectId:p.config.projectId}},verifyIdToken:async()=>({uid:p.staff,aud:p.config.projectId})},idToken:p.staff},checkout)
    const stockCall=()=>p.call(p.make('submit'))
    await (stockFirst?stockCall():checkoutCall())
    const before=structuredClone(p.db.rows)
    await assert.rejects(stockFirst?checkoutCall():stockCall())
    assert.deepEqual(p.db.rows,before)
  }
})


test('a stock request reserving a cart ID prevents a later checkout from using that cart',async()=>{
  const p=secondaryStockFixture()
  await p.call(p.make('submit'))
  const payload=JSON.stringify({...p.cart,cartId:p.requestId}),envelope={action:'submit',scope:p.f.scope,authorityEpoch:p.record.authorityEpoch,
    installationId:p.installationId,actorUid:p.staff,requestId:randomUUID(),payloadSha256:createHash('sha256').update(payload).digest('hex')}
  const checkout={envelope,payload,signature:sign('sha256',authority.secondaryRequestProofBytes(envelope),p.secondary.privateKey).toString('base64url')}
  const before=structuredClone(p.db.rows)
  await assert.rejects(authority.processSecondaryCheckoutRequest({config:p.config,db:p.db,
    auth:{app:{options:{projectId:p.config.projectId}},verifyIdToken:async()=>({uid:p.staff,aud:p.config.projectId})},idToken:p.staff},checkout))
  assert.deepEqual(p.db.rows,before)
})


test('redacted private arrival preserves Admin history without exposing cost to the selected Owner',async()=>{
  const p=mediatedMovementFixture()
  p.db.rows.set(p.base+'/members/'+p.staff,{active:true,role:'admin',permissions:[]})
  const original=JSON.stringify({...p.arrival,unitCostRupees:'41'})
  const submitted=await p.call(p.make('submit',p.staff,p.requestId,original))
  const claim=await p.call(p.make('claim','owner'))
  assert.equal(claim.payloadSha256,submitted.payloadSha256)
  assert.equal(JSON.parse(claim.payload).unitCostRupees,undefined)
  assert.equal(claim.executionPayloadSha256,createHash('sha256').update(claim.payload).digest('hex'))
  const movement={...p.movement,secondaryRequest:{requestId:p.requestId,payloadSha256:submitted.payloadSha256,
    executionPayloadSha256:claim.executionPayloadSha256}}
  await assert.rejects(p.publish(p.signed({...movement,secondaryRequest:{...movement.secondaryRequest,executionPayloadSha256:'b'.repeat(64)}})))
  await assert.rejects(p.publish(p.signed({...movement,unitCostRupees:'41'})))
  const receipt=await p.publish(p.signed(movement))
  assert.equal(p.db.rows.get(p.stock).onHand,'13')
  const op=p.db.rows.get(p.base+'/stockOperations/'+p.requestId)
  assert.equal(JSON.parse(op.payloadJson).unitCostRupees,undefined)
  assert.equal(op.privateCostIncluded,true)
  assert.equal(op.privateCostSeparate,true)
  const privatePath=p.base+'/primaryStockPrivateCosts/'+p.requestId
  const secret=p.db.rows.get(privatePath)
  assert.equal(JSON.parse(secret.originalPayloadJson).unitCostRupees,'41')
  assert.equal(secret.movementPayloadSha256,receipt.payloadSha256)
  assert.deepEqual(await p.publish(p.signed(movement)),receipt)
  const status=await p.call(p.make('status',p.staff))
  assert.equal(status.state,'confirmed');assert.equal(status.payload,undefined)
  const history=uid=>authority.readPrimaryHistoryPage({config:p.config,db:p.db,
    auth:{app:{options:{projectId:p.config.projectId}},verifyIdToken:async()=>({uid,aud:p.config.projectId})},idToken:uid},
    {scope:p.f.scope,authorityEpoch:p.record.authorityEpoch,afterSequence:0,limit:20,audienceKey:null})
  assert.equal(JSON.parse((await history('owner')).entries[0].payload).unitCostRupees,undefined)
  assert.equal(JSON.parse((await history(p.staff)).entries[0].payload).unitCostRupees,'41')
  p.db.rows.set(privatePath,{...secret,originalPayloadJson:JSON.stringify({...p.arrival,unitCostRupees:'42'})})
  await assert.rejects(history(p.staff))
  await assert.rejects(p.publish(p.signed(movement)))
  assert.equal(p.db.rows.get(p.stock).onHand,'13')
})

test('a demoted original Admin cannot publish a previously claimed private arrival',async()=>{
  const p=mediatedMovementFixture()
  p.db.rows.set(p.base+'/members/'+p.staff,{active:true,role:'admin',permissions:[]})
  const submitted=await p.call(p.make('submit',p.staff,p.requestId,JSON.stringify({...p.arrival,unitCostRupees:'0'})))
  const claim=await p.call(p.make('claim','owner'))
  p.db.rows.set(p.base+'/members/'+p.staff,{active:true,role:'staff',permissions:['receiveStock']})
  const movement={...p.movement,secondaryRequest:{requestId:p.requestId,payloadSha256:submitted.payloadSha256,
    executionPayloadSha256:claim.executionPayloadSha256}}
  await assert.rejects(p.publish(p.signed(movement)))
  assert.equal(p.db.rows.get(p.stock).onHand,'10')
  assert.equal(p.db.rows.has(p.base+'/primaryStockPrivateCosts/'+p.requestId),false)
  assert.equal(p.db.rows.get(p.base+'/primaryStockRequests/'+p.requestId).state,'claimed')
})

test('selected checkout-only Owner executes only an exact separately authorized stock request',async()=>{
  const p=mediatedMovementFixture()
  p.db.rows.set(p.membership,{active:true,role:'owner',permissions:[]})
  const direct={...p.movement,actorUid:'owner',operationId:randomUUID()};delete direct.secondaryRequest
  await assert.rejects(p.publish(p.signed(direct)))
  await p.call(p.submit)
  await assert.rejects(p.publish()) // request not yet claimed
  const listed=await p.call(p.make('list','owner',randomUUID()))
  assert.deepEqual(listed.requests.map(r=>r.requestId),[p.requestId])
  await p.call(p.make('claim','owner'))
  await assert.rejects(p.publish(p.signed({...p.movement,quantity:'4',after:'14'})))
  assert.equal(p.db.rows.get(p.stock).onHand,'10')
  const confirmation=await p.publish()
  assert.equal(p.db.rows.get(p.stock).onHand,'13')
  assert.deepEqual(await p.publish(),confirmation)
  assert.equal(p.db.rows.get(p.base+'/stockOperations/'+p.requestId).actorUid,p.staff)
  assert.equal(p.db.rows.get(p.base+'/stockOperations/'+p.requestId).executorUid,'owner')
})

function privatePriceFixture(){
  const p=mediatedMovementFixture(),scope=p.f.scope,generation=p.base+'/liveGenerations/'+scope.liveEpoch
  const categoryId=randomUUID(),category='categories-'+categoryId,key='products-'+p.productId,privateKey='productCosts-'+p.productId
  const fields={title:'Synthetic part',sku:'BP-'+p.productId.toUpperCase(),description:'',priceRupees:'25',threshold:null,
    archived:false,categoryAttributes:{categoryId,attributes:{}}}
  p.db.rows.set(generation+'/publicHeads/'+category,{recordKey:category,deleted:false,fields:{name:'Synthetic category',position:'0'},stamps:{},dependencies:[]})
  p.db.rows.set(generation+'/publicHeads/'+key,{recordKey:key,deleted:false,fields,stamps:{},dependencies:[category]})
  p.db.rows.set(p.base+'/members/'+p.staff,{active:true,role:'admin',permissions:[]})
  p.db.rows.set(p.membership,{active:true,role:'owner',permissions:[]})
  return {...p,generation,key,privateKey}
}
test('a signed Admin arrival price updates only its private LWW head atomically with the public movement',async()=>{
  const p=privatePriceFixture()
  const costStamp={editedAtMillis:String(Date.now()-2000),counter:'0'}
  const original=JSON.stringify({...p.arrival,unitCostRupees:'0',costStamp})
  const submit=await p.call(p.make('submit',p.staff,p.requestId,original))
  const claim=await p.call(p.make('claim','owner'))
  assert.equal(JSON.parse(claim.payload).unitCostRupees,undefined)
  assert.equal(JSON.parse(claim.payload).costStamp,undefined)
  const movement={...p.movement,secondaryRequest:{requestId:p.requestId,payloadSha256:submit.payloadSha256,
    executionPayloadSha256:claim.executionPayloadSha256}}
  const result=await p.publish(p.signed(movement))
  const cost=p.db.rows.get(p.generation+'/privateHeads/'+p.privateKey)
  assert.equal(cost.fields.buyingPrice,'0')
  assert.deepEqual(cost.stamps.buyingPrice,{...costStamp,actorId:p.staff,operationId:p.requestId})
  assert.equal(p.db.rows.get(p.stock).onHand,'13')
  assert.equal(p.db.rows.get(p.generation+'/results/'+p.requestId).actorUid,p.staff)
  const after=structuredClone(p.db.rows)
  assert.deepEqual(await p.publish(p.signed(movement)),result)
  assert.deepEqual(p.db.rows,after)
})

test('a delayed arrival never overwrites newer Admin metadata and the reserved ID cannot be stolen',async()=>{
  const {processRequest}=await import('../src/process-request.mjs')
  const p=privatePriceFixture(),now=Date.now()
  const original=JSON.stringify({...p.arrival,unitCostRupees:'41',costStamp:{editedAtMillis:String(now-5000),counter:'0'}})
  const submitted=await p.call(p.make('submit',p.staff,p.requestId,original))
  const edit={schemaVersion:2,datasetId:p.f.scope.datasetId,epoch:p.f.scope.liveEpoch,operationId:p.requestId,
    actorUid:p.staff,deviceId:p.installationId,kind:'edit',editedAtMillis:String(now),counter:'0',
    changes:[{audience:'private',recordKey:p.privateKey,fields:{buyingPrice:'99'},dependencies:[p.key]}]}
  assert.equal((await processRequest(p.db,p.config.shopId,edit)).code,'primary-stock-request-reserved')
  assert.equal(p.db.rows.has(p.generation+'/results/'+p.requestId),false)
  const newer={...edit,operationId:randomUUID()}
  assert.equal((await processRequest(p.db,p.config.shopId,newer)).status,'applied')
  const claim=await p.call(p.make('claim','owner'))
  const movement={...p.movement,secondaryRequest:{requestId:p.requestId,payloadSha256:submitted.payloadSha256,
    executionPayloadSha256:claim.executionPayloadSha256}}
  await p.publish(p.signed(movement))
  assert.equal(p.db.rows.get(p.generation+'/privateHeads/'+p.privateKey).fields.buyingPrice,'99')
  assert.equal(p.db.rows.get(p.generation+'/results/'+p.requestId).status,'superseded')
  assert.equal(p.db.rows.get(p.stock).onHand,'13')
  assert.equal(JSON.parse(p.db.rows.get(p.base+'/primaryStockPrivateCosts/'+p.requestId).originalPayloadJson).unitCostRupees,'41')
  assert.equal((await p.call(p.make('status',p.staff))).state,'confirmed')
  p.db.rows.delete(p.generation+'/results/'+p.requestId)
  await assert.rejects(p.call(p.make('status',p.staff)))
  await assert.rejects(p.publish(p.signed(movement)))
  assert.equal(p.db.rows.get(p.stock).onHand,'13')
})

test('private cost stamp cannot be forged by a stock-only requester or added without cost',async()=>{
  const p=secondaryStockFixture(),stamp={editedAtMillis:String(Date.now()),counter:'0'}
  for(const body of [{...p.arrival,costStamp:stamp},{...p.arrival,unitCostRupees:'1',costStamp:stamp},
    {...p.arrival,unitCostRupees:'1',costStamp:{...stamp,actorUid:'owner'}},
    {...p.arrival,unitCostRupees:'1',costStamp:{...stamp,editedAtMillis:String(Date.now()+600000)}}]){
    await assert.rejects(p.call(p.make('submit',p.staff,p.requestId,JSON.stringify(body))))
  }
  p.db.rows.set(p.base+'/members/'+p.staff,{active:true,role:'admin',permissions:[]})
  await assert.rejects(p.call(p.make('submit',p.staff,p.requestId,JSON.stringify({...p.arrival,costStamp:stamp}))))
  assert.equal(p.db.rows.has(p.base+'/primaryStockRequests/'+p.requestId),false)
})

function mediatedCatalogFixture(){
  const p=privatePriceFixture()
  const path=p.generation+'/publicHeads/'+p.key
  const head=p.db.rows.get(path),stamp={editedAtMillis:'1000',counter:'0',actorId:'owner',operationId:randomUUID()}
  p.db.rows.set(path,{...head,stamps:Object.fromEntries(Object.keys(head.fields).map(k=>[k,stamp]))})
  p.db.rows.set(p.generation+'/publicRecords/'+p.key,head.fields)
  const intent=(kind,id=p.requestId,productId=p.productId)=>({schemaVersion:1,kind,operationId:id,productId})
  const command=(kind,id=p.requestId,productId=p.productId,actor=p.staff)=>({schemaVersion:2,datasetId:p.f.scope.datasetId,
    epoch:p.f.scope.liveEpoch,operationId:id,actorUid:actor,deviceId:p.f.device.installationId,kind:kind==='archive'?'edit':kind,
    editedAtMillis:String(Date.now()),counter:'0',changes:[{audience:'public',recordKey:'products-'+productId,
      fields:kind==='archive'?{archived:true}:{},dependencies:[]}]})
  const signCatalog=(catalog,hash,sequence=1)=>{
    const payload=JSON.stringify({schemaVersion:1,kind:'catalog-stock',actorUid:catalog.actorUid,operationId:catalog.operationId,
      catalog,secondaryRequest:{requestId:catalog.operationId,payloadSha256:hash}})
    const envelope={...p.envelope,operationId:catalog.operationId,sequence,payloadSha256:createHash('sha256').update(payload).digest('hex')}
    return {envelope,payload,signature:sign('sha256',authorityProofBytes(envelope),p.f.keys.privateKey).toString('base64url')}
  }
  const publishCatalog=request=>authority.publishPrimaryCatalog({config:p.config,db:p.db,
    auth:{app:{options:{projectId:p.f.scope.projectId}},verifyIdToken:async()=>({uid:'owner',aud:p.f.scope.projectId})},idToken:'owner'},request)
  return {...p,path,intent,command,signCatalog,publishCatalog}
}
test('checkout-only primary publishes an exact authorized secondary delete and retains stock',async()=>{
  const p=mediatedCatalogFixture(),body=p.intent('delete'),catalog=p.command('delete')
  p.db.rows.set(p.base+'/members/'+p.staff,{active:true,role:'staff',permissions:['editProducts']})
  const submitted=await p.call(p.make('submit',p.staff,p.requestId,JSON.stringify(body)))
  assert.equal(submitted.kind,'delete')
  assert.equal(p.db.rows.get(p.path).deleted,false)
  const signed=p.signCatalog(catalog,submitted.payloadSha256)
  await assert.rejects(p.publishCatalog(signed))
  const claim=await p.call(p.make('claim','owner'))
  assert.deepEqual(JSON.parse(claim.payload),body)
  await assert.rejects(p.publishCatalog(p.signCatalog(p.command('restore'),submitted.payloadSha256)))
  const result=await p.publishCatalog(signed)
  assert.equal(p.db.rows.get(p.path).deleted,true)
  assert.equal(p.db.rows.get(p.stock).onHand,'10')
  assert.equal(p.db.rows.get(p.authority).lastConfirmedSequence,1)
  const record=p.db.rows.get(p.base+'/stockOperations/'+p.requestId)
  assert.equal(record.actorUid,p.staff);assert.equal(record.executorUid,'owner')
  assert.deepEqual(await p.publishCatalog(signed),result)
  const status=await p.call(p.make('status',p.staff))
  assert.equal(status.state,'confirmed')
  assert.deepEqual(status.confirmation,{operationId:p.requestId,sequence:1,payloadSha256:result.payloadSha256})
})

test('secondary catalog restore requires Admin and a claimed lifecycle never changes quantity',async()=>{
  const p=mediatedCatalogFixture(),body=p.intent('restore')
  p.db.rows.set(p.path,{...p.db.rows.get(p.path),deleted:true})
  p.db.rows.delete(p.generation+'/publicRecords/'+p.key)
  p.db.rows.set(p.base+'/members/'+p.staff,{active:true,role:'staff',permissions:['editProducts']})
  await assert.rejects(p.call(p.make('submit',p.staff,p.requestId,JSON.stringify(body))))
  p.db.rows.set(p.base+'/members/'+p.staff,{active:true,role:'admin',permissions:[]})
  const submitted=await p.call(p.make('submit',p.staff,p.requestId,JSON.stringify(body)))
  await p.call(p.make('claim','owner'))
  const signed=p.signCatalog(p.command('restore'),submitted.payloadSha256)
  p.db.rows.set(p.base+'/members/'+p.staff,{active:true,role:'staff',permissions:['editProducts']})
  await assert.rejects(p.publishCatalog(signed))
  assert.equal(p.db.rows.get(p.path).deleted,true)
  assert.equal(p.db.rows.get(p.stock).onHand,'10')
  p.db.rows.set(p.base+'/members/'+p.staff,{active:true,role:'admin',permissions:[]})
  await p.publishCatalog(signed)
  assert.equal(p.db.rows.get(p.path).deleted,false)
  assert.equal(p.db.rows.get(p.stock).onHand,'10')
})

test('claimed secondary archive requires zero stock and rejects tampered product or operation',async()=>{
  const p=mediatedCatalogFixture(),body=p.intent('archive')
  const submitted=await p.call(p.make('submit',p.staff,p.requestId,JSON.stringify(body)))
  await p.call(p.make('claim','owner'))
  const command=p.command('archive'),signed=p.signCatalog(command,submitted.payloadSha256)
  await assert.rejects(p.publishCatalog(signed))
  assert.equal(p.db.rows.get(p.stock).onHand,'10')
  await assert.rejects(p.publishCatalog(p.signCatalog(p.command('archive',p.requestId,randomUUID()),submitted.payloadSha256)))
  await assert.rejects(p.publishCatalog(p.signCatalog({...command,changes:[{...command.changes[0],fields:{archived:true,title:'changed'}}]},submitted.payloadSha256)))
  p.db.rows.set(p.stock,{...p.db.rows.get(p.stock),onHand:'0'})
  await p.publishCatalog(signed)
  assert.equal(p.db.rows.get(p.path).fields.archived,true)
  assert.equal(p.db.rows.get(p.stock).onHand,'0')
  assert.equal((await p.call(p.make('status',p.staff))).state,'confirmed')
  p.db.rows.delete(p.generation+'/results/'+p.requestId)
  await assert.rejects(p.call(p.make('status',p.staff)))
})

test('a direct primary catalog operation cannot steal a pending checkout operation ID',async()=>{
  const p=catalogFixture()
  p.db.rows.set(p.base+'/primaryCheckoutRequests/'+p.opening.operationId,{state:'pending'})
  await assert.rejects(p.publish(p.signed(p.opening)))
  assert.equal(p.db.rows.has(p.stock),false)
  assert.equal(p.db.rows.get(p.authority).lastConfirmedSequence,0)
})

function mediatedOpeningFixture(){
  const p=secondaryStockFixture(),scope=p.f.scope,generation=p.base+'/liveGenerations/'+scope.liveEpoch
  const categoryId=randomUUID(),category='categories-'+categoryId,productId=p.requestId,key='products-'+productId
  const now=Date.now()-1000,stamp={editedAtMillis:'1000',counter:'0',actorId:'owner',operationId:randomUUID()}
  p.db.rows.set(generation+'/publicHeads/'+category,{recordKey:category,deleted:false,fields:{name:'Synthetic category',position:'0'},
    stamps:{name:stamp,position:stamp},dependencies:[]})
  p.db.rows.set(p.base+'/members/'+p.staff,{active:true,role:'admin',permissions:[]})
  p.db.rows.set(p.membership,{active:true,role:'owner',permissions:[]})
  const catalog={schemaVersion:2,datasetId:scope.datasetId,epoch:scope.liveEpoch,operationId:p.requestId,
    actorUid:p.staff,deviceId:p.installationId,kind:'create-product',editedAtMillis:String(now),counter:'0',
    changes:[{audience:'public',recordKey:key,fields:{title:'Synthetic delegated opening',sku:'BP-'+productId.toUpperCase(),
      description:'',priceRupees:'25',threshold:null,archived:false,categoryAttributes:{categoryId,attributes:{}},
      openingStock:{quantity:'10',recordedAtMillis:String(now)}},dependencies:[category]}]}
  const intent={schemaVersion:1,kind:'opening',operationId:p.requestId,productId,catalog,unitCostRupees:'0'}
  const signCatalog=(body,sequence=1)=>{
    const payload=JSON.stringify(body),envelope={...p.envelope,operationId:body.operationId,sequence,
      payloadSha256:createHash('sha256').update(payload).digest('hex')}
    return {envelope,payload,signature:sign('sha256',authorityProofBytes(envelope),p.f.keys.privateKey).toString('base64url')}
  }
  const publishCatalog=request=>authority.publishPrimaryCatalog({config:p.config,db:p.db,
    auth:{app:{options:{projectId:scope.projectId}},verifyIdToken:async()=>({uid:'owner',aud:scope.projectId})},idToken:'owner'},request)
  return {...p,productId,key,generation,catalog,intent,signCatalog,publishCatalog,stock:p.base+'/stockBalances/'+productId}
}
test('secondary Admin opening preserves exact catalog and private zero cost in one primary transaction',async()=>{
  const p=mediatedOpeningFixture()
  const submitted=await p.call(p.make('submit',p.staff,p.requestId,JSON.stringify(p.intent)))
  assert.equal(submitted.kind,'opening')
  assert.equal(p.db.rows.has(p.stock),false)
  const claim=await p.call(p.make('claim','owner'))
  assert.deepEqual(JSON.parse(claim.payload),(({unitCostRupees,...publicIntent})=>publicIntent)(p.intent))
  const body={schemaVersion:1,kind:'catalog-stock',actorUid:p.staff,operationId:p.requestId,catalog:p.catalog,
    secondaryRequest:{requestId:p.requestId,payloadSha256:submitted.payloadSha256,executionPayloadSha256:claim.executionPayloadSha256}}
  const forged=structuredClone(body);forged.catalog.changes[0].fields.openingStock.quantity='11'
  await assert.rejects(p.publishCatalog(p.signCatalog(forged)))
  const request=p.signCatalog(body),result=await p.publishCatalog(request)
  assert.equal(p.db.rows.get(p.stock).onHand,'10')
  assert.equal(p.db.rows.get(p.generation+'/publicHeads/'+p.key).fields.title,'Synthetic delegated opening')
  assert.equal(p.db.rows.get(p.generation+'/privateHeads/productCosts-'+p.productId).fields.buyingPrice,'0')
  assert.equal(p.db.rows.get(p.generation+'/privateHeads/openingCosts-'+p.productId).fields.buyingPrice,'0')
  assert.equal(p.db.rows.get(p.base+'/stockOperations/'+p.requestId).actorUid,p.staff)
  assert.equal(p.db.rows.get(p.base+'/stockOperations/'+p.requestId).executorUid,'owner')
  const after=structuredClone(p.db.rows)
  assert.deepEqual(await p.publishCatalog(request),result)
  assert.deepEqual(p.db.rows,after)
  assert.equal((await p.call(p.make('status',p.staff))).state,'confirmed')
})

test('secondary opening requires exact original actor/scope and Admin-only private price',async()=>{
  const p=mediatedOpeningFixture(),raw=p.intent
  p.db.rows.set(p.base+'/members/'+p.staff,{active:true,role:'staff',permissions:['editProducts']})
  await assert.rejects(p.call(p.make('submit',p.staff,p.requestId,JSON.stringify(raw))))
  const {unitCostRupees,...publicIntent}=raw
  for(const catalog of [{...p.catalog,actorUid:'owner'},{...p.catalog,epoch:randomUUID()},
    {...p.catalog,datasetId:randomUUID()}]){
    await assert.rejects(p.call(p.make('submit',p.staff,p.requestId,JSON.stringify({...publicIntent,catalog}))))
  }
  const submitted=await p.call(p.make('submit',p.staff,p.requestId,JSON.stringify(publicIntent)))
  const claim=await p.call(p.make('claim','owner'))
  assert.equal(claim.executionPayloadSha256,undefined)
  const body={schemaVersion:1,kind:'catalog-stock',actorUid:p.staff,operationId:p.requestId,catalog:p.catalog,
    secondaryRequest:{requestId:p.requestId,payloadSha256:submitted.payloadSha256}}
  await p.publishCatalog(p.signCatalog(body))
  assert.equal(p.db.rows.get(p.stock).onHand,'10')
  assert.equal(p.db.rows.has(p.generation+'/privateHeads/productCosts-'+p.productId),false)
  assert.equal((await p.call(p.make('status',p.staff))).state,'confirmed')
})

test('zero opening stock retains current Admin price but creates no historical opening cost',async()=>{
  const p=mediatedOpeningFixture()
  p.catalog.changes[0].fields.openingStock.quantity='0'
  const submitted=await p.call(p.make('submit',p.staff,p.requestId,JSON.stringify(p.intent)))
  const claim=await p.call(p.make('claim','owner'))
  const body={schemaVersion:1,kind:'catalog-stock',actorUid:p.staff,operationId:p.requestId,catalog:p.catalog,
    secondaryRequest:{requestId:p.requestId,payloadSha256:submitted.payloadSha256,executionPayloadSha256:claim.executionPayloadSha256}}
  const request=p.signCatalog(body)
  await p.publishCatalog(request)
  assert.equal(p.db.rows.get(p.stock).onHand,'0')
  assert.equal(p.db.rows.get(p.generation+'/privateHeads/productCosts-'+p.productId).fields.buyingPrice,'0')
  assert.equal(p.db.rows.has(p.generation+'/privateHeads/openingCosts-'+p.productId),false)
  const path=p.base+'/primaryStockPrivateCosts/'+p.requestId
  p.db.rows.set(path,{...p.db.rows.get(path),requesterUid:'wrong'})
  await assert.rejects(p.call(p.make('status',p.staff)))
  await assert.rejects(p.publishCatalog(request))
})

test('missing opening dependency rolls back public stock and private costs together',async()=>{
  const p=mediatedOpeningFixture(),category=p.catalog.changes[0].dependencies[0]
  p.db.rows.delete(p.generation+'/publicHeads/'+category)
  const submitted=await p.call(p.make('submit',p.staff,p.requestId,JSON.stringify(p.intent)))
  const claim=await p.call(p.make('claim','owner'))
  const body={schemaVersion:1,kind:'catalog-stock',actorUid:p.staff,operationId:p.requestId,catalog:p.catalog,
    secondaryRequest:{requestId:p.requestId,payloadSha256:submitted.payloadSha256,executionPayloadSha256:claim.executionPayloadSha256}}
  const before=structuredClone(p.db.rows)
  await assert.rejects(p.publishCatalog(p.signCatalog(body)))
  assert.deepEqual(p.db.rows,before)
})

test('secondary opening can include its own custom fields but not unrelated shared metadata',async()=>{
  const p=mediatedOpeningFixture(),def=randomUUID(),option=randomUUID(),product=p.catalog.changes[0],
    categoryId=product.fields.categoryAttributes.categoryId
  product.fields.categoryAttributes.attributes={[def]:{choices:[option]}}
  product.dependencies.push('attributes-'+def,'options-'+option)
  p.catalog.changes.push({audience:'public',recordKey:'attributes-'+def,
    fields:{owner:{categoryId,productId:p.productId},name:'Variant',type:'SingleChoice',required:true,unit:'',retired:false},
    dependencies:['categories-'+categoryId,'products-'+p.productId]},
  {audience:'public',recordKey:'options-'+option,fields:{definitionId:def,name:'A',retired:false},dependencies:['attributes-'+def]})
  const forged=structuredClone(p.intent)
  forged.catalog.changes[1].fields.owner.productId=null
  await assert.rejects(p.call(p.make('submit',p.staff,p.requestId,JSON.stringify(forged))))
  const submitted=await p.call(p.make('submit',p.staff,p.requestId,JSON.stringify(p.intent)))
  const claim=await p.call(p.make('claim','owner'))
  const body={schemaVersion:1,kind:'catalog-stock',actorUid:p.staff,operationId:p.requestId,catalog:p.catalog,
    secondaryRequest:{requestId:p.requestId,payloadSha256:submitted.payloadSha256,executionPayloadSha256:claim.executionPayloadSha256}}
  await p.publishCatalog(p.signCatalog(body))
  assert.equal(p.db.rows.get(p.generation+'/publicHeads/attributes-'+def).fields.owner.productId,p.productId)
  assert.deepEqual(p.db.rows.get(p.generation+'/publicHeads/'+p.key).fields.categoryAttributes.attributes[def],{choices:[option]})
  assert.equal(p.db.rows.get(p.generation+'/privateHeads/productCosts-'+p.productId).fields.buyingPrice,'0')
})
test('authority epochs share one sequence; new signed writer can use untouched old head and history preserves original epochs',async()=>{
  const p=movementFixture(),scope=p.f.scope,priorEpoch=p.record.authorityEpoch,nextEpoch=priorEpoch+1
  const first=p.request();await p.publish(first)
  const newKey=p.f.other.publicKey.export({type:'spki',format:'der'}).toString('base64url')
  const nextInstallation=readDeviceKey(newKey).installationId
  // Explicit synthetic authority handoff: recovery transition itself is tested separately.
  p.db.rows.set(p.authority,{...p.db.rows.get(p.authority),authorityEpoch:nextEpoch,primaryInstallationId:nextInstallation,
    publicKeySpki:newKey,lastConfirmedSequence:1})
  assert.equal(p.db.rows.get(p.stock).authorityEpoch,priorEpoch)
  const options={config:p.config,db:p.db,auth:{app:{options:{projectId:p.config.projectId}},
    verifyIdToken:async()=>({uid:'owner',aud:p.config.projectId})},idToken:'owner'}
  const snapshot=()=>authority.readPrimaryStockSnapshotPage(options,{scope,authorityEpoch:nextEpoch,
    snapshotSequence:null,afterProductId:null,limit:200})
  assert.equal((await snapshot()).stockHeads[0].authorityEpoch,nextEpoch) // read-only re-fence, no server rewrite
  assert.equal(p.db.rows.get(p.stock).authorityEpoch,priorEpoch)
  const base=p.request(p.correction,2),envelope={...base.envelope,authorityEpoch:nextEpoch,installationId:nextInstallation}
  const next={...base,envelope,signature:sign('sha256',authorityProofBytes(envelope),p.f.other.privateKey).toString('base64url')}
  await assert.rejects(p.publish(base))
  await p.publish(next)
  assert.equal(p.db.rows.get(p.stock).authorityEpoch,nextEpoch)
  assert.equal(p.db.rows.get(p.stock).onHand,'11')
  assert.equal(p.db.rows.get(p.authority).lastConfirmedSequence,2)
  const projection=await authority.readPrimaryProjectionPage(options,{scope,authorityEpoch:nextEpoch,afterSequence:0,limit:20})
  assert.deepEqual(projection.entries.map(e=>e.sequence),[1,2]);assert.equal(projection.stockHeads[0].onHand,'11')
  const history=await authority.readPrimaryHistoryPage(options,{scope,authorityEpoch:nextEpoch,afterSequence:0,limit:20,audienceKey:null})
  assert.deepEqual(history.entries.map(e=>[e.sequence,e.authorityEpoch]),[[1,priorEpoch],[2,nextEpoch]])
  assert.equal(history.entries[0].kind,'arrival');assert.equal(history.entries[1].kind,'correction')
  assert.equal(p.db.rows.get(p.authority).lastConfirmedSequence,2)
  p.db.rows.set(p.stock,{...p.db.rows.get(p.stock),authorityEpoch:nextEpoch+1})
  await assert.rejects(snapshot())
})
test('admin drain blocks new requests, completes existing claims and signed ledger, and retires only after exact sealed sequence',async()=>{
  const p=mediatedSaleFixture(),scope=p.f.scope,epoch=p.record.authorityEpoch,installationId=p.f.device.installationId
  p.db.rows.set(p.base+'/members/admin',{active:true,role:'admin',permissions:[]})
  const options=uid=>({config:p.config,db:p.db,auth:{app:{options:{projectId:p.config.projectId}},
    verifyIdToken:async()=>({uid,aud:p.config.projectId})},idToken:uid})
  const drain=(uid='admin')=>authority.requestPrimaryDrain(options(uid),{scope,authorityEpoch:epoch,installationId})
  const begin=()=>authority.beginPrimarySeal(options('owner'),{scope})
  const finish=(challenge,key=p.f.keys.privateKey)=>authority.finishPrimarySeal(options('owner'),{scope,challenge,
    signature:sign('sha256',authority.sealProofBytes(challenge),key).toString('base64url')})
  const submitted=p.make('submit');await p.call(submitted)
  await assert.rejects(drain('owner'))
  assert.equal((await drain()).state,'draining')
  assert.deepEqual(await drain(),await drain())
  assert.equal((await p.call(submitted)).state,'pending') // existing immutable retry only
  const freshCart={...p.cart,cartId:randomUUID(),originDeviceId:randomUUID(),cartNumber:'8'}
  await assert.rejects(p.call(p.make('submit',p.staff,randomUUID(),JSON.stringify(freshCart))))
  await assert.rejects(begin())
  assert.equal((await p.call(p.make('claim','owner'))).state,'claimed')
  const publication=p.signed();await p.publish(publication)
  assert.equal((await p.call(p.make('status'))).state,'confirmed')
  const stockQueue=p.base+'/primaryStockQueue/'+epoch+'/requests/'+randomUUID()
  p.db.rows.set(stockQueue,{state:'pending'})
  await assert.rejects(begin())
  p.db.rows.delete(stockQueue)
  const challenge=await begin()
  assert.equal(challenge.lastConfirmedSequence,1)
  await assert.rejects(finish(challenge,p.f.other.privateKey))
  await assert.rejects(finish({...challenge,lastConfirmedSequence:0}))
  assert.equal((await finish(challenge)).state,'retired')
  assert.equal((await finish(challenge)).state,'retired') // lost response retry
  assert.equal(p.db.rows.get(p.authority).lastConfirmedSequence,1)
  await assert.rejects(p.publish(publication))
  assert.equal(p.db.rows.get(p.stock).onHand,'8')
  const transition=p.db.rows.get(p.base+'/checkoutAuthorityTransitions/'+epoch)
  assert.equal(transition.state,'retired');assert.equal(transition.sealedSequence,1)
})
test('old primary signed backlog can drain after admin request but changed sequence invalidates a stale seal',async()=>{
  const p=movementFixture(),scope=p.f.scope,epoch=p.record.authorityEpoch,installationId=p.f.device.installationId,base=p.base
  p.db.rows.set(base+'/members/admin',{active:true,role:'admin',permissions:[]})
  const options=uid=>({config:p.config,db:p.db,auth:{app:{options:{projectId:p.config.projectId}},
    verifyIdToken:async()=>({uid,aud:p.config.projectId})},idToken:uid})
  await authority.requestPrimaryDrain(options('admin'),{scope,authorityEpoch:epoch,installationId})
  const initial=await authority.beginPrimarySeal(options('owner'),{scope})
  assert.equal(initial.lastConfirmedSequence,0)
  const signSeal=challenge=>({scope,challenge,signature:sign('sha256',authority.sealProofBytes(challenge),p.f.keys.privateKey).toString('base64url')})
  await p.publish(p.request()) // committed before the primary saw drain
  await assert.rejects(authority.finishPrimarySeal(options('owner'),signSeal(initial)))
  const exact=await authority.beginPrimarySeal(options('owner'),{scope})
  assert.equal(exact.lastConfirmedSequence,1)
  assert.equal((await authority.finishPrimarySeal(options('owner'),signSeal(exact))).state,'retired')
})
test('draining fences new stock requests while preserving exact retry and cancellation of admitted work',async()=>{
  const p=secondaryStockFixture(),scope=p.f.scope,epoch=p.record.authorityEpoch,installationId=p.f.device.installationId
  p.db.rows.set(p.base+'/members/admin',{active:true,role:'admin',permissions:[]})
  const options=uid=>({config:p.config,db:p.db,auth:{app:{options:{projectId:p.config.projectId}},
    verifyIdToken:async()=>({uid,aud:p.config.projectId})},idToken:uid})
  const original=p.make('submit');await p.call(original)
  await authority.requestPrimaryDrain(options('admin'),{scope,authorityEpoch:epoch,installationId})
  assert.equal((await p.call(original)).state,'pending')
  const id=randomUUID()
  await assert.rejects(p.call(p.make('submit',p.staff,id,JSON.stringify({...p.arrival,operationId:id}))))
  await assert.rejects(authority.beginPrimarySeal(options('owner'),{scope}))
  assert.equal((await p.call(p.make('cancel'))).state,'cancelled')
  assert.equal((await authority.beginPrimarySeal(options('owner'),{scope})).lastConfirmedSequence,0)
})
test('seal canonical vector matches Android and binds confirmed sequence',()=>{
  const scope={projectId:'demo-bikepart-permissions',shopId:'test-shop',datasetId:'00000000-0000-0000-0000-000000000001',
    liveEpoch:'00000000-0000-0000-0000-000000000002',checkoutFence:7}
  const challenge={scope,drainId:'00000000-0000-0000-0000-000000000004',actorUid:'owner',installationId:'a'.repeat(64),authorityEpoch:3,lastConfirmedSequence:91}
  assert.equal(authority.sealProofBytes(challenge).toString('utf8'),
    '["bikepart-primary-seal-v1","demo-bikepart-permissions","test-shop","00000000-0000-0000-0000-000000000001","00000000-0000-0000-0000-000000000002",7,"00000000-0000-0000-0000-000000000004","owner","'+'a'.repeat(64)+'",3,91]')
  assert.notDeepEqual(authority.sealProofBytes({...challenge,lastConfirmedSequence:92}),authority.sealProofBytes(challenge))
})
test('a sealed primary can be replaced at the same global baseline without rewriting old stock or enabling preparation writes',async()=>{
  const p=movementFixture(),scope=p.f.scope,oldEpoch=p.record.authorityEpoch,oldInstallation=p.f.device.installationId
  p.db.rows.set(p.base+'/members/admin',{active:true,role:'admin',permissions:[]})
  const options=uid=>({config:p.config,db:p.db,auth:{app:{options:{projectId:p.config.projectId}},
    verifyIdToken:async()=>({uid,aud:p.config.projectId})},idToken:uid})
  await p.publish(p.request())
  const newKey=p.f.other.publicKey.export({type:'spki',format:'der'}).toString('base64url')
  const enrollment=await authority.beginPrimaryEnrollment(options('owner'),{scope,publicKeySpki:newKey})
  const enrolled=await authority.finishPrimaryEnrollment(options('owner'),{scope,challengeId:enrollment.challengeId,
    signature:sign('sha256',authority.enrollmentProofBytes(enrollment),p.f.other.privateKey).toString('base64url')})
  const select=id=>authority.preparePrimaryAuthority(options('admin'),{scope,installationId:id})
  await assert.rejects(select(enrolled.installationId))
  await authority.requestPrimaryDrain(options('admin'),{scope,authorityEpoch:oldEpoch,installationId:oldInstallation})
  await assert.rejects(select(enrolled.installationId))
  const seal=await authority.beginPrimarySeal(options('owner'),{scope})
  await authority.finishPrimarySeal(options('owner'),{scope,challenge:seal,signature:sign('sha256',authority.sealProofBytes(seal),p.f.keys.privateKey).toString('base64url')})
  await assert.rejects(select(oldInstallation))
  const before=structuredClone(p.db.rows.get(p.stock)),prepared=await select(enrolled.installationId),epoch=oldEpoch+1
  assert.equal(prepared.state,'preparing');assert.equal(prepared.authorityEpoch,epoch);assert.equal(prepared.lastConfirmedSequence,1)
  assert.deepEqual(await select(enrolled.installationId),prepared)
  assert.deepEqual(p.db.rows.get(p.stock),before)
  const snapshot=await authority.readPrimaryStockSnapshotPage(options('owner'),{scope,authorityEpoch:epoch,snapshotSequence:null,afterProductId:null,limit:200})
  assert.equal(snapshot.stockHeads[0].onHand,'13');assert.equal(snapshot.stockHeads[0].authorityEpoch,epoch)
  const history=await authority.readPrimaryHistoryPage(options('owner'),{scope,authorityEpoch:epoch,afterSequence:0,limit:20,audienceKey:null})
  assert.equal(history.entries[0].authorityEpoch,oldEpoch)
  const body=p.request(p.correction,2),envelope={...body.envelope,authorityEpoch:epoch,installationId:enrolled.installationId}
  const next={...body,envelope,signature:sign('sha256',authority.authorityProofBytes(envelope),p.f.other.privateKey).toString('base64url')}
  await assert.rejects(p.publish(next))
  const challenge=await authority.beginPrimaryActivation(options('owner'),{scope})
  assert.equal(challenge.authorityEpoch,epoch);assert.equal(challenge.baselineSequence,1)
  const finish=key=>authority.finishPrimaryActivation(options('owner'),{scope,challengeId:challenge.challengeId,
    signature:sign('sha256',authority.activationProofBytes(challenge),key).toString('base64url')})
  await assert.rejects(finish(p.f.keys.privateKey))
  assert.equal((await finish(p.f.other.privateKey)).state,'active')
  assert.deepEqual(p.db.rows.get(p.stock),before)
  await p.publish(next)
  assert.equal(p.db.rows.get(p.stock).onHand,'11');assert.equal(p.db.rows.get(p.authority).lastConfirmedSequence,2)
  assert.equal((await finish(p.f.other.privateKey)).lastConfirmedSequence,2) // lost activation response after movement
})

function replaceAuthorityFixture(p,confirmed){
  const scope=p.f.scope,old=p.record.authorityEpoch,newKey=p.f.other.publicKey.export({type:'spki',format:'der'}).toString('base64url')
  p.db.rows.set(p.base+'/checkoutAuthorityTransitions/'+old,{schemaVersion:1,mode:'normal',state:'retired',datasetId:scope.datasetId,
    liveEpoch:scope.liveEpoch,checkoutFence:scope.checkoutFence,authorityEpoch:old,installationId:p.f.device.installationId,
    drainId:randomUUID(),requestedBy:'admin',requestedAt:1,sealedBy:'owner',sealedAt:2,sealedSequence:confirmed})
  p.db.rows.set(p.authority,{...p.db.rows.get(p.authority),state:'active',authorityEpoch:old+1,
    primaryInstallationId:readDeviceKey(newKey).installationId,publicKeySpki:newKey,lastConfirmedSequence:confirmed})
}
test('a historical confirmed checkout remains origin-readable with original receipt and cannot mutate stock or authorize another actor',async()=>{
  const p=mediatedSaleFixture(),old=p.record.authorityEpoch
  await p.call(p.make('submit'));await p.call(p.make('claim','owner'));await p.publish()
  replaceAuthorityFixture(p,1)
  p.db.rows.set(p.authority,{...p.db.rows.get(p.authority),lastConfirmedSequence:2})
  p.db.rows.set(p.stock,{...p.db.rows.get(p.stock),authorityEpoch:old+1,revision:2,onHand:'7',operationId:randomUUID()})
  const before=structuredClone(p.db.rows),status=await p.call(p.make('status'))
  assert.equal(status.state,'confirmed');assert.equal(status.authorityEpoch,old)
  assert.equal(status.receipt.sequence,1);assert.equal(status.receipt.stockHeads[0].onHand,'7')
  assert.equal(status.receipt.stockHeads[0].authorityEpoch,old)
  assert.deepEqual(p.db.rows,before)
  await assert.rejects(p.call(p.make('status','owner')))
  await assert.rejects(p.call(p.make('submit')))
  await assert.rejects(p.call(p.make('claim','owner')))
  await assert.rejects(p.call(p.make('cancel')))
  assert.deepEqual(p.db.rows,before)
  const attempt=p.make('submit',p.staff,randomUUID())
  attempt.envelope.authorityEpoch=old+1
  attempt.signature=sign('sha256',authority.secondaryRequestProofBytes(attempt.envelope),p.secondary.privateKey).toString('base64url')
  assert.equal((await p.call(attempt)).rejectionReason,'cart-already-sold')
  const query=p.make('status',p.staff,attempt.envelope.requestId)
  query.envelope.authorityEpoch=old+1
  query.signature=sign('sha256',authority.secondaryRequestProofBytes(query.envelope),p.secondary.privateKey).toString('base64url')
  const terminal=await p.call(query)
  assert.equal(terminal.terminal.sequence,1);assert.equal(terminal.receipt,undefined)
  assert.equal(p.db.rows.get(p.stock).onHand,'7')
})
test('historical confirmed stock request verifies old selected key via the sealed transition and stays read-only',async()=>{
  const p=mediatedMovementFixture()
  await p.call(p.submit);await p.call(p.make('claim','owner'));const confirmation=await p.publish()
  replaceAuthorityFixture(p,1)
  const before=structuredClone(p.db.rows),status=await p.call(p.make('status'))
  assert.equal(status.state,'confirmed');assert.deepEqual(status.confirmation,{operationId:p.requestId,sequence:1,payloadSha256:confirmation.payloadSha256})
  await assert.rejects(p.call(p.make('claim','owner')))
  await assert.rejects(p.call(p.make('submit')))
  await assert.rejects(p.call(p.make('status','owner')))
  assert.deepEqual(p.db.rows,before)
})
test('only an ordinary cancelled/rejected prior-epoch cart may submit again; unknown lost outcome is never automatically retried',async()=>{
  for(const unknown of [false,true]){
    const p=secondaryRequestFixture(),old=p.record.authorityEpoch
    await p.call(p.make('submit'));await p.call(p.make('cancel'))
    if(unknown){
      const path=p.base+'/primaryCheckoutRequests/'+p.requestId
      p.db.rows.set(path,{...p.db.rows.get(path),state:'rejected',rejectionReason:'primary-lost-review',unknownOutcome:true})
    }
    replaceAuthorityFixture(p,0)
    const attempt=p.make('submit',p.staff,randomUUID())
    attempt.envelope.authorityEpoch=old+1
    attempt.signature=sign('sha256',authority.secondaryRequestProofBytes(attempt.envelope),p.secondary.privateKey).toString('base64url')
    if(unknown)await assert.rejects(p.call(attempt))
    else assert.equal((await p.call(attempt)).state,'pending')
  }
})
test('an uncertain old submission may be released only by read-only exact signed proof of non-admission',async()=>{
  const p=secondaryRequestFixture(),submit=p.make('submit')
  const old=p.record.authorityEpoch
  const proof=p.make('status',p.staff,p.requestId,submit.payload)
  await assert.rejects(p.call(proof)) // old active writer can still admit
  p.db.rows.set(p.authority,{...p.db.rows.get(p.authority),state:'draining'})
  assert.equal((await p.call(proof)).rejectionReason,'never-admitted')
  await assert.rejects(p.call(submit))
  replaceAuthorityFixture(p,0)
  const before=structuredClone(p.db.rows)
  const result=await p.call(proof)
  assert.equal(result.authorityEpoch,old);assert.equal(result.rejectionReason,'never-admitted')
  assert.equal(result.payloadSha256,submit.envelope.payloadSha256)
  assert.equal(result.cartId,p.cartId);assert.deepEqual(p.db.rows,before)
  await assert.rejects(p.call(submit)) // original old submission can no longer arrive
  p.db.rows.set(p.base+'/primaryCartTerminals/'+p.cartId,{schemaVersion:1})
  await assert.rejects(p.call(proof)) // cannot prove cart was never sold
})
test('uncertain old stock operation non-admission is origin-signed and never creates a stock write',async()=>{
  const p=secondaryStockFixture(),submit=p.make('submit'),proof=p.make('status',p.staff,p.requestId,submit.payload)
  await assert.rejects(p.call(proof))
  replaceAuthorityFixture(p,0)
  const before=structuredClone(p.db.rows)
  assert.equal((await p.call(proof)).rejectionReason,'never-admitted')
  assert.deepEqual(p.db.rows,before)
  await assert.rejects(p.call(submit))
  p.db.rows.set(p.base+'/stockOperations/'+p.requestId,{schemaVersion:1})
  await assert.rejects(p.call(proof))
})

test('activation signs the current catalog revisions and exact role audience; changed metadata or grants require a new proof',async()=>{
  const e=await activationFixture(),scope=e.f.scope,root=e.base+'/liveGenerations/'+scope.liveEpoch+'/head/'
  e.db.rows.set(root+'public',{revision:3})
  const prior=await e.start()
  assert.equal(prior.publicRevision,3);assert.equal(prior.privateRevision,0)
  assert.match(prior.audienceKey,/^[a-f0-9]{64}$/)
  e.db.rows.set(root+'public',{revision:4})
  await assert.rejects(e.finish(prior))
  assert.equal(e.db.rows.get(e.path).state,'preparing')
  const changedCatalog=await e.start()
  assert.equal(changedCatalog.publicRevision,4)
  e.db.rows.set(e.base+'/members/owner',{active:true,role:'owner',permissions:['receiveStock']})
  await assert.rejects(e.finish(changedCatalog))
  const latest=await e.start()
  assert.notEqual(latest.audienceKey,changedCatalog.audienceKey)
  assert.equal((await e.finish(latest)).state,'active')
})
test('lost primary requires explicit physical retirement and full audited counts before a replacement can activate',async()=>{
  const p=movementFixture(),scope=p.f.scope,epoch=p.record.authorityEpoch,installationId=p.f.device.installationId
  p.db.rows.set(p.base+'/members/admin',{active:true,role:'admin',permissions:[]})
  const options=uid=>({config:p.config,db:p.db,auth:{app:{options:{projectId:p.config.projectId}},
    verifyIdToken:async()=>({uid,aud:p.config.projectId})},idToken:uid})
  await p.publish(p.request());assert.equal(p.db.rows.get(p.stock).onHand,'13')
  const second=randomUUID(),secondStock=p.base+'/stockBalances/'+second
  p.db.rows.set(secondStock,{schemaVersion:1,datasetId:scope.datasetId,liveEpoch:scope.liveEpoch,authorityEpoch:epoch,onHand:'4',revision:1,operationId:randomUUID()})
  p.db.rows.set(p.base+'/liveGenerations/'+scope.liveEpoch+'/publicHeads/products-'+second,{deleted:true,fields:{sku:'BP-'+second.toUpperCase(),archived:false}})
  const cartId=randomUUID(),requestId=randomUUID(),queued=p.base+'/primaryCheckoutQueue/'+epoch+'/requests/'+requestId
  const requestPath=p.base+'/primaryCheckoutRequests/'+requestId
  p.db.rows.set(queued,{requestId,state:'claimed'})
  p.db.rows.set(requestPath,{schemaVersion:1,datasetId:scope.datasetId,liveEpoch:scope.liveEpoch,checkoutFence:scope.checkoutFence,
    authorityEpoch:epoch,requestId,cartId,state:'claimed',payload:'synthetic immutable request'})
  const declaration={scope,authorityEpoch:epoch,installationId,physicalRetirementAcknowledged:true,unsyncedSalesAcknowledged:true}
  await assert.rejects(authority.declarePrimaryLost(options('owner'),declaration))
  await assert.rejects(authority.declarePrimaryLost(options('admin'),{...declaration,physicalRetirementAcknowledged:false}))
  const lost=await authority.declarePrimaryLost(options('admin'),declaration)
  assert.equal(lost.state,'counting');assert.deepEqual(await authority.declarePrimaryLost(options('admin'),declaration),lost)
  assert.equal(p.db.rows.get(p.authority).state,'recovery-required')
  await assert.rejects(p.publish(p.request(p.correction,2)))
  const recovery={scope,authorityEpoch:epoch,recoveryId:lost.recoveryId},admin=options('admin')
  await assert.rejects(authority.beginLostRecoveryVerification(admin,recovery))
  assert.equal((await authority.resolveLostRecoveryRequests(admin,recovery)).resolved,1)
  assert.equal(p.db.rows.get(requestPath).rejectionReason,'primary-lost-review');assert.equal(p.db.rows.get(requestPath).unknownOutcome,true)
  assert.equal(p.db.rows.has(p.base+'/sales/'+cartId),false)
  const productId=p.sale.lines[0].productId
  const count={productId,quantity:'11',expectedCountVersion:null,requestId:randomUUID()}
  const applied=await authority.recordLostRecoveryCounts(admin,{...recovery,counts:[count]})
  assert.equal(applied.lastConfirmedSequence,2);assert.equal(applied.countedProducts,1)
  assert.deepEqual(await authority.recordLostRecoveryCounts(admin,{...recovery,counts:[count]}),applied)
  assert.equal(p.db.rows.get(p.stock).onHand,'11')
  await assert.rejects(authority.recordLostRecoveryCounts(admin,{...recovery,counts:[{...count,quantity:'12'}]}))
  await authority.beginLostRecoveryVerification(admin,recovery)
  const incomplete=await authority.verifyLostRecoveryPage(admin,recovery)
  assert.equal(incomplete.state,'counting');assert.deepEqual(incomplete.missingProductIds,[second])
  assert.equal(p.db.rows.get(p.authority).state,'recovery-required')
  const recount={productId,quantity:'12',expectedCountVersion:1,requestId:randomUUID()}
  const unchanged={productId:second,quantity:'4',expectedCountVersion:null,requestId:randomUUID()}
  const final=await authority.recordLostRecoveryCounts(admin,{...recovery,counts:[recount,unchanged]})
  assert.equal(final.countedProducts,2);assert.equal(final.lastConfirmedSequence,3)
  const list=await authority.readLostRecoveryCountPage(admin,{...recovery,afterProductId:null,limit:100})
  assert.equal(list.products.find(x=>x.productId===productId).countVersion,2)
  assert.equal(list.products.find(x=>x.productId===second).deleted,true);assert.equal(list.products.find(x=>x.productId===second).onHand,'4')
  await authority.beginLostRecoveryVerification(admin,recovery)
  await assert.rejects(authority.recordLostRecoveryCounts(admin,{...recovery,counts:[{...recount,requestId:randomUUID(),expectedCountVersion:2}]}))
  assert.equal((await authority.verifyLostRecoveryPage(admin,recovery)).scanPhase,'catalog')
  const verified=await authority.verifyLostRecoveryPage(admin,recovery)
  assert.equal(verified.state,'retired');assert.equal(verified.verifiedStock,2);assert.equal(verified.verifiedCatalog,2)
  assert.deepEqual(await authority.verifyLostRecoveryPage(admin,recovery),verified)
  const resumed=await authority.readLostRecoveryStatus(admin,{...recovery,recoveryId:null})
  assert.equal(resumed.recoveryId,recovery.recoveryId);assert.equal(resumed.state,'retired')

  assert.equal(p.db.rows.get(p.authority).lastConfirmedSequence,3)
  const newKey=p.f.other.publicKey.export({type:'spki',format:'der'}).toString('base64url')
  const enrollment=await authority.beginPrimaryEnrollment(options('owner'),{scope,publicKeySpki:newKey})
  const enrolled=await authority.finishPrimaryEnrollment(options('owner'),{scope,challengeId:enrollment.challengeId,
    signature:sign('sha256',authority.enrollmentProofBytes(enrollment),p.f.other.privateKey).toString('base64url')})
  const next=await authority.preparePrimaryAuthority(admin,{scope,installationId:enrolled.installationId})
  assert.equal(next.authorityEpoch,epoch+1);assert.equal(next.lastConfirmedSequence,3);assert.equal(next.state,'preparing')
  const history=await authority.readPrimaryHistoryPage(admin,{scope,authorityEpoch:epoch+1,afterSequence:0,limit:20,audienceKey:null})
  assert.deepEqual(history.entries.map(e=>e.kind),['arrival','correction','correction'])
  assert.ok(history.entries.every(e=>e.authorityEpoch===epoch));assert.equal(JSON.parse(history.entries[2].payload).after,'12')
  assert.equal(p.db.rows.has(p.base+'/sales/'+cartId),false)
})
test('recovery verifies full catalog and stock in durable bounded pages without rewriting unchanged heads',async()=>{
  const p=publicationFixture(),scope=p.f.scope,epoch=p.record.authorityEpoch,base='shops/'+p.config.shopId
  p.db.rows.set(base+'/members/admin',{active:true,role:'admin',permissions:[]})
  p.db.rows.set(p.authority,{...p.record,lastConfirmedSequence:1})
  const options={config:p.config,db:p.db,auth:{app:{options:{projectId:p.config.projectId}},
    verifyIdToken:async()=>({uid:'admin',aud:p.config.projectId})},idToken:'admin'}
  const counts=[]
  for(let i=1;i<=205;i++){
    const productId='00000000-0000-4000-8000-'+String(i).padStart(12,'0'),archived=i===205,quantity=archived?'0':'1'
    p.db.rows.set(base+'/stockBalances/'+productId,{schemaVersion:1,datasetId:scope.datasetId,liveEpoch:scope.liveEpoch,
      authorityEpoch:epoch,onHand:quantity,revision:1,operationId:randomUUID()})
    p.db.rows.set(base+'/liveGenerations/'+scope.liveEpoch+'/publicHeads/products-'+productId,
      {deleted:archived,fields:{sku:'BP-'+productId.toUpperCase(),archived,title:'Synthetic part '+i}})
    counts.push({productId,quantity,expectedCountVersion:null,requestId:randomUUID()})
  }
  const before=structuredClone([...p.db.rows].filter(([key])=>key.includes('/stockBalances/')))
  const lost=await authority.declarePrimaryLost(options,{scope,authorityEpoch:epoch,installationId:p.f.device.installationId,
    physicalRetirementAcknowledged:true,unsyncedSalesAcknowledged:true})
  const recovery={scope,authorityEpoch:epoch,recoveryId:lost.recoveryId}
  await assert.rejects(authority.recordLostRecoveryCounts(options,{...recovery,counts:counts.slice(0,41)}))
  await assert.rejects(authority.recordLostRecoveryCounts(options,{...recovery,counts:[{...counts.at(-1),quantity:'1'}]}))
  for(let i=0;i<counts.length;i+=40)await authority.recordLostRecoveryCounts(options,{...recovery,counts:counts.slice(i,i+40)})
  let afterProductId=null,total=0
  while(true){const page=await authority.readLostRecoveryCountPage(options,{...recovery,afterProductId,limit:100});total+=page.products.length
    assert.ok(page.products.length<=100);if(page.done)break;afterProductId=page.nextProductId}
  assert.equal(total,205)
  await authority.beginLostRecoveryVerification(options,recovery)
  let pages=0,result
  do{result=await authority.verifyLostRecoveryPage(options,recovery);pages++;assert.ok(pages<=6)}while(result.state==='verifying')
  assert.equal(pages,6);assert.equal(result.state,'retired');assert.equal(result.verifiedStock,205);assert.equal(result.verifiedCatalog,205)
  assert.equal(result.lastConfirmedSequence,1)
  assert.deepEqual([...p.db.rows].filter(([key])=>key.includes('/stockBalances/')),before)
})
