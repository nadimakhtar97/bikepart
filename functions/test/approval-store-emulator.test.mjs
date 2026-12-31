import test from 'node:test'
import assert from 'node:assert/strict'
import { createHash,generateKeyPairSync,randomUUID,sign } from 'node:crypto'
import { getAuth } from 'firebase-admin/auth'
import { initializeApp } from 'firebase-admin/app'
import { fixture,db,project } from './helpers.mjs'
import { readDeviceKey } from '../src/primary-checkout-authority.mjs'
import { approvalCreateProofBytes } from '../src/approval-device-proof.mjs'
import { submitApproval,submitShopAccessApproval,submitPermissionChangeApproval,reviewApproval,withdrawApproval,expirePendingApproval } from '../src/approval-store.mjs'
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

async function deliveryDevice(x,person,token,overrides={}){
  const keys=generateKeyPairSync('ec',{namedCurve:'prime256v1'})
  const publicKeySpki=keys.publicKey.export({type:'spki',format:'der'}).toString('base64url')
  const {installationId}=readDeviceKey(publicKeySpki)
  const {datasetId,liveEpoch}=x.input.scope
  const binding={schemaVersion:1,installationId,publicKeySpki,uid:person.localId,token,bindingId:randomUUID(),
    datasetId,liveEpoch,updatedAt:1000,expiresAt:1000+86400000,...overrides}
  const ref=x.shop.collection('approvalNotificationDevices').doc(installationId)
  await ref.set(binding)
  return {ref,binding}
}
const deliveryRef=(x,revision=1)=>x.shop.collection('approvalNotificationOutbox').doc(x.input.requestId+'-'+revision)
const deliveryOptions=(x,messaging)=>({...x.opts(x.admin),messaging})
const success=messages=>({responses:messages.map(()=>({success:true}))})

test('delivery selects current eligible reviewers only and emits opaque data-only signals',async()=>{
  const {dispatchApprovalNotificationPage}=await import('../src/approval-notification-outbox.mjs')
  const x=await setup()
  await submitApproval(x.opts(x.owner),x.signed())
  const valid=await deliveryDevice(x,x.admin,'synthetic-current-admin')
  await deliveryDevice(x,x.second,'synthetic-revoked-admin')
  await deliveryDevice(x,x.owner,'synthetic-requester')
  await deliveryDevice(x,x.staff,'synthetic-staff')
  await deliveryDevice(x,x.admin,'synthetic-expired-token',{expiresAt:999})
  await x.shop.collection('members').doc(x.second.localId).update({active:false})
  const sent=[]
  const messaging={sendEach:async messages=>{sent.push(...messages);return success(messages)}}
  await dispatchApprovalNotificationPage(deliveryOptions(x,messaging),deliveryRef(x).id)
  assert.deepEqual(sent,[{token:valid.binding.token,data:{type:'APPROVAL_HUB_CHANGED',eventId:deliveryRef(x).id,
    bindingId:valid.binding.bindingId},android:{priority:'high',ttl:300000}}])
  assert.equal((await deliveryRef(x).get()).data().deliveryState,'DISPATCHED')
  await dispatchApprovalNotificationPage(deliveryOptions(x,messaging),deliveryRef(x).id)
  assert.equal(sent.length,1)
})

test('no eligible registered device keeps a retryable hint; newly eligible reviewer can be reached',async()=>{
  const {dispatchApprovalNotificationPage}=await import('../src/approval-notification-outbox.mjs')
  const x=await setup()
  await submitApproval(x.opts(x.owner),x.signed())
  const sent=[]
  const messaging={sendEach:async messages=>{sent.push(...messages);return success(messages)}}
  await dispatchApprovalNotificationPage(deliveryOptions(x,messaging),deliveryRef(x).id)
  const wait=(await deliveryRef(x).get()).data()
  assert.equal(wait.deliveryState,'PENDING')
  assert.ok(wait.nextAttemptAt>1000)
  await deliveryDevice(x,x.admin,'synthetic-new-admin')
  await dispatchApprovalNotificationPage(deliveryOptions(x,messaging),deliveryRef(x).id)
  assert.equal(sent.length,0)
  x.setTime(wait.nextAttemptAt)
  await dispatchApprovalNotificationPage(deliveryOptions(x,messaging),deliveryRef(x).id)
  assert.equal(sent.length,1)
  assert.equal((await deliveryRef(x).get()).data().deliveryState,'DISPATCHED')
})

