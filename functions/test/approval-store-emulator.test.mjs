import test from 'node:test'
import assert from 'node:assert/strict'
import { generateKeyPairSync,randomUUID,sign } from 'node:crypto'
import { getAuth } from 'firebase-admin/auth'
import { initializeApp } from 'firebase-admin/app'
import { fixture,db,project } from './helpers.mjs'
import { readDeviceKey } from '../src/primary-checkout-authority.mjs'
import { approvalCreateProofBytes } from '../src/approval-device-proof.mjs'
import { submitApproval,reviewApproval,withdrawApproval,expirePendingApproval } from '../src/approval-store.mjs'
import { getApproval,listApprovals } from '../src/approval-inbox.mjs'
import { approvalCallableHandler } from '../src/approval-callable.mjs'

const auth=getAuth(initializeApp({projectId:project},randomUUID()))
const host=process.env.FIREBASE_AUTH_EMULATOR_HOST
async function user(){
  const result=await fetch(`http://${host}/identitytoolkit.googleapis.com/v1/accounts:signUp?key=synthetic-key`,{
    method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({
      email:`${randomUUID()}@example.test`,password:'synthetic-password-123',returnSecureToken:true
    })
  })
  assert.equal(result.status,200)
  return result.json()
}
async function setup(){
  const f=await fixture(),owner=await user(),admin=await user(),second=await user(),staff=await user()
  const shop=db.doc('shops/'+f.shopId)
  const membership=(role,permissions=[])=>({active:true,role,permissions})
  for(const [person,role,permissions] of [[owner,'owner',[]],[admin,'admin',[]],[second,'admin',[]],[staff,'staff',['checkout']]])
    await shop.collection('members').doc(person.localId).set(membership(role,permissions))
  const keys=generateKeyPairSync('ec',{namedCurve:'prime256v1'}),publicKeySpki=keys.publicKey.export({type:'spki',format:'der'}).toString('base64url')
  const {installationId}=readDeviceKey(publicKeySpki)
  const scope={projectId:project,shopId:f.shopId,datasetId:f.datasetId,liveEpoch:f.epoch,checkoutFence:0}
  const input={requestId:randomUUID(),type:'PRIMARY_DEVICE_SELECTION',policyVersion:1,scope,
    target:{installationId,deviceLabel:'Synthetic counter phone',prior:{state:'unconfigured',authorityEpoch:null,installationId:null}},reason:'Counter setup'}
  await shop.collection('checkoutInstallations').doc(installationId).set({schemaVersion:1,installationId,publicKeySpki,enrolledUid:owner.localId,datasetId:f.datasetId,liveEpoch:f.epoch})
  let time=1000
  const opts=person=>({db,auth,idToken:person.idToken,expectedAuthenticatedUid:person.localId,
    config:{projectId:project,shopId:f.shopId},now:()=>time})
  const signed=(request=input,key=keys.privateKey,uid=owner.localId)=>({request,signature:sign('sha256',approvalCreateProofBytes(request,uid),key).toString('base64url')})
  const ref=shop.collection('approvals').doc(input.requestId)
  return {f,owner,admin,second,staff,shop,input,opts,signed,ref,setTime:n=>{time=n}}
}
const getError=code=>error=>error?.message==='approval-'+code
const decision=(request,kind='APPROVED',reason='')=>({requestId:request.requestId,expectedRevision:1,decision:kind,reason})

