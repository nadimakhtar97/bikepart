import assert from 'node:assert/strict'
import test from 'node:test'
import { applyGrantMutation } from '../../functions/src/permission-grants.mjs'

// A transaction port that buffers writes, checks reads-before-writes, and commits
// only on success. Actual Firestore transaction parity is a separate integration gate.
function fixture(subject = {active:true, role:'staff', permissions:[], grantRevision:1, displayName:'Fixture'}, admin = {active:true,role:'admin',permissions:[]}) {
  const docs = new Map([['members/admin',admin],['members/subject',subject]])
  const shop = {collection: collection => ({doc: id => collection+'/'+id})}
  async function run(command, options={}) {
    const writes = []
    const tx = {
      async getAll(...refs) {
        assert.equal(writes.length,0)
        return refs.map(ref=>({exists:docs.has(ref),data:()=>structuredClone(docs.get(ref))}))
      },
      update(ref,data){writes.push(['update',ref,data])},
      create(ref,data){writes.push(['create',ref,data])}
    }
    const result = await applyGrantMutation(tx,shop,{actorUid:'admin',...command},options)
    const next = new Map(docs)
    for(const [op,ref,data] of writes) {
      assert.equal(next.has(ref), op==='update')
      next.set(ref,op==='update'?{...next.get(ref),...data}:structuredClone(data))
    }
    for(const [ref,data] of next) docs.set(ref,data)
    return result
  }
  return {docs,run}
}
const command = {subjectUid:'subject',mutationId:'00000000-0000-4000-8000-000000000001',
  expectedGrantRevision:1,intent:{kind:'DIRECT_EDIT',role:'staff',active:true,permissions:['checkout']}}
const denied = (f,c,code,opts) => assert.rejects(f.run(c,opts),e=>e.code===code)
test('atomic canonical mutation, history, exact retry and metadata retention',async()=>{
  const f=fixture()
  const result=await f.run(command)
  assert.deepEqual(f.docs.get('members/subject'),{active:true,role:'staff',permissions:['checkout'],grantRevision:2,displayName:'Fixture'})
  assert.equal(result.grantRevision,2)
  assert.equal(f.docs.size,4)
  assert.deepEqual(await f.run(command),result)
  assert.equal(f.docs.size,4)
  await denied(f,{...command,intent:{...command.intent,permissions:['readSales']}},'mutation-id-conflict')
  f.docs.set('members/admin',{active:false,role:'admin',permissions:[]})
  await denied(f,command,'denied')
})
test('ABA and stale revision cannot be replayed',async()=>{
  const f=fixture()
  await f.run(command)
  await f.run({...command,mutationId:'00000000-0000-4000-8000-000000000002',expectedGrantRevision:2,intent:{...command.intent,permissions:[]}})
  await denied(f,{...command,mutationId:'00000000-0000-4000-8000-000000000003'},'stale-revision')
  assert.equal(f.docs.get('members/subject').grantRevision,3)
})
test('reject generic Admin write, self, unknown or duplicate permission, invalid actor and no-op', async()=>{
  for(const [c,code] of [
    [{...command,subjectUid:'admin'},'denied'],
    [{...command,intent:{...command.intent,role:'admin'}},'invalid-command'],
    [{...command,intent:{...command.intent,role:'owner'}},'denied'],
    [{...command,intent:{...command.intent,permissions:['checkout','checkout']}},'invalid-command'],
    [{...command,intent:{...command.intent,permissions:['unknown']}},'invalid-command'],
    [{...command,intent:{...command.intent,permissions:[]}},'no-change'],
    [{...command,expectedGrantRevision:Infinity},'invalid-command']
  ]) {const f=fixture(); await denied(f,c,code); assert.equal(f.docs.size,2)}
  await denied(fixture({active:true,role:'admin',permissions:[],grantRevision:1}),command,'denied')
  await denied(fixture(undefined,{active:true,role:'owner',permissions:['checkout']}),command,'denied')
})
test('legacy revision zero requires explicit transition and malformed/overflow revisions deny',async()=>{
  const c={...command,expectedGrantRevision:0}
  const f=fixture({active:true,role:'staff',permissions:[]})
  await denied(f,c,'invalid-revision')
  assert.equal((await f.run(c,{allowRevisionlessTransition:true})).grantRevision,1)
  for(const revision of [null,0,-1,1.5,Number.MAX_SAFE_INTEGER+1]) {
    await denied(fixture({active:true,role:'staff',permissions:[],grantRevision:revision}),c,'invalid-revision',{allowRevisionlessTransition:true})
  }
  await denied(fixture({active:true,role:'staff',permissions:[],grantRevision:Number.MAX_SAFE_INTEGER}),{...command,expectedGrantRevision:Number.MAX_SAFE_INTEGER},'invalid-revision')
})
test('pending admission requires current exact verified applicant evidence, preserves profile',async()=>{
  const member={active:false,role:'pendingApproval',permissions:[],email:'synthetic@example.test',displayName:'Fixture'}
  const f=fixture(member)
  const c={...command,expectedGrantRevision:0,intent:{kind:'ADMIT_PENDING',role:'owner',active:true,permissions:[]}}
  await denied(f,c,'denied',{allowRevisionlessTransition:true})
  await denied(f,c,'denied',{allowRevisionlessTransition:true,trustedApplicantEvidence:{uid:'subject',email:'wrong@example.test',emailVerified:true,disabled:false}})
  await denied(f,c,'denied',{allowRevisionlessTransition:true,trustedApplicantEvidence:{uid:'subject',email:member.email,emailVerified:true,disabled:true}})
  const result=await f.run(c,{allowRevisionlessTransition:true,trustedApplicantEvidence:{uid:'subject',email:member.email,emailVerified:true,disabled:false}})
  assert.deepEqual(f.docs.get('members/subject'),{...member,active:true,role:'owner',grantRevision:1})
  assert.equal(result.grantRevision,1)
})
test('canonical grant ordering, revoke, inactive and malformed subject cases',async()=>{
  const f=fixture({role:'owner',active:true,permissions:['receiveStock','checkout'],grantRevision:4})
  const c={...command,expectedGrantRevision:4,intent:{kind:'DIRECT_EDIT',role:'owner',active:false,permissions:['readSales','editProducts']}}
  const expected={role:'owner',active:false,permissions:['editProducts','readSales'],grantRevision:5}
  assert.deepEqual(await f.run(c),expected)
  assert.deepEqual(await f.run({...c,intent:{...c.intent,permissions:['editProducts','readSales']}}),expected)
  for(const invalid of [{active:true,role:'staff',permissions:['checkout','checkout'],grantRevision:1},
    {active:true,role:'staff',permissions:['unknown'],grantRevision:1},
    {active:1,role:'staff',permissions:[],grantRevision:1},
    {active:false,role:'pendingApproval',permissions:[],grantRevision:1}]) {
    await denied(fixture(invalid),command,'denied')
  }
})
test('audit evidence required for retry; operation collision cannot write',async()=>{
  const f=fixture()
  await f.run(command)
  const eventKey='memberGrantEvents/'+command.mutationId
  const event=f.docs.get(eventKey)
  assert.equal(event.actorUid,'admin')
  assert.equal(event.before.grantRevision,1)
  assert.equal(event.result.grantRevision,2)
  f.docs.delete(eventKey)
  await denied(f,command,'invalid-receipt')
  f.docs.set(eventKey,event)
  f.docs.delete('memberGrantOperations/'+command.mutationId)
  await denied(f,command,'mutation-id-conflict')
  assert.equal(f.docs.get('members/subject').grantRevision,2)
})