test('obsolete pending hint is suppressed; terminal result reaches requester only',async()=>{
  const {dispatchApprovalNotificationPage}=await import('../src/approval-notification-outbox.mjs')
  const x=await setup()
  await submitApproval(x.opts(x.owner),x.signed())
  await deliveryDevice(x,x.admin,'synthetic-admin')
  const owner=await deliveryDevice(x,x.owner,'synthetic-owner')
  await reviewApproval(x.opts(x.admin),decision(x.input,'REJECTED'))
  const sent=[]
  const messaging={sendEach:async messages=>{sent.push(...messages);return success(messages)}}
  await dispatchApprovalNotificationPage(deliveryOptions(x,messaging),deliveryRef(x).id)
  assert.equal((await deliveryRef(x).get()).data().deliveryState,'SUPERSEDED')
  await dispatchApprovalNotificationPage(deliveryOptions(x,messaging),deliveryRef(x,2).id)
  assert.equal(sent.length,1)
  assert.equal(sent[0].token,owner.binding.token)
  assert.equal(sent[0].data.eventId,deliveryRef(x,2).id)
})

test('leases prevent concurrent send; transient error retries and pruning cannot delete a rotated binding',async()=>{
  const {dispatchApprovalNotificationPage}=await import('../src/approval-notification-outbox.mjs')
  const x=await setup()
  await submitApproval(x.opts(x.owner),x.signed())
  const device=await deliveryDevice(x,x.admin,'synthetic-old-token')
  let calls=0
  let release,entered
  const started=new Promise(resolve=>{entered=resolve})
  const pause=new Promise(resolve=>{release=resolve})
  const opts=deliveryOptions(x,{sendEach:async messages=>{
    calls++
    entered()
    await pause
    return {responses:messages.map(()=>({success:false,error:{code:'messaging/server-unavailable'}}))}
  }})
  const running=dispatchApprovalNotificationPage(opts,deliveryRef(x).id)
  await started
  const {listDueApprovalNotificationIds}=await import('../src/approval-notification-outbox.mjs')
  assert.deepEqual(await listDueApprovalNotificationIds(opts),[])
  await dispatchApprovalNotificationPage(opts,deliveryRef(x).id)
  assert.equal(calls,1)
  release()
  await running
  const retry=(await deliveryRef(x).get()).data()
  assert.equal(retry.deliveryState,'PENDING')
  assert.ok(retry.nextAttemptAt>1000)
  x.setTime(retry.nextAttemptAt)
  const replacement={...device.binding,token:'synthetic-new-token',bindingId:randomUUID()}
  await dispatchApprovalNotificationPage(deliveryOptions(x,{sendEach:async messages=>{
    await device.ref.set(replacement)
    return {responses:messages.map(()=>({success:false,error:{code:'messaging/registration-token-not-registered'}}))}
  }}),deliveryRef(x).id)
  assert.deepEqual((await device.ref.get()).data(),replacement)
})

test('ready query and cursor process a bounded page; a busy lease is not due',async()=>{
  const {dispatchDueApprovalNotifications,listDueApprovalNotificationIds}=await import('../src/approval-notification-outbox.mjs')
  const x=await setup()
  await submitApproval(x.opts(x.owner),x.signed())
  const batch=db.batch()
  for(let i=0;i<25;i++)batch.set(x.shop.collection('approvalNotificationDevices').doc(i.toString(16).padStart(64,'0')),{schemaVersion:0})
  await batch.commit()
  await deliveryDevice(x,x.admin,'synthetic-page-admin')
  const sent=[]
  const opts=deliveryOptions(x,{sendEach:async messages=>{sent.push(...messages);return success(messages)}})
  assert.deepEqual(await listDueApprovalNotificationIds(opts),[deliveryRef(x).id])
  assert.deepEqual(await dispatchDueApprovalNotifications(opts),{attempted:1,failed:0})
  const page=(await deliveryRef(x).get()).data()
  assert.equal(page.deliveryState,'PENDING')
  assert.ok(page.cursor)
  assert.equal(sent.length,0)
  assert.deepEqual(await dispatchDueApprovalNotifications(opts),{attempted:1,failed:0})
  assert.equal(sent.length,1)
  assert.deepEqual(await listDueApprovalNotificationIds(opts),[])
})

