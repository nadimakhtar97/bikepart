import test from 'node:test'
import assert from 'node:assert/strict'
import {adminGrantCallableHandler,makeAdminGrantCallable} from '../src/admin-grant-callable.mjs'

const command={subjectUid:'staff',mutationId:'00000000-0000-4000-8000-000000000001',
  expectedGrantRevision:1,role:'staff',active:true,permissions:['checkout']}
const request=(data=command,uid='admin',token='fake-token')=>({data,auth:{uid},rawRequest:{headers:{authorization:'Bearer '+token}}})
test('invalid payload and missing bearer proof deny before trusted runtime initialization',async()=>{
  let initialized=0
  const handler=adminGrantCallableHandler(()=>{initialized++;throw Error('unexpected-runtime')})
  for(const bad of [{...command,actorUid:'admin'},{...command,shopId:'shop'},{...command,role:'admin'},
    {...command,permissions:['checkout','checkout']},{...command,expectedGrantRevision:'1'},
    {...command,subjectUid:'bad/slash'}]){
    await assert.rejects(handler(request(bad)),e=>e.code==='invalid-argument'&&e.message==='iam-grant-invalid-command')
  }
  for(const bad of [{data:command},{...request(),rawRequest:{headers:{authorization:'Bearer with spaces'}}},
    {...request(),auth:{uid:''}}]){
    await assert.rejects(handler(bad),e=>e.code==='permission-denied'&&e.message==='iam-grant-denied')
  }
  assert.equal(initialized,0)
  assert.equal(typeof makeAdminGrantCallable({}),'function')
})
function fixture(){
  const docs=new Map([['members/admin',{active:true,role:'admin',permissions:[]}],
    ['members/staff',{active:true,role:'staff',permissions:[],grantRevision:1}]])
  const projectId='demo-bikepart-permissions'
  const config={projectId,shopId:'shop',grantWriterProtocol:1}
  const db={projectId,databaseId:'(default)',doc(path){assert.equal(path,'shops/shop');return {collection:c=>({doc:id=>c+'/'+id})}},
    async runTransaction(action){const writes=[]; const result=await action({
      getAll:async(...refs)=>refs.map(ref=>({exists:docs.has(ref),data:()=>docs.get(ref)})),
      update:(ref,data)=>writes.push([ref,{...docs.get(ref),...data}]),create:(ref,data)=>writes.push([ref,data])
    });for(const [key,value] of writes)docs.set(key,value);return result}}
  const auth={app:{options:{projectId}},async verifyIdToken(token,revoked){
    assert.equal(revoked,true)
    if(token!=='fake-token')throw Error('private-error-do-not-expose')
    return {uid:'admin',aud:projectId}
  }}
  return {docs,handler:adminGrantCallableHandler({config,db,auth})}
}
test('verified frame UID must match fresh Auth, exact result and safe retry errors mapped',async()=>{
  const f=fixture()
  await assert.rejects(f.handler(request(command,'other')),e=>e.code==='permission-denied')
  await assert.rejects(f.handler(request(command,'admin','revoked')),e=>e.code==='permission-denied')
  const result=await f.handler(request())
  assert.deepEqual(result,{role:'staff',active:true,permissions:['checkout'],grantRevision:2})
  assert.deepEqual(await f.handler(request()),result)
  await assert.rejects(f.handler(request({...command,mutationId:'00000000-0000-4000-8000-000000000002'})),
    e=>e.code==='failed-precondition'&&e.message==='iam-grant-stale-revision')
  await assert.rejects(f.handler(request({...command,permissions:['readSales']})),
    e=>e.code==='already-exists'&&e.message==='iam-grant-mutation-id-conflict')
  f.docs.set('members/admin',{active:false,role:'admin',permissions:[]})
  await assert.rejects(f.handler(request()),e=>e.code==='permission-denied')
  assert.equal(f.docs.size,4)
})
test('unexpected runtime error is sanitized and not classified as terminal rejection',async()=>{
  const handler=adminGrantCallableHandler(()=>{throw Error('secret internal exception')})
  await assert.rejects(handler(request()),e=>e.code==='internal'&&e.message==='iam-grant-retry')
})