test('durable create verifies actual Auth and installation proof, deduplicates exact request and denies foreign inbox',async()=>{
  const x=await setup(),create=await submitApproval(x.opts(x.owner),x.signed())
  assert.equal(create.status,'PENDING')
  assert.deepEqual(await submitApproval(x.opts(x.owner),x.signed()),create)
  await assert.rejects(()=>submitApproval(x.opts(x.owner),x.signed({...x.input,reason:'Changed'})),getError('conflict'))
  await assert.rejects(()=>submitApproval(x.opts(x.owner),x.signed({...x.input,requestId:randomUUID()})),getError('conflict'))
  await assert.rejects(()=>submitApproval(x.opts(x.owner),x.signed({...x.input,requestId:randomUUID()},generateKeyPairSync('ec',{namedCurve:'prime256v1'}).privateKey)),getError('denied'))
  await assert.rejects(()=>submitApproval(x.opts(x.staff),x.signed()),getError('denied'))
  await assert.rejects(()=>submitApproval({...x.opts(x.owner),expectedAuthenticatedUid:x.staff.localId},x.signed()),getError('denied'))
  await assert.rejects(()=>getApproval(x.opts(x.staff),{requestId:x.input.requestId}),getError('denied'))
  assert.equal((await getApproval(x.opts(x.admin),{requestId:x.input.requestId})).requestId,x.input.requestId)
  assert.equal((await listApprovals(x.opts(x.owner),{mode:'my',after:null,limit:1})).items[0].requestId,x.input.requestId)
  assert.equal((await listApprovals(x.opts(x.admin),{mode:'review',after:null,limit:1})).items[0].requestId,x.input.requestId)
  assert.deepEqual((await listApprovals(x.opts(x.staff),{mode:'review',after:null,limit:10})).items,[])
  await assert.rejects(()=>listApprovals(x.opts(x.admin),{mode:'review',after:null,limit:51}),getError('invalid'))
  assert.equal((await x.shop.collection('approvalEvents').get()).size,1)
  assert.equal((await x.shop.collection('approvalNotificationOutbox').get()).size,1)
  assert.equal((await x.shop.collection('approvalConflictKeys').get()).size,1)
})

test('concurrent Admin decisions permit one atomic preparation and exact response-loss retry, not active stock authority',async()=>{
  const x=await setup()
  await submitApproval(x.opts(x.owner),x.signed())
  const a=decision(x.input),b=decision(x.input,'REJECTED','Not now')
  const both=await Promise.allSettled([reviewApproval(x.opts(x.admin),a),reviewApproval(x.opts(x.second),b)])
  assert.equal(both.filter(r=>r.status==='fulfilled').length,1)
  assert.equal(both.filter(r=>r.status==='rejected').length,1)
  const won=both[0].status==='fulfilled'?both[0].value:both[1].value
  assert.equal(won.revision,2)
  assert.deepEqual(await reviewApproval(x.opts(both[0].status==='fulfilled'?x.admin:x.second),both[0].status==='fulfilled'?a:b),won)
  assert.equal((await x.shop.collection('approvalEvents').get()).size,2)
  assert.equal((await x.shop.collection('approvalNotificationOutbox').get()).size,2)
  assert.equal((await x.shop.collection('stockBalances').get()).size,0)
  assert.equal((await x.shop.collection('approvalConflictKeys').get()).size,0)
  const authority=await x.shop.collection('checkoutAuthority').doc('current').get()
  if(won.status==='APPROVED'){
    assert.deepEqual(won.effect,{state:'COMPLETED',result:{kind:'PRIMARY_SELECTED',state:'preparing',authorityEpoch:1}})
    assert.equal(authority.data().state,'preparing')
    assert.equal(authority.data().primaryInstallationId,x.input.target.installationId)
  }else assert.equal(authority.exists,false)
})

test('cancel/approve races, expiry and stale requester/approver respect current state',async()=>{
  const x=await setup()
  const record=await submitApproval(x.opts(x.owner),x.signed())
  await assert.rejects(()=>reviewApproval(x.opts(x.owner),decision(x.input)),getError('denied'))
  await x.shop.collection('members').doc(x.admin.localId).update({active:false})
  await assert.rejects(()=>reviewApproval(x.opts(x.admin),decision(x.input)),getError('denied'))
  await assert.rejects(()=>getApproval(x.opts(x.admin),{requestId:x.input.requestId}),getError('denied'))
  const race=await Promise.allSettled([
    withdrawApproval(x.opts(x.owner),{requestId:x.input.requestId,expectedRevision:1}),
    reviewApproval(x.opts(x.second),decision(x.input))
  ])
  assert.equal(race.filter(r=>r.status==='fulfilled').length,1)
  assert.equal((await x.shop.collection('approvalEvents').get()).size,2)
  const y=await setup(),pending=await submitApproval(y.opts(y.owner),y.signed())
  y.setTime(pending.expiresAt)
  const expired=await expirePendingApproval(y.opts(y.owner),{requestId:y.input.requestId,expectedRevision:1})
  assert.equal(expired.status,'EXPIRED')
  assert.equal((await y.shop.collection('approvalConflictKeys').get()).size,0)
  const newRequest={...y.input,requestId:randomUUID()}
  assert.equal((await submitApproval(y.opts(y.owner),y.signed(newRequest))).status,'PENDING')
  const z=await setup()
  await submitApproval(z.opts(z.owner),z.signed())
  await z.shop.collection('members').doc(z.owner.localId).update({active:false})
  const invalidated=await reviewApproval(z.opts(z.admin),decision(z.input))
  assert.equal(invalidated.status,'INVALIDATED')
  assert.equal(invalidated.effect.state,'NOT_STARTED')
  assert.equal((await z.shop.collection('approvalConflictKeys').get()).size,0)
  assert.equal(record.status,'PENDING')
})