test('expired delivery and changed shop scope cannot send stale hints',async()=>{
  const {dispatchApprovalNotificationPage}=await import('../src/approval-notification-outbox.mjs')
  const x=await setup()
  await submitApproval(x.opts(x.owner),x.signed())
  await deliveryDevice(x,x.admin,'synthetic-expiring-admin')
  x.setTime(1000+86400000)
  const messaging={sendEach:async()=>assert.fail('expired hint must not send')}
  await dispatchApprovalNotificationPage(deliveryOptions(x,messaging),deliveryRef(x).id)
  assert.equal((await deliveryRef(x).get()).data().deliveryState,'EXPIRED')
  const y=await setup()
  await submitApproval(y.opts(y.owner),y.signed())
  await deliveryDevice(y,y.admin,'synthetic-stale-scope')
  await y.shop.collection('sync').doc('live').update({checkoutFence:1})
  await dispatchApprovalNotificationPage(deliveryOptions(y,messaging),deliveryRef(y).id)
  assert.equal((await deliveryRef(y).get()).data().deliveryState,'SUPERSEDED')
})

test('retry is bounded; the durable approval remains available despite delivery failure',async()=>{
  const {dispatchApprovalNotificationPage,listDueApprovalNotificationIds}=await import('../src/approval-notification-outbox.mjs')
  const x=await setup()
  await submitApproval(x.opts(x.owner),x.signed())
  await deliveryDevice(x,x.admin,'synthetic-retry-admin')
  let calls=0
  const opts=deliveryOptions(x,{sendEach:async()=>{calls++;throw Error('synthetic network failure')}})
  for(let i=0;i<5;i++){
    await dispatchApprovalNotificationPage(opts,deliveryRef(x).id)
    x.setTime((await deliveryRef(x).get()).data().nextAttemptAt)
  }
  assert.equal(calls,5)
  assert.equal((await deliveryRef(x).get()).data().deliveryState,'FAILED')
  await dispatchApprovalNotificationPage(opts,deliveryRef(x).id)
  assert.equal(calls,5)
  assert.deepEqual(await listDueApprovalNotificationIds(opts),[])
  assert.equal((await getApproval(x.opts(x.admin),{requestId:x.input.requestId})).status,'PENDING')
})

test('abandoned delivery lease can be recovered without overwriting its newer outcome',async()=>{
  const {dispatchApprovalNotificationPage,listDueApprovalNotificationIds}=await import('../src/approval-notification-outbox.mjs')
  const x=await setup()
  await submitApproval(x.opts(x.owner),x.signed())
  await deliveryDevice(x,x.admin,'synthetic-lease-admin')
  let entered,release
  const started=new Promise(resolve=>{entered=resolve})
  const paused=new Promise(resolve=>{release=resolve})
  const first=dispatchApprovalNotificationPage(deliveryOptions(x,{sendEach:async messages=>{
    entered();await paused
    return {responses:messages.map(()=>({success:false,error:{code:'messaging/server-unavailable'}}))}
  }}),deliveryRef(x).id)
  await started
  const lease=(await deliveryRef(x).get()).data()
  assert.deepEqual(await listDueApprovalNotificationIds(x.opts(x.admin)),[])
  x.setTime(lease.leaseUntil)
  assert.deepEqual(await listDueApprovalNotificationIds(x.opts(x.admin)),[deliveryRef(x).id])
  await dispatchApprovalNotificationPage(deliveryOptions(x,{sendEach:async messages=>success(messages)}),deliveryRef(x).id)
  const result=(await deliveryRef(x).get()).data()
  assert.equal(result.deliveryState,'DISPATCHED')
  assert.equal(result.acceptedCount,1)
  release();await first
  assert.deepEqual((await deliveryRef(x).get()).data(),result)
})

test('authorized inbox returns only bounded current requester name and role, never private profile fields',async()=>{
  const x=await setup()
  await x.shop.collection('members').doc(x.owner.localId).update({displayName:'Ravi',email:'synthetic@example.test',phone:'12345'})
  const created=await submitApproval(x.opts(x.owner),x.signed())
  assert.equal(created.requesterDisplay,undefined)
  const detail=await getApproval(x.opts(x.admin),{requestId:x.input.requestId})
  assert.deepEqual(detail.requesterDisplay,{name:'Ravi',role:'owner'})
  const inbox=await listApprovals(x.opts(x.admin),{mode:'review',after:null,limit:1})
  assert.deepEqual(inbox.items[0].requesterDisplay,{name:'Ravi',role:'owner'})
  assert.equal(inbox.reviewAllowed,true)
  assert.equal((await listApprovals(x.opts(x.owner),{mode:'my',after:null,limit:1})).reviewAllowed,false)
  await assert.rejects(()=>getApproval(x.opts(x.staff),{requestId:x.input.requestId}),getError('denied'))
  await x.shop.collection('members').doc(x.owner.localId).update({displayName:'bad\u202ename'})
  assert.deepEqual((await getApproval(x.opts(x.admin),{requestId:x.input.requestId})).requesterDisplay,{name:null,role:'owner'})
})

