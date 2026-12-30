import test from 'node:test'
import assert from 'node:assert/strict'
import { randomUUID, generateKeyPairSync, sign } from 'node:crypto'
import { initializeApp } from 'firebase-admin/app'
import { getAuth } from 'firebase-admin/auth'
import { getFirestore } from 'firebase-admin/firestore'
import { enrollmentProofBytes } from '../src/primary-checkout-authority.mjs'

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
test('real callable Auth: owner enrolls; admin selects preparation; same-account other key cannot prove possession; no active stock writes',async()=>{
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
  const prepared=await call('PrepareAuthority',admin,{scope,installationId:challenge.installationId})
  assert.equal(prepared.status,200);assert.equal(prepared.payload.result.state,'preparing')
  assert.equal(prepared.payload.result.primaryInstallationId,challenge.installationId)
  assert.equal('publicKeySpki' in prepared.payload.result,false)
  const read=await call('AuthorityStatus',owner,{scope})
  assert.deepEqual(read.payload.result,prepared.payload.result)
  assert.equal((await shop.collection('stockBalances').get()).size,0)
  assert.equal((await shop.collection('sales').get()).size,0)
  await shop.collection('members').doc(owner.uid).update({active:false})
  assert.equal((await call('AuthorityStatus',owner,{scope})).status,403)
})