test('callable boundary re-verifies Auth, rejects malformed input, and never exposes raw records to unrelated member',async()=>{
  const x=await setup()
  const create=approvalCallableHandler(()=>x.opts(x.owner),'create')
  const rawRequest={headers:{authorization:'Bearer '+x.owner.idToken}}
  await assert.rejects(()=>create({data:x.signed()}),error=>error.code==='permission-denied')
  await assert.rejects(()=>create({auth:{uid:x.owner.localId},rawRequest,data:{...x.signed(),actorUid:x.admin.localId}}),error=>error.code==='invalid-argument')
  const record=await create({auth:{uid:x.owner.localId},rawRequest,data:x.signed()})
  assert.equal(record.status,'PENDING')
  const detail=approvalCallableHandler(()=>x.opts(x.staff),'detail')
  await assert.rejects(()=>detail({auth:{uid:x.staff.localId},rawRequest:{headers:{authorization:'Bearer '+x.staff.idToken}},data:{requestId:x.input.requestId}}),error=>error.code==='permission-denied')
})

test('expired conflict lock is replaced atomically and chronological cursor continues without duplicate rows',async()=>{
  const x=await setup(),old=await submitApproval(x.opts(x.owner),x.signed())
  x.setTime(old.expiresAt)
  const nextInput={...x.input,requestId:randomUUID()}
  const next=await submitApproval(x.opts(x.owner),x.signed(nextInput))
  assert.equal((await getApproval(x.opts(x.owner),{requestId:x.input.requestId})).status,'EXPIRED')
  assert.equal(next.status,'PENDING')
  assert.equal((await x.shop.collection('approvalConflictKeys').get()).size,1)
  assert.equal((await x.shop.collection('approvalEvents').get()).size,3)
  assert.equal((await x.shop.collection('approvalNotificationOutbox').get()).size,3)
  const first=await listApprovals(x.opts(x.owner),{mode:'my',after:null,limit:1})
  assert.equal(first.items[0].requestId,nextInput.requestId)
  assert.ok(first.next)
  const second=await listApprovals(x.opts(x.owner),{mode:'my',after:first.next,limit:1})
  assert.equal(second.items[0].requestId,x.input.requestId)
  assert.deepEqual((await listApprovals(x.opts(x.owner),{mode:'my',after:second.next,limit:1})).items,[])
})

test('changed live fence invalidates an otherwise valid review and emits no authority effect',async()=>{
  const x=await setup()
  await submitApproval(x.opts(x.owner),x.signed())
  await x.shop.collection('sync').doc('live').update({checkoutFence:1})
  const record=await reviewApproval(x.opts(x.admin),decision(x.input))
  assert.equal(record.status,'INVALIDATED')
  assert.equal(record.effect.state,'NOT_STARTED')
  assert.equal((await x.shop.collection('approvalConflictKeys').get()).size,0)
  assert.equal((await x.shop.collection('checkoutAuthority').doc('current').get()).exists,false)
})