const notificationTokenHash=token=>createHash('sha256').update(token).digest('hex')
function notificationKey(){
  const keys=generateKeyPairSync('ec',{namedCurve:'prime256v1'})
  const publicKeySpki=keys.publicKey.export({type:'spki',format:'der'}).toString('base64url')
  return {...keys,publicKeySpki,installationId:readDeviceKey(publicKeySpki).installationId}
}
async function beginNotification(x,actor,key,token,operation='bind'){
  const {beginApprovalNotificationBinding,notificationBindingProofBytes}=await import('../src/approval-notification-binding.mjs')
  const challenge=await beginApprovalNotificationBinding(x.opts(actor),{
    scope:x.input.scope,publicKeySpki:key.publicKeySpki,tokenHash:notificationTokenHash(token),operation
  })
  return {challenge,command:{scope:x.input.scope,challengeId:challenge.challengeId,token,
    signature:sign('sha256',notificationBindingProofBytes(challenge),key.privateKey).toString('base64url')}}
}

test('notification bind verifies current Auth and key, rotates accounts and refuses stale replay',async()=>{
  const {finishApprovalNotificationBinding}=await import('../src/approval-notification-binding.mjs')
  const x=await setup(),key=notificationKey(),token='synthetic-notifier-token'
  const first=await beginNotification(x,x.admin,key,token)
  assert.equal(first.challenge.tokenHash,notificationTokenHash(token))
  assert.equal(first.challenge.expectedBindingId,null)
  await assert.rejects(()=>finishApprovalNotificationBinding(x.opts(x.owner),first.command),getError('denied'))
  const forged={...first.command,signature:sign('sha256',Buffer.from('wrong-key'),notificationKey().privateKey).toString('base64url')}
  await assert.rejects(()=>finishApprovalNotificationBinding(x.opts(x.admin),forged),getError('denied'))
  await assert.rejects(()=>finishApprovalNotificationBinding(x.opts(x.admin),{...first.command,token:'different'}),getError('denied'))
  const result=await finishApprovalNotificationBinding(x.opts(x.admin),first.command)
  assert.equal(result.installationId,key.installationId)
  assert.ok(result.bindingId)
  assert.equal(Object.hasOwn(result,'token'),false)
  const device=x.shop.collection('approvalNotificationDevices').doc(key.installationId)
  assert.equal((await device.get()).data().uid,x.admin.localId)
  assert.deepEqual(await finishApprovalNotificationBinding(x.opts(x.admin),first.command),result)
  const other=notificationKey(),conflict=await beginNotification(x,x.second,other,token)
  await assert.rejects(()=>finishApprovalNotificationBinding(x.opts(x.second),conflict.command),getError('conflict'))
  // Same physical key switches to another currently authorized account.
  const switched=await beginNotification(x,x.owner,key,token)
  assert.equal(switched.challenge.expectedBindingId,result.bindingId)
  const current=await finishApprovalNotificationBinding(x.opts(x.owner),switched.command)
  assert.notEqual(current.bindingId,result.bindingId)
  assert.equal((await device.get()).data().uid,x.owner.localId)
  await assert.rejects(()=>finishApprovalNotificationBinding(x.opts(x.admin),first.command),getError('stale'))
})

test('token rotation and signed unregister release only the exact current account binding',async()=>{
  const {finishApprovalNotificationBinding}=await import('../src/approval-notification-binding.mjs')
  const x=await setup(),key=notificationKey(),token='synthetic-old-notifier'
  const old=await beginNotification(x,x.admin,key,token)
  const bound=await finishApprovalNotificationBinding(x.opts(x.admin),old.command)
  const otherToken='synthetic-new-notifier',rotation=await beginNotification(x,x.admin,key,otherToken)
  const rotated=await finishApprovalNotificationBinding(x.opts(x.admin),rotation.command)
  assert.notEqual(rotated.bindingId,bound.bindingId)
  const claims=x.shop.collection('approvalNotificationTokenClaims')
  assert.equal((await claims.doc(notificationTokenHash(token)).get()).exists,false)
  assert.equal((await claims.doc(notificationTokenHash(otherToken)).get()).data().bindingId,rotated.bindingId)
  await assert.rejects(()=>beginNotification(x,x.owner,key,otherToken,'unbind'),getError('denied'))
  const logout=await beginNotification(x,x.admin,key,otherToken,'unbind')
  const removed=await finishApprovalNotificationBinding(x.opts(x.admin),logout.command)
  assert.equal(removed.bindingId,null)
  assert.equal((await claims.doc(notificationTokenHash(otherToken)).get()).exists,false)
  assert.equal((await x.shop.collection('approvalNotificationDevices').doc(key.installationId).get()).exists,false)
  assert.deepEqual(await finishApprovalNotificationBinding(x.opts(x.admin),logout.command),removed)
  const next=await beginNotification(x,x.owner,key,otherToken)
  await finishApprovalNotificationBinding(x.opts(x.owner),next.command)
  await assert.rejects(()=>finishApprovalNotificationBinding(x.opts(x.admin),logout.command),getError('stale'))
})

