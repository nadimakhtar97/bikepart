import assert from 'node:assert/strict'
import test from 'node:test'
import {randomUUID} from 'node:crypto'
import {setTimeout as delay} from 'node:timers/promises'
import {getAuth} from 'firebase-admin/auth'
import {initializeApp,deleteApp} from 'firebase-admin/app'
import {getFirestore} from 'firebase-admin/firestore'
import {db,project} from './helpers.mjs'
import {runDirectGrantCommand} from '../src/direct-grant-adapter.mjs'

// helpers.mjs requires loopback Auth and Firestore and sets a demo-only project.
const host=process.env.FIREBASE_AUTH_EMULATOR_HOST
const password='synthetic-password-123'
const rejected=(promise,code)=>assert.rejects(promise,error=>error?.code===code)
async function user(auth) {
  const email=randomUUID()+'@example.test'
  const account=await auth.createUser({email,password,emailVerified:true})
  const response=await fetch('http://'+host+'/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=synthetic-key',{
    method:'POST',headers:{'Content-Type':'application/json'},
    body:JSON.stringify({email,password,returnSecureToken:true})
  })
  assert.equal(response.status,200)
  const signedIn=await response.json()
  assert.equal(signedIn.localId,account.uid)
  const decoded=await auth.verifyIdToken(signedIn.idToken,true)
  assert.equal(decoded.uid,account.uid)
  assert.equal(decoded.email_verified,true)
  return {uid:account.uid,idToken:signedIn.idToken,authTime:decoded.auth_time}
}

async function setup(action) {
  const app=initializeApp({projectId:project},randomUUID())
  const auth=getAuth(app)
  // The adapter gets a new SDK DB with explicit project; seed through a
  // separate test-only port so no previous query initializes its binding.
  const freshDb=getFirestore(app)
  try {
    const [admin,second,staff]=await Promise.all([user(auth),user(auth),user(auth)])
    const shopId='grant-'+randomUUID(),shop=db.doc('shops/'+shopId)
    await shop.set({testFixture:true})
    for(const actor of [admin,second])await shop.collection('members').doc(actor.uid).set({role:'admin',active:true,permissions:[]})
    const subject=shop.collection('members').doc(staff.uid)
    await subject.set({active:true,role:'staff',permissions:[],grantRevision:1,displayName:'Synthetic'})
    const opts=actor=>({auth,db:freshDb,idToken:actor.idToken,expectedAuthenticatedUid:actor.uid,
      config:{projectId:project,shopId,grantWriterProtocol:1}})
    const command=permissions=>({subjectUid:staff.uid,mutationId:randomUUID(),expectedGrantRevision:1,
      role:'staff',active:true,permissions})
    await action({auth,shop,subject,admin,second,staff,opts,command})
  } finally {
    await freshDb.terminate()
    await deleteApp(app)
  }
}

test('local verified Auth and SDK default DB bind direct grants, reject scope, serialize race and retain exactly one receipt',async()=>{
  await setup(async x=>{
    const a=x.command(['checkout']),b=x.command(['readSales']),calls=[x.admin,x.second],commands=[a,b]
    const run=(actor,command)=>runDirectGrantCommand(x.opts(actor),command)
    for(const data of [{...a,shopId:'other'},{...a,actorUid:x.second.uid},{...a,config:{grantWriterProtocol:1}}])
      await rejected(run(x.admin,data),'invalid-command')
    await rejected(run(x.staff,a),'denied')
    await rejected(runDirectGrantCommand({...x.opts(x.admin),expectedAuthenticatedUid:x.second.uid},a),'denied')
    assert.equal((await x.subject.get()).data().grantRevision,1)
    const outcomes=await Promise.allSettled(commands.map((command,i)=>run(calls[i],command)))
    assert.equal(outcomes.filter(o=>o.status==='fulfilled').length,1)
    const winner=outcomes.findIndex(o=>o.status==='fulfilled'),result=outcomes[winner].value
    assert.equal(outcomes[1-winner].reason.code,'stale-revision')
    assert.deepEqual(await run(calls[winner],commands[winner]),result)
    assert.deepEqual((await x.subject.get()).data(),{...result,displayName:'Synthetic'})
    assert.equal(result.grantRevision,2)
    const events=await x.shop.collection('memberGrantEvents').get(),receipts=await x.shop.collection('memberGrantOperations').get()
    assert.equal(events.size,1)
    assert.equal(receipts.size,1)
    assert.equal(events.docs[0].id,'direct-'+commands[winner].mutationId)
    assert.equal(receipts.docs[0].id,'direct-'+commands[winner].mutationId)
    assert.equal(events.docs[0].data().actorUid,calls[winner].uid)
    assert.deepEqual(events.docs[0].data().provenance,{source:'DIRECT'})
    assert.deepEqual(receipts.docs[0].data().provenance,{source:'DIRECT'})
    assert.deepEqual(receipts.docs[0].data().result,result)
    assert.equal((await x.shop.collection('stockBalances').get()).size,0)
    assert.equal((await x.shop.collection('checkoutAuthority').get()).size,0)
  })
})

test('disabled and revoked real local Auth tokens cannot mutate or recover grant receipt',async t=>{
  await setup(async x=>{
    const command=x.command(['checkout'])
    const result=await runDirectGrantCommand(x.opts(x.admin),command)
    assert.equal(result.grantRevision,2)
    await x.auth.updateUser(x.admin.uid,{disabled:true})
    await assert.rejects(x.auth.verifyIdToken(x.admin.idToken,true),e=>e.code==='auth/user-disabled')
    await rejected(runDirectGrantCommand(x.opts(x.admin),command),'denied')

    // Firebase records validSince in seconds. Revoke in a later second than
    // the authenticated token to avoid equal-timestamp false positives.
    const millisecondsUntilLater=(x.second.authTime+1)*1000-Date.now()+100
    if(millisecondsUntilLater>0)await delay(millisecondsUntilLater)
    await x.auth.revokeRefreshTokens(x.second.uid)
    const revokedRecord=await x.auth.getUser(x.second.uid)
    const validAfter=Date.parse(revokedRecord.tokensValidAfterTime)
    const attempted={...x.command(['readSales']),expectedGrantRevision:2}
    if(!Number.isFinite(validAfter)||validAfter<=x.second.authTime*1000) {
      // A local emulator may fail to model revocation. Report the gap; never
      // count a synthetic thrown error as real revocation coverage.
      t.diagnostic('Auth emulator did not expose a later tokensValidAfterTime; real revocation assertion unavailable')
      t.diagnostic('The pure adapter test separately verifies a rejected token fails closed')
    } else {
      await assert.rejects(x.auth.verifyIdToken(x.second.idToken,true),e=>e.code==='auth/id-token-revoked')
      await rejected(runDirectGrantCommand(x.opts(x.second),attempted),'denied')
      assert.equal((await x.subject.get()).data().grantRevision,2)
      assert.equal((await x.shop.collection('memberGrantOperations').get()).size,1)
    }
    assert.deepEqual((await x.subject.get()).data(),{...result,displayName:'Synthetic'})
    assert.equal((await x.shop.collection('memberGrantEvents').get()).size,1)
  })
})
