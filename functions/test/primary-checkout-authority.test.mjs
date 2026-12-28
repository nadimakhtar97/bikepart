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
  assert.deepEqual(await e.select(device.installationId),next)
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
  const active=await e.finish(challenge)
  assert.equal(active.state,'active')
  assert.equal(active.lastConfirmedSequence,0)
  assert.deepEqual(await e.finish(challenge),active)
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