test('notification challenges expire, verify current membership/scope, and rate limit issuance',async()=>{
  const {finishApprovalNotificationBinding}=await import('../src/approval-notification-binding.mjs')
  const x=await setup(),key=notificationKey(),token='synthetic-limited-notifier'
  const expired=await beginNotification(x,x.staff,key,token)
  x.setTime(expired.challenge.expiresAt)
  await assert.rejects(()=>finishApprovalNotificationBinding(x.opts(x.staff),expired.command),getError('denied'))
  const revoked=await beginNotification(x,x.staff,key,token)
  await x.shop.collection('members').doc(x.staff.localId).update({active:false})
  await assert.rejects(()=>finishApprovalNotificationBinding(x.opts(x.staff),revoked.command),getError('denied'))
  const stale=await beginNotification(x,x.admin,key,token)
  await x.shop.collection('sync').doc('live').update({checkoutFence:1})
  await assert.rejects(()=>finishApprovalNotificationBinding(x.opts(x.admin),stale.command),getError('stale'))
  const y=await setup()
  for(let i=0;i<20;i++)await beginNotification(y,y.admin,key,token)
  await assert.rejects(()=>beginNotification(y,y.admin,key,token),getError('conflict'))
})

test('terminal invalid token pruning releases an exact notification token claim',async()=>{
  const {finishApprovalNotificationBinding}=await import('../src/approval-notification-binding.mjs')
  const {dispatchApprovalNotificationPage}=await import('../src/approval-notification-outbox.mjs')
  const x=await setup(),key=notificationKey(),token='synthetic-prune-notifier'
  const proposed=await beginNotification(x,x.admin,key,token)
  await finishApprovalNotificationBinding(x.opts(x.admin),proposed.command)
  await submitApproval(x.opts(x.owner),x.signed())
  await dispatchApprovalNotificationPage(deliveryOptions(x,{sendEach:async messages=>
    ({responses:messages.map(()=>({success:false,error:{code:'messaging/registration-token-not-registered'}}))})}),deliveryRef(x).id)
  assert.equal((await x.shop.collection('approvalNotificationDevices').doc(key.installationId).get()).exists,false)
  assert.equal((await x.shop.collection('approvalNotificationTokenClaims').doc(notificationTokenHash(token)).get()).exists,false)
})

