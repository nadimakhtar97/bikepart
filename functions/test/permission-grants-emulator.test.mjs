import assert from 'node:assert/strict'
import test from 'node:test'
import {randomUUID} from 'node:crypto'
import {db} from './helpers.mjs'
import {applyGrantMutation} from '../src/permission-grants.mjs'
import {getAuth} from 'firebase-admin/auth'
import {initializeApp,deleteApp} from 'firebase-admin/app'

test('real local transactions serialize competing revisions and exact response-loss retries',async()=>{
  const shop=db.doc('shops/'+randomUUID())
  const actor=shop.collection('members').doc('admin')
  const subject=shop.collection('members').doc('member')
  await actor.set({active:true,role:'admin',permissions:[]})
  await subject.set({active:true,role:'staff',permissions:[],grantRevision:1,displayName:'Synthetic'})
  const command=permissions=>({actorUid:'admin',subjectUid:'member',mutationId:randomUUID(),
    expectedGrantRevision:1,intent:{kind:'DIRECT_EDIT',role:'staff',active:true,permissions}})
  const changes=[command(['checkout']),command(['readSales'])]
  const run=c=>db.runTransaction(tx=>applyGrantMutation(tx,shop,c))
  const results=await Promise.allSettled(changes.map(run))
  assert.equal(results.filter(r=>r.status==='fulfilled').length,1)
  const winner=results.findIndex(r=>r.status==='fulfilled')
  assert.equal(results[1-winner].reason.code,'stale-revision')
  const result=results[winner].value
  assert.deepEqual(await run(changes[winner]),result)
  assert.deepEqual((await subject.get()).data(),{...result,displayName:'Synthetic'})
  assert.equal((await shop.collection('memberGrantOperations').get()).size,1)
  assert.equal((await shop.collection('memberGrantEvents').get()).size,1)
  await actor.update({active:false})
  await assert.rejects(run(changes[winner]),e=>e.code==='denied')
})

test('real local Auth verified applicant admission and revisionless transition are explicit',async()=>{
  const app=initializeApp({projectId:'demo-bikepart-permissions'},randomUUID())
  try {
    const auth=getAuth(app)
    const applicant=await auth.createUser({email:randomUUID()+'@example.test',emailVerified:true})
    const shop=db.doc('shops/'+randomUUID())
    const actor=shop.collection('members').doc('admin')
    const subject=shop.collection('members').doc(applicant.uid)
    const member={active:false,role:'pendingApproval',permissions:[],email:applicant.email,displayName:'Synthetic'}
    await actor.set({active:true,role:'admin',permissions:[]})
    await subject.set(member)
    const command={actorUid:'admin',subjectUid:applicant.uid,mutationId:randomUUID(),
      expectedGrantRevision:0,intent:{kind:'ADMIT_PENDING',role:'owner',active:true,permissions:[]}}
    const verified=await auth.getUser(applicant.uid)
    const trustedApplicantEvidence={uid:verified.uid,email:verified.email,emailVerified:verified.emailVerified,disabled:verified.disabled}
    const run=options=>db.runTransaction(tx=>applyGrantMutation(tx,shop,command,options))
    await assert.rejects(run({trustedApplicantEvidence}),e=>e.code==='invalid-revision')
    const result=await run({allowRevisionlessTransition:true,trustedApplicantEvidence})
    assert.deepEqual((await subject.get()).data(),{...member,...result})
    assert.deepEqual(result,{role:'owner',active:true,permissions:[],grantRevision:1})
  } finally {await deleteApp(app)}
})
