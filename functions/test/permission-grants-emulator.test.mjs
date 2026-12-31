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
  const run=c=>db.runTransaction(tx=>applyGrantMutation(tx,shop,c,{provenance:{source:'DIRECT'}}))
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
    const run=options=>db.runTransaction(tx=>applyGrantMutation(tx,shop,command,{provenance:{source:'APPROVAL',requestId:command.mutationId,decisionRevision:2},...options}))
    await assert.rejects(run({trustedApplicantEvidence}),e=>e.code==='invalid-revision')
    const result=await run({allowRevisionlessTransition:true,trustedApplicantEvidence})
    assert.deepEqual((await subject.get()).data(),{...member,...result})
    assert.deepEqual(result,{role:'owner',active:true,permissions:[],grantRevision:1})
    // Use the same raw UUID from the other trusted source. These must have
    // unrelated immutable receipts and distinct exact replay evidence.
    const direct={...command,expectedGrantRevision:1,intent:{kind:'DIRECT_EDIT',role:'owner',active:true,permissions:['receiveStock']}}
    const runDirect=()=>db.runTransaction(tx=>applyGrantMutation(tx,shop,direct,{provenance:{source:'DIRECT'}}))
    const edited=await runDirect()
    assert.equal(edited.grantRevision,2)
    assert.deepEqual(await runDirect(),edited)
    assert.deepEqual(await run({allowRevisionlessTransition:true,trustedApplicantEvidence}),result)
    for(const collection of ['memberGrantOperations','memberGrantEvents']){
      const snap=await shop.collection(collection).get()
      assert.deepEqual(snap.docs.map(d=>d.id).sort(),['approval-'+command.mutationId,'direct-'+command.mutationId])
      assert.notEqual(snap.docs[0].data().commandDigest,snap.docs[1].data().commandDigest)
      assert.deepEqual(snap.docs[0].data().provenance,{source:'APPROVAL',requestId:command.mutationId,decisionRevision:2})
      assert.deepEqual(snap.docs[1].data().provenance,{source:'DIRECT'})
    }
  } finally {await deleteApp(app)}
})

test('real local atomic approved delta preflight competes with direct edit without losing old grants',async()=>{
  const shop=db.doc('shops/'+randomUUID())
  await shop.collection('members').doc('admin').set({active:true,role:'admin',permissions:[]})
  const subject=shop.collection('members').doc('member')
  await subject.set({active:true,role:'staff',permissions:['readSales'],grantRevision:1,displayName:'Synthetic'})
  const delta={actorUid:'admin',subjectUid:'member',mutationId:randomUUID(),expectedGrantRevision:1,
    intent:{kind:'APPROVE_PERMISSION_CHANGE',role:'staff',priorPermissions:['readSales'],permissionIds:['checkout']}}
  const direct={actorUid:'admin',subjectUid:'member',mutationId:randomUUID(),expectedGrantRevision:1,
    intent:{kind:'DIRECT_EDIT',role:'staff',active:true,permissions:['readSales','receiveStock']}}
  const {prepareGrantMutation}=await import('../src/permission-grants.mjs')
  const resultRef=shop.collection('syntheticApprovalResult').doc(delta.mutationId)
  const runDelta=()=>db.runTransaction(async tx=>{
    const prepared=await prepareGrantMutation(tx,shop,delta,{provenance:{source:'APPROVAL',requestId:delta.mutationId,decisionRevision:2}})
    if(prepared.replayed)return prepared.result
    prepared.commit()
    tx.create(resultRef,{result:prepared.result})
    return prepared.result
  })
  const runDirect=()=>db.runTransaction(tx=>applyGrantMutation(tx,shop,direct,{provenance:{source:'DIRECT'}}))
  const results=await Promise.allSettled([runDelta(),runDirect()])
  assert.equal(results.filter(r=>r.status==='fulfilled').length,1)
  const winner=results.findIndex(r=>r.status==='fulfilled')
  const loser=results[1-winner]
  assert.ok(['stale-grants','stale-revision'].includes(loser.reason.code))
  const result=results[winner].value
  assert.equal(result.grantRevision,2)
  assert.ok(result.permissions.includes('readSales'))
  assert.deepEqual((await subject.get()).data(),{...result,displayName:'Synthetic'})
  assert.deepEqual(await (winner===0?runDelta():runDirect()),result)
  assert.equal((await resultRef.get()).exists,winner===0)
  assert.equal((await shop.collection('memberGrantOperations').get()).size,1)
  assert.equal((await shop.collection('memberGrantEvents').get()).size,1)
})