async function pendingApplicant(x,{verified=true}={}){
  const p=await user()
  if(verified){
    await auth.updateUser(p.localId,{emailVerified:true})
    const res=await fetch(`http://${host}/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=synthetic-key`,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({email:p.email,password:'synthetic-password-123',returnSecureToken:true})})
    assert.equal(res.status,200);p.idToken=(await res.json()).idToken
  }
  await x.shop.set({name:'Synthetic shop'},{merge:true})
  await x.shop.collection('members').doc(p.localId).set({active:false,role:'pendingApproval',permissions:[],email:p.email,displayName:'Applicant'})
  return p
}
test('verified pending applicant creates only own shop-access request, Admin grants exact role atomically',async()=>{
  const x=await setup(),p=await pendingApplicant(x),bad=await pendingApplicant(x,{verified:false}),request={requestId:randomUUID(),reason:'Join shop'}
  await assert.rejects(()=>submitShopAccessApproval(x.opts(bad),request),getError('denied'))
  await assert.rejects(()=>submitShopAccessApproval(x.opts(x.owner),request),getError('denied'))
  await assert.rejects(()=>submitShopAccessApproval(x.opts(p),{...request,scope:x.input.scope}),getError('invalid'))
  const record=await submitShopAccessApproval(x.opts(p),request)
  assert.equal(record.type,'SHOP_ACCESS');assert.equal(record.scope,undefined);assert.equal(record.requesterUid,undefined)
  const stored=(await x.shop.collection('approvals').doc(record.requestId).get()).data();assert.equal(stored.requesterUid,p.localId);assert.deepEqual(stored.scope,x.input.scope)
  assert.deepEqual(await submitShopAccessApproval(x.opts(p),request),record)
  await assert.rejects(()=>submitShopAccessApproval(x.opts(p),{...request,requestId:randomUUID()}),getError('conflict'))
  await assert.rejects(()=>getApproval(x.opts(x.staff),{requestId:record.requestId}),getError('denied'))
  await assert.rejects(()=>getApproval(x.opts(bad),{requestId:record.requestId}),getError('denied'))
  await assert.rejects(()=>submitShopAccessApproval(x.opts(bad),request),getError('denied'))
  const mine=(await listApprovals(x.opts(p),{mode:'my',after:null,limit:10})).items[0];assert.equal(mine.requestId,record.requestId);assert.equal(mine.scope,undefined)
  assert.equal((await getApproval(x.opts(p),{requestId:record.requestId})).scope,undefined)
  assert.equal((await listApprovals(x.opts(p),{mode:'review',after:null,limit:10})).reviewAllowed,false)
  assert.equal((await listApprovals(x.opts(x.admin),{mode:'review',after:null,limit:10})).items[0].requestId,record.requestId)
  const command={...decision(record),grant:{role:'staff',permissions:['receiveStock','checkout']}}
  await assert.rejects(()=>reviewApproval(x.opts(x.staff),command),getError('denied'))
  await assert.rejects(()=>reviewApproval(x.opts(x.admin),{...command,grant:{role:'admin',permissions:[]}}),getError('invalid'))
  const [a,b]=await Promise.allSettled([reviewApproval(x.opts(x.admin),command),reviewApproval(x.opts(x.second),{...command,grant:{role:'owner',permissions:[]}})])
  assert.equal([a,b].filter(r=>r.status==='fulfilled').length,1)
  const winner=a.status==='fulfilled'?a.value:b.value,member=(await x.shop.collection('members').doc(p.localId).get()).data()
  assert.equal(winner.effect.state,'COMPLETED');assert.equal(member.active,true);assert.equal(member.role,winner.decision.grant.role);assert.deepEqual(member.permissions,winner.decision.grant.permissions)
  assert.equal(member.email,p.email);assert.equal(member.displayName,'Applicant')
  assert.equal(member.grantRevision,1); const grantReceipt=(await x.shop.collection('memberGrantOperations').doc('approval-'+record.requestId).get()).data()
  assert.deepEqual(grantReceipt.provenance,{source:'APPROVAL',requestId:record.requestId,decisionRevision:winner.revision})
  assert.equal(grantReceipt.result.grantRevision,1)
  assert.deepEqual(await reviewApproval(x.opts(a.status==='fulfilled'?x.admin:x.second),a.status==='fulfilled'?command:{...command,grant:{role:'owner',permissions:[]}}),winner)
  assert.equal((await x.shop.collection('approvalEvents').get()).size,2);assert.equal((await x.shop.collection('approvalNotificationOutbox').get()).size,2)
  assert.equal((await x.shop.collection('checkoutAuthority').doc('current').get()).exists,false)
  assert.equal((await x.shop.collection('stockBalances').get()).size,0)
})
test('pending applicant can cancel, reject leaves membership pending and legacy approval invalidates stale request',async()=>{
  const x=await setup(),p=await pendingApplicant(x)
  const create=()=>submitShopAccessApproval(x.opts(p),{requestId:randomUUID(),reason:'Join'})
  const first=await create(),cancelled=await withdrawApproval(x.opts(p),{requestId:first.requestId,expectedRevision:1})
  assert.equal(cancelled.status,'CANCELLED')
  const next=await create(),rejected=await reviewApproval(x.opts(x.admin),decision(next,'REJECTED','Not now'))
  assert.equal(rejected.status,'REJECTED');assert.equal((await x.shop.collection('members').doc(p.localId).get()).data().active,false)
  const last=await create();await x.shop.collection('members').doc(p.localId).update({active:true,role:'staff',permissions:['checkout']})
  const stale=await reviewApproval(x.opts(x.admin),{...decision(last),grant:{role:'owner',permissions:['editProducts']}})
  assert.equal(stale.status,'INVALIDATED');assert.deepEqual((await x.shop.collection('members').doc(p.localId).get()).data().permissions,['checkout'])
})

test('Shop access review after Auth verification is revoked cannot grant membership',async()=>{
  const x=await setup(),p=await pendingApplicant(x),record=await submitShopAccessApproval(x.opts(p),{requestId:randomUUID(),reason:'Join'})
  await auth.updateUser(p.localId,{emailVerified:false})
  const outcome=await reviewApproval(x.opts(x.admin),{...decision(record),grant:{role:'owner',permissions:[]}})
  assert.equal(outcome.status,'INVALIDATED');assert.equal((await x.shop.collection('members').doc(p.localId).get()).data().active,false)
})

