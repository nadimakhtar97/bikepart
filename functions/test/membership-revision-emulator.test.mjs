import test from 'node:test'
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { initializeApp, deleteApp } from 'firebase-admin/app'
import { getFirestore } from 'firebase-admin/firestore'
import { classifyMembershipRevision,planMembershipRevision,initializeMembershipRevision } from '../src/membership-revision.mjs'
import { applyGrantMutation } from '../src/permission-grants.mjs'

const projectId='demo-bikepart-permissions'
assert.match(process.env.FIRESTORE_EMULATOR_HOST??'',/^(127\.0\.0\.1|localhost):\d+$/,'local synthetic Firestore required')
const gate={protocol:1,rulesCutoverVerified:true}

test('real transaction preserves legacy grants/profile, replays initialization and fences subsequent grant',async()=>{
  const app=initializeApp({projectId},randomUUID())
  try{
    const db=getFirestore(app),shop=db.doc(`shops/${randomUUID()}`),member=shop.collection('members').doc('member')
    const old={role:'owner',active:true,permissions:['readSales','checkout'],displayName:'Synthetic preserved',phone:'synthetic'}
    await member.set(old)
    await shop.collection('members').doc('admin').set({role:'admin',active:true,permissions:[]})
    const plan=planMembershipRevision(await member.get())
    assert.equal(classifyMembershipRevision(old),'INITIALIZE')
    assert.equal((await member.get()).data().grantRevision,undefined)
    const apply=()=>db.runTransaction(tx=>initializeMembershipRevision(tx,shop,plan,gate))
    const results=await Promise.all([apply(),apply()])
    assert.equal(results.filter(r=>r.replayed===false).length,1)
    assert.equal(results.filter(r=>r.replayed===true).length,1)
    assert.deepEqual((await member.get()).data(),{...old,grantRevision:1})
    assert.equal((await shop.collection('memberGrantRevisionInitializations').get()).size,1)
    // The strict default writer refuses revisionless data, but now requires
    // exact revision1 and returns revision2 without changing inherited Owner Checkout.
    const changed=await db.runTransaction(tx=>applyGrantMutation(tx,shop,{actorUid:'admin',subjectUid:'member',
      mutationId:randomUUID(),expectedGrantRevision:1,intent:{kind:'DIRECT_EDIT',role:'owner',active:true,permissions:['readSales']}},
      {provenance:{source:'DIRECT'}}))
    assert.equal(changed.grantRevision,2)
    assert.deepEqual(await apply(),{grantRevision:1,replayed:true})
    assert.deepEqual((await member.get()).data(),{...old,...changed})
  }finally{await deleteApp(app)}
})

test('real Firestore review stamp detects profile or grant change and leaves protected/invalid rows untouched',async()=>{
  const app=initializeApp({projectId},randomUUID())
  try{
    const db=getFirestore(app),shop=db.doc(`shops/${randomUUID()}`),member=shop.collection('members').doc('member')
    const old={role:'staff',active:false,permissions:['checkout'],displayName:'Synthetic'}
    await member.set(old)
    const plan=planMembershipRevision(await member.get())
    await member.update({displayName:'Synthetic changed'})
    await assert.rejects(db.runTransaction(tx=>initializeMembershipRevision(tx,shop,plan,gate)),/stale-review/)
    assert.deepEqual((await member.get()).data(),{...old,displayName:'Synthetic changed'})
    for(const [uid,row,kind] of [
      ['admin',{active:true,role:'admin',permissions:[]},'PROTECTED_ADMIN'],
      ['pending',{active:false,role:'pendingApproval',permissions:[]},'PENDING'],
      ['unknown',{active:true,role:'staff',permissions:['future']},'BLOCKED'],
      ['duplicate',{active:true,role:'staff',permissions:['checkout','checkout']},'BLOCKED'],
      ['zero',{active:true,role:'staff',permissions:[],grantRevision:0},'BLOCKED']
    ]){
      const ref=shop.collection('members').doc(uid);await ref.set(row)
      const snapshot=await ref.get();assert.equal(classifyMembershipRevision(snapshot.data()),kind)
      assert.throws(()=>planMembershipRevision(snapshot),/not-initializable/)
      assert.deepEqual((await ref.get()).data(),row)
    }
    assert.equal((await shop.collection('memberGrantRevisionInitializations').get()).size,0)
  }finally{await deleteApp(app)}
})
