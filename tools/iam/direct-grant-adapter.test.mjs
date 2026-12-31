import assert from 'node:assert/strict'
import test from 'node:test'
import {runDirectGrantCommand} from '../../functions/src/direct-grant-adapter.mjs'

const request={subjectUid:'subject',mutationId:'00000000-0000-4000-8000-000000000001',
  expectedGrantRevision:2,role:'staff',active:true,permissions:['checkout']}
function fixture(){
  const calls=[]
  const docs=new Map([['members/admin',{role:'admin',active:true,permissions:[]}],
    ['members/subject',{role:'staff',active:true,permissions:[],grantRevision:2}]])
  const config={projectId:'demo-bikepart-permissions',shopId:'shop',grantWriterProtocol:1}
  const shop={collection:key=>({doc:id=>key+'/'+id})}
  const db={projectId:config.projectId,databaseId:'(default)',doc:path=>{calls.push(['shop',path]);return shop},
    runTransaction:async callback=>{
      calls.push(['tx'])
      const pending=[]
      const result=await callback({getAll:async(...refs)=>refs.map(ref=>({exists:docs.has(ref),data:()=>structuredClone(docs.get(ref))})),
        update:(ref,data)=>pending.push([ref,{...docs.get(ref),...data}]),create:(ref,data)=>pending.push([ref,data])})
      for(const [ref,data] of pending)docs.set(ref,data)
      return result
    }}
  const auth={app:{options:{projectId:config.projectId}},verifyIdToken:async(token,revoked)=>{
    calls.push(['verify',token,revoked]);return {uid:'admin',aud:config.projectId}
  }}
  const options={config,db,auth,idToken:'synthetic-token',expectedAuthenticatedUid:'admin'}
  return {calls,docs,options,run:(command=request)=>runDirectGrantCommand(options,command)}
}
const denied=(p,code)=>assert.rejects(p,e=>e.code===code)
test('explicit source-only protocol and trusted Auth and DB project required before reads',async()=>{
  for(const modify of [o=>delete o.config.grantWriterProtocol,o=>o.config.grantWriterProtocol=2,
    o=>o.auth.app.options.projectId='wrong',o=>o.db.projectId='wrong',o=>o.db.databaseId='wrong',
    o=>o.config.shopId='../wrong',o=>delete o.expectedAuthenticatedUid,o=>o.idToken='']) {
    const f=fixture(); modify(f.options)
    await assert.rejects(f.run())
    assert.deepEqual(f.calls,[])
  }
})
test('revoked token, wrong audience and UID mismatch denied before transaction',async()=>{
  for(const decoded of [null,{uid:'different',aud:'demo-bikepart-permissions'},{uid:'admin',aud:'wrong'}]){
    const f=fixture()
    f.options.auth.verifyIdToken=async()=>decoded
    await denied(f.run(),'denied');assert.deepEqual(f.calls,[])
  }
  const f=fixture();f.options.auth.verifyIdToken=async()=>{throw new Error('revoked')}
  await denied(f.run(),'denied')
})
test('client cannot supply actor, scope, transition mode or arbitrary kind',async()=>{
  for(const extra of [{actorUid:'admin'},{shopId:'shop'},{intent:{kind:'ADMIT_PENDING'}},{allowRevisionlessTransition:true},{grantWriterProtocol:1},{provenance:{source:'APPROVAL'}}]){
    const f=fixture();await denied(f.run({...request,...extra}),'invalid-command');assert.deepEqual(f.calls,[])
  }
})
test('verified direct grant is delegated atomically with canonical receipt, result and current Admin check',async()=>{
  const f=fixture();const result=await f.run()
  assert.deepEqual(result,{role:'staff',active:true,permissions:['checkout'],grantRevision:3})
  assert.deepEqual(f.calls,[['verify','synthetic-token',true],['shop','shops/shop'],['tx']])
  assert.deepEqual(await f.run(),result)
  assert.equal(f.docs.size,4)
  assert.deepEqual(f.docs.get('memberGrantOperations/direct-'+request.mutationId).provenance,{source:'DIRECT'})
  f.docs.set('members/admin',{role:'staff',active:true,permissions:['checkout']})
  await denied(f.run(),'denied')
})
test('revisionless transition is opt-in server config only, no direct admission or Admin promotion',async()=>{
  const f=fixture();f.docs.get('members/subject').grantRevision=undefined
  delete f.docs.get('members/subject').grantRevision
  await denied(f.run({...request,expectedGrantRevision:0}),'invalid-revision')
  f.options.config.allowRevisionlessTransition=true
  assert.equal((await f.run({...request,expectedGrantRevision:0})).grantRevision,1)
  const g=fixture();g.docs.set('members/subject',{role:'pendingApproval',active:false,permissions:[],grantRevision:2})
  await denied(g.run(),'denied')
  const h=fixture();await denied(h.run({...request,role:'admin'}),'invalid-command')
})