async function replacementSetup(){
  const x=await setup(),oldKeys=generateKeyPairSync('ec',{namedCurve:'prime256v1'})
  const publicKeySpki=oldKeys.publicKey.export({type:'spki',format:'der'}).toString('base64url')
  const {installationId}=readDeviceKey(publicKeySpki)
  const old={schemaVersion:1,state:'active',datasetId:x.input.scope.datasetId,liveEpoch:x.input.scope.liveEpoch,
    authorityEpoch:7,primaryInstallationId:installationId,publicKeySpki,lastConfirmedSequence:15}
  const current=x.shop.collection('checkoutAuthority').doc('current')
  await current.set(old)
  const input={...x.input,type:'PRIMARY_DEVICE_REPLACEMENT',target:{...x.input.target,
    prior:{state:'active',authorityEpoch:7,installationId}}}
  const transition=x.shop.collection('checkoutAuthorityTransitions').doc('7')
  return {...x,input,old,current,transition}
}

test('signed replacement approval requests normal drain of old primary only, atomically and exactly once',async()=>{
  const x=await replacementSetup(),stock=x.shop.collection('stockBalances').doc('synthetic')
  await stock.set({onHand:9})
  const created=await submitApproval(x.opts(x.owner),x.signed(x.input))
  assert.equal(created.status,'PENDING')
  assert.deepEqual((await x.current.get()).data(),x.old)
  assert.equal((await x.transition.get()).exists,false)
  const cmd=decision(x.input),result=await reviewApproval(x.opts(x.admin),cmd)
  assert.equal(result.status,'APPROVED')
  assert.deepEqual(result.effect,{state:'COMPLETED',result:{kind:'PRIMARY_DRAIN_REQUESTED',state:'draining',authorityEpoch:7}})
  assert.deepEqual((await x.current.get()).data(),{...x.old,state:'draining'})
  const transition=(await x.transition.get()).data()
  assert.equal(transition.mode,'normal');assert.equal(transition.state,'draining')
  assert.equal(transition.requestedBy,x.admin.localId);assert.equal(transition.installationId,x.old.primaryInstallationId)
  assert.equal((await stock.get()).data().onHand,9)
  const signal=(await x.shop.collection('primaryCheckoutSignals').doc('current').get()).data()
  assert.deepEqual(await reviewApproval(x.opts(x.admin),cmd),result)
  assert.deepEqual((await x.transition.get()).data(),transition)
  assert.deepEqual((await x.shop.collection('primaryCheckoutSignals').doc('current').get()).data(),signal)
  assert.equal((await x.shop.collection('approvalEvents').get()).size,2)
  assert.equal((await x.shop.collection('approvalConflictKeys').get()).size,0)
})

test('stale replacement authority invalidates; different target cannot hold a competing old authority lock',async()=>{
  const x=await replacementSetup()
  await submitApproval(x.opts(x.owner),x.signed(x.input))
  const otherKeys=generateKeyPairSync('ec',{namedCurve:'prime256v1'}),publicKeySpki=otherKeys.publicKey.export({type:'spki',format:'der'}).toString('base64url')
  const {installationId}=readDeviceKey(publicKeySpki)
  await x.shop.collection('checkoutInstallations').doc(installationId).set({schemaVersion:1,installationId,publicKeySpki,
    enrolledUid:x.owner.localId,datasetId:x.input.scope.datasetId,liveEpoch:x.input.scope.liveEpoch})
  const other={...x.input,requestId:randomUUID(),target:{...x.input.target,installationId}}
  await assert.rejects(()=>submitApproval(x.opts(x.owner),x.signed(other,otherKeys.privateKey)),getError('conflict'))
  await x.current.update({state:'recovery-required'})
  const result=await reviewApproval(x.opts(x.admin),decision(x.input))
  assert.equal(result.status,'INVALIDATED');assert.equal(result.effect.state,'NOT_STARTED')
  assert.equal((await x.transition.get()).exists,false)
  assert.equal((await x.current.get()).data().state,'recovery-required')
})