test('response loss after stale or expired review/cancel returns the original terminal result',async()=>{
  const x=await setup()
  await submitApproval(x.opts(x.owner),x.signed())
  await x.shop.collection('sync').doc('live').update({checkoutFence:1})
  const cmd=decision(x.input),result=await reviewApproval(x.opts(x.admin),cmd)
  assert.equal(result.status,'INVALIDATED')
  assert.deepEqual(await reviewApproval(x.opts(x.admin),cmd),result)
  await assert.rejects(()=>reviewApproval(x.opts(x.second),cmd),getError('conflict'))
  assert.equal((await x.shop.collection('approvalEvents').get()).size,2)
  const y=await setup(),record=await submitApproval(y.opts(y.owner),y.signed())
  y.setTime(record.expiresAt)
  const cancel={requestId:y.input.requestId,expectedRevision:1}
  const expired=await withdrawApproval(y.opts(y.owner),cancel)
  assert.equal(expired.status,'EXPIRED')
  assert.deepEqual(await withdrawApproval(y.opts(y.owner),cancel),expired)
  assert.equal((await y.shop.collection('approvalEvents').get()).size,2)
})

test('approved primary request atomically prepares only the verified selected phone and never issues active authority',async()=>{
  const x=await setup()
  await submitApproval(x.opts(x.owner),x.signed())
  const cmd=decision(x.input),record=await reviewApproval(x.opts(x.admin),cmd)
  assert.equal(record.status,'APPROVED')
  assert.deepEqual(record.effect,{state:'COMPLETED',result:{kind:'PRIMARY_SELECTED',state:'preparing',authorityEpoch:1}})
  const current=(await x.shop.collection('checkoutAuthority').doc('current').get()).data()
  assert.equal(current.state,'preparing')
  assert.equal(current.primaryInstallationId,x.input.target.installationId)
  assert.equal(current.lastConfirmedSequence,0)
  assert.equal((await x.shop.collection('stockBalances').get()).size,0)
  const signal=(await x.shop.collection('primaryCheckoutSignals').doc('current').get()).data()
  assert.deepEqual(await reviewApproval(x.opts(x.admin),cmd),record)
  assert.deepEqual((await x.shop.collection('primaryCheckoutSignals').doc('current').get()).data(),signal)
  assert.equal((await x.shop.collection('approvalEvents').get()).size,2)
})

test('existing nonempty baseline blocks approved effect without writing authority or overwriting stock',async()=>{
  const x=await setup()
  await x.shop.collection('stockBalances').doc('synthetic').set({onHand:9})
  await submitApproval(x.opts(x.owner),x.signed())
  const result=await reviewApproval(x.opts(x.admin),decision(x.input))
  assert.equal(result.status,'APPROVED')
  assert.deepEqual(result.effect,{state:'BLOCKED',reason:'authority-baseline-not-empty'})
  assert.equal((await x.shop.collection('checkoutAuthority').doc('current').get()).exists,false)
  assert.equal((await x.shop.collection('stockBalances').doc('synthetic').get()).data().onHand,9)
  assert.equal((await x.shop.collection('approvalConflictKeys').get()).size,0)
})

test('competing different enrolled phones cannot both be selected',async()=>{
  const x=await setup()
  await submitApproval(x.opts(x.owner),x.signed())
  const key=generateKeyPairSync('ec',{namedCurve:'prime256v1'}),publicKeySpki=key.publicKey.export({type:'spki',format:'der'}).toString('base64url')
  const {installationId}=readDeviceKey(publicKeySpki)
  const other={...x.input,requestId:randomUUID(),target:{...x.input.target,installationId}}
  await x.shop.collection('checkoutInstallations').doc(installationId).set({
    schemaVersion:1,installationId,publicKeySpki,enrolledUid:x.owner.localId,datasetId:x.input.scope.datasetId,liveEpoch:x.input.scope.liveEpoch
  })
  await submitApproval(x.opts(x.owner),x.signed(other,key.privateKey))
  const both=await Promise.all([reviewApproval(x.opts(x.admin),decision(x.input)),reviewApproval(x.opts(x.second),decision(other))])
  assert.equal(both.filter(r=>r.status==='APPROVED'&&r.effect.state==='COMPLETED').length,1)
  assert.equal(both.filter(r=>r.status==='INVALIDATED').length,1)
  const current=(await x.shop.collection('checkoutAuthority').doc('current').get()).data()
  assert.equal(current.primaryInstallationId,both.find(r=>r.effect.state==='COMPLETED').target.installationId)
  assert.equal(current.state,'preparing')
})
