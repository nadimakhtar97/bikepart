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
    const result = await applyGrantMutation(tx,shop,{actorUid:'admin',...command},{provenance:{source:'DIRECT'},...options})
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
const approvalProvenance = {source:'APPROVAL',requestId:command.mutationId,decisionRevision:2}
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
  await denied(f,c,'denied',{provenance:approvalProvenance,allowRevisionlessTransition:true})
  await denied(f,c,'denied',{provenance:approvalProvenance,allowRevisionlessTransition:true,trustedApplicantEvidence:{uid:'subject',email:'wrong@example.test',emailVerified:true,disabled:false}})
  await denied(f,c,'denied',{provenance:approvalProvenance,allowRevisionlessTransition:true,trustedApplicantEvidence:{uid:'subject',email:member.email,emailVerified:true,disabled:true}})
  const result=await f.run(c,{provenance:approvalProvenance,allowRevisionlessTransition:true,trustedApplicantEvidence:{uid:'subject',email:member.email,emailVerified:true,disabled:false}})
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
  const eventKey='memberGrantEvents/direct-'+command.mutationId
  const event=f.docs.get(eventKey)
  assert.equal(event.actorUid,'admin')
  assert.equal(event.before.grantRevision,1)
  assert.equal(event.result.grantRevision,2)
  f.docs.delete(eventKey)
  await denied(f,command,'invalid-receipt')
  f.docs.set(eventKey,event)
  f.docs.delete('memberGrantOperations/direct-'+command.mutationId)
  await denied(f,command,'mutation-id-conflict')
  assert.equal(f.docs.get('members/subject').grantRevision,2)
})

test('missing, malformed, unrecognized or cross-kind provenance fails before touching Firestore',async()=>{
  const noReads={collection(){assert.fail('invalid provenance accessed shop')}}
  const full={actorUid:'admin',...command}
  for(const opts of [undefined,{},Object.create({provenance:{source:'DIRECT'}}), {provenance:null}, {provenance:'DIRECT'},
    {provenance:{source:'OTHER'}},{provenance:{source:'DIRECT',decisionRevision:2}},
    {provenance:{source:'APPROVAL',requestId:command.mutationId,decisionRevision:2}},
    {provenance:{source:'APPROVAL',requestId:'wrong',decisionRevision:2}},
    {provenance:{source:'APPROVAL',requestId:command.mutationId,decisionRevision:1}}]){
    await assert.rejects(applyGrantMutation({},noReads,full,opts),e=>e.code==='invalid-provenance')
  }
  const admission={...full,intent:{kind:'ADMIT_PENDING',role:'owner',active:true,permissions:[]}}
  for(const provenance of [{source:'DIRECT'}, {source:'APPROVAL',requestId:'wrong',decisionRevision:2},
      {source:'APPROVAL',requestId:command.mutationId,decisionRevision:1},
      {source:'APPROVAL',requestId:command.mutationId,decisionRevision:Infinity},
      {...approvalProvenance,other:'unexpected'}]) {
    await assert.rejects(applyGrantMutation({},noReads,admission, {provenance}),e=>e.code==='invalid-provenance')
  }
})
test('same raw UUID across direct and approval sources cannot collide or replay',async()=>{
  const member={active:false,role:'pendingApproval',permissions:[],email:'synthetic@example.test'}
  const f=fixture(member)
  const admission={...command,expectedGrantRevision:0,intent:{kind:'ADMIT_PENDING',role:'staff',active:true,permissions:[]}}
  const opts={provenance:approvalProvenance,allowRevisionlessTransition:true,trustedApplicantEvidence:{uid:'subject',email:member.email,emailVerified:true,disabled:false}}
  const admitted=await f.run(admission,opts)
  assert.equal(admitted.grantRevision,1)
  const edited=await f.run(command)
  assert.equal(edited.grantRevision,2)
  assert.deepEqual(await f.run(admission,opts),admitted)
  assert.deepEqual(await f.run(command),edited)
  const direct=f.docs.get('memberGrantOperations/direct-'+command.mutationId)
  const approval=f.docs.get('memberGrantOperations/approval-'+command.mutationId)
  assert.deepEqual(direct.provenance,{source:'DIRECT'})
  assert.deepEqual(approval.provenance,approvalProvenance)
  assert.notEqual(direct.commandDigest,approval.commandDigest)
  await denied(f,admission,'mutation-id-conflict',{...opts,provenance:{...approvalProvenance,decisionRevision:3}})
  await denied(f,{...command,actorUid:'another-admin'},'denied')
  f.docs.set('members/another-admin',{active:true,role:'admin',permissions:[]})
  await denied(f,{...command,actorUid:'another-admin'},'mutation-id-conflict')
  await denied(f,{...command,subjectUid:'other'},'mutation-id-conflict')
  await denied(f,{...command,expectedGrantRevision:2},'mutation-id-conflict')
  assert.equal(f.docs.size,7)
})
test('namespaced receipt and event must agree with exact trusted provenance',async()=>{
  const f=fixture()
  await f.run(command)
  const key='memberGrantEvents/direct-'+command.mutationId
  const event=f.docs.get(key)
  f.docs.set(key,{...event,provenance:approvalProvenance})
  await denied(f,command,'invalid-receipt')
  f.docs.set(key,event)
  const receiptKey='memberGrantOperations/direct-'+command.mutationId
  f.docs.set(receiptKey,{...f.docs.get(receiptKey),provenance:approvalProvenance})
  await denied(f,command,'invalid-receipt')
  // No raw UUID fallback or replay even when a legacy raw document exists.
  const g=fixture()
  g.docs.set('memberGrantOperations/'+command.mutationId,{commandDigest:'legacy',result:{role:'staff',active:true,permissions:['checkout'],grantRevision:2}})
  assert.equal((await g.run(command)).grantRevision,2)
  assert.ok(g.docs.has('memberGrantOperations/direct-'+command.mutationId))
})