test('permission change derives current exact grant snapshot and commits only missing requested permissions with IAM provenance',async()=>{
  const x=await setup(),member=x.shop.collection('members').doc(x.owner.localId)
  await member.update({grantRevision:4,permissions:['receiveStock']})
  const cmd={requestId:randomUUID(),permissionIds:['readSales'],reason:'Need sales reports'}
  await assert.rejects(()=>submitPermissionChangeApproval(x.opts(x.owner),{...cmd,permissionIds:['checkout']}),getError('invalid'))
  await assert.rejects(()=>submitPermissionChangeApproval(x.opts(x.owner),{...cmd,subjectUid:x.staff.localId}),getError('invalid'))
  await assert.rejects(()=>submitPermissionChangeApproval(x.opts(x.admin),cmd),getError('denied'))
  const record=await submitPermissionChangeApproval(x.opts(x.owner),cmd)
  assert.deepEqual(record.target,{subjectUid:x.owner.localId,role:'owner',priorPermissions:['receiveStock'],permissionIds:['readSales'],expectedGrantRevision:4})
  assert.equal(record.status,'PENDING')
  assert.deepEqual(await submitPermissionChangeApproval(x.opts(x.owner),cmd),record)
  await assert.rejects(()=>submitPermissionChangeApproval(x.opts(x.owner),{...cmd,requestId:randomUUID(),permissionIds:['editProducts']}),getError('conflict'))
  await assert.rejects(()=>reviewApproval(x.opts(x.owner),decision(record)),getError('denied'))
  await assert.rejects(()=>getApproval(x.opts(x.staff),{requestId:record.requestId}),getError('denied'))
  const approved=await reviewApproval(x.opts(x.admin),decision(record))
  assert.equal(approved.status,'APPROVED')
  assert.deepEqual(approved.effect,{state:'COMPLETED',result:{kind:'PERMISSION_GRANTED',role:'owner',active:true,permissions:['readSales','receiveStock'],grantRevision:5}})
  assert.deepEqual((await member.get()).data(),{active:true,role:'owner',permissions:['readSales','receiveStock'],grantRevision:5})
  const receipt=(await x.shop.collection('memberGrantOperations').doc('approval-'+record.requestId).get()).data()
  const event=(await x.shop.collection('memberGrantEvents').doc('approval-'+record.requestId).get()).data()
  assert.deepEqual(receipt.provenance,{source:'APPROVAL',requestId:record.requestId,decisionRevision:approved.revision})
  assert.deepEqual(event.result,receipt.result)
  assert.deepEqual(await reviewApproval(x.opts(x.admin),decision(record)),approved)
  assert.equal((await x.shop.collection('memberGrantEvents').get()).size,1)
  assert.equal((await x.shop.collection('approvalEvents').get()).size,2)
  assert.equal((await x.shop.collection('checkoutAuthority').doc('current').get()).exists,false)
})

test('permission request stale after direct revision change invalidates without overwriting the direct grant',async()=>{
  const x=await setup(),member=x.shop.collection('members').doc(x.staff.localId)
  await member.update({grantRevision:2})
  const record=await submitPermissionChangeApproval(x.opts(x.staff),{requestId:randomUUID(),permissionIds:['receiveStock'],reason:'Receive parts'})
  const {applyGrantMutation}=await import('../src/permission-grants.mjs')
  await db.runTransaction(tx=>applyGrantMutation(tx,x.shop,{actorUid:x.admin.localId,subjectUid:x.staff.localId,mutationId:randomUUID(),expectedGrantRevision:2,
    intent:{kind:'DIRECT_EDIT',role:'staff',active:true,permissions:['checkout','readSales']}},{provenance:{source:'DIRECT'}}))
  const stale=await reviewApproval(x.opts(x.admin),decision(record))
  assert.equal(stale.status,'INVALIDATED');assert.equal(stale.effect.state,'NOT_STARTED')
  assert.deepEqual((await member.get()).data(),{active:true,role:'staff',permissions:['checkout','readSales'],grantRevision:3})
  assert.equal((await x.shop.collection('memberGrantOperations').doc('approval-'+record.requestId).get()).exists,false)
})

test('permission creation rejects revisionless active members unless trusted transition flag is explicit',async()=>{
  const x=await setup(),cmd={requestId:randomUUID(),permissionIds:['receiveStock'],reason:''}
  await assert.rejects(()=>submitPermissionChangeApproval(x.opts(x.staff),cmd),getError('denied'))
  const record=await submitPermissionChangeApproval({...x.opts(x.staff),allowRevisionlessTransition:true},cmd)
  assert.equal(record.target.expectedGrantRevision,0)
  const approved=await reviewApproval({...x.opts(x.admin),allowRevisionlessTransition:true},decision(record))
  assert.equal(approved.effect.result.grantRevision,1)
})