const deltaCommand={...command,intent:{kind:'APPROVE_PERMISSION_CHANGE',role:'staff',priorPermissions:['readSales'],permissionIds:['checkout','receiveStock']}}
const deltaOptions={provenance:approvalProvenance}

test('approved delta adds exact missing canonical permission IDs without replacing existing grants',async()=>{
  const f=fixture({active:true,role:'staff',permissions:['readSales'],grantRevision:1,displayName:'Fixture'})
  const result=await f.run(deltaCommand,deltaOptions)
  assert.deepEqual(result,{role:'staff',active:true,permissions:['checkout','readSales','receiveStock'],grantRevision:2})
  assert.deepEqual(f.docs.get('members/subject'),{...result,displayName:'Fixture'})
  assert.deepEqual(await f.run({...deltaCommand,intent:{...deltaCommand.intent,permissionIds:['receiveStock','checkout']}},deltaOptions),result)
  assert.equal(f.docs.size,4)
  await denied(f,{...deltaCommand,intent:{...deltaCommand.intent,permissionIds:['correctStock']}},'mutation-id-conflict',deltaOptions)
  await denied(f,{...deltaCommand,intent:{...deltaCommand.intent,priorPermissions:[]}},'mutation-id-conflict',deltaOptions)
})

test('approved delta denies inherited/current/unknown/duplicate/empty grants and unrelated intent fields',async()=>{
  for(const intent of [
    {...deltaCommand.intent,permissionIds:[]},
    {...deltaCommand.intent,permissionIds:['checkout','checkout']},
    {...deltaCommand.intent,permissionIds:['unknown']},
    {...deltaCommand.intent,permissionIds:['readSales','checkout']},
    {...deltaCommand.intent,role:'owner',priorPermissions:[],permissionIds:['checkout']},
    {...deltaCommand.intent,role:'admin'},
    {...deltaCommand.intent,active:false},
    {...deltaCommand.intent,permissions:[]},
    {...deltaCommand.intent,priorPermissions:['readSales','readSales']},
  ]) {
    const f=fixture({active:true,role:'staff',permissions:['readSales'],grantRevision:1})
    await denied(f,{...deltaCommand,intent},'invalid-command',deltaOptions);assert.equal(f.docs.size,2)
  }
  await denied(fixture(),deltaCommand,'invalid-provenance')
  const owner=fixture({active:true,role:'owner',permissions:['checkout','readSales'],grantRevision:1})
  const ownerDelta={...deltaCommand,intent:{kind:'APPROVE_PERMISSION_CHANGE',role:'owner',priorPermissions:['readSales','checkout'],permissionIds:['receiveStock']}}
  assert.deepEqual(await owner.run(ownerDelta,deltaOptions),{role:'owner',active:true,permissions:['checkout','readSales','receiveStock'],grantRevision:2})
})

test('approved delta checks the exact current role/activity/revision and prior explicit set before any write',async()=>{
  for(const [member,code] of [
    [{active:false,role:'staff',permissions:['readSales'],grantRevision:1},'denied'],
    [{active:true,role:'owner',permissions:['readSales'],grantRevision:1},'stale-grants'],
    [{active:true,role:'staff',permissions:['readSales'],grantRevision:2},'stale-revision'],
    [{active:true,role:'staff',permissions:[],grantRevision:1},'stale-grants'],
    [{active:true,role:'staff',permissions:['readSales','checkout'],grantRevision:1},'stale-grants'],
    [{active:true,role:'admin',permissions:['readSales'],grantRevision:1},'denied'],
    [{active:false,role:'pendingApproval',permissions:[],grantRevision:1},'denied']
  ]) {
    const f=fixture(member);await denied(f,deltaCommand,code,deltaOptions);assert.equal(f.docs.size,2)
  }
  const legacy=fixture({active:true,role:'staff',permissions:['readSales']})
  await denied(legacy,{...deltaCommand,expectedGrantRevision:0},'invalid-revision',deltaOptions)
  assert.equal((await legacy.run({...deltaCommand,expectedGrantRevision:0},{...deltaOptions,allowRevisionlessTransition:true})).grantRevision,1)
})

test('transaction preflight performs all reads and no writes until explicit single-use commit',async()=>{
  const {prepareGrantMutation}=await import('../../functions/src/permission-grants.mjs')
  const docs=new Map([['members/admin',{active:true,role:'admin',permissions:[]}],
    ['members/subject',{active:true,role:'staff',permissions:['readSales'],grantRevision:1}]])
  const shop={collection:c=>({doc:id=>c+'/'+id})}
  let reads=0;const writes=[]
  const tx={getAll:async(...refs)=>{assert.equal(writes.length,0);reads++;return refs.map(ref=>({exists:docs.has(ref),data:()=>docs.get(ref)}))},
    update:(ref,value)=>writes.push([ref,value]),create:(ref,value)=>writes.push([ref,value])}
  const prepared=await prepareGrantMutation(tx,shop,{actorUid:'admin',...deltaCommand},deltaOptions)
  assert.equal(reads,1);assert.equal(writes.length,0);assert.equal(prepared.replayed,false)
  assert.deepEqual(prepared.result,{role:'staff',active:true,permissions:['checkout','readSales','receiveStock'],grantRevision:2})
  assert.throws(()=>prepared.result.permissions.push('correctStock'),TypeError)
  assert.throws(()=>{prepared.result.role='admin'},TypeError)
  prepared.commit()
  assert.equal(writes.length,3)
  assert.throws(()=>prepared.commit(),e=>e.code==='already-committed')
  assert.equal(writes.length,3);assert.equal(reads,1)
})
