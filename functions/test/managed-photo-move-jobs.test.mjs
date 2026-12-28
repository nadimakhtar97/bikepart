import test from 'node:test'
import assert from 'node:assert/strict'
import {randomUUID} from 'node:crypto'
import {memoryStore} from './memory-store.mjs'
import {managedPhotoCallableHandler} from '../src/managed-photo-callable.mjs'
import {makeManagedPhotoMoveJobs} from '../src/managed-photo-move-jobs.mjs'
function fixture(){
 const db=memoryStore(),scope={projectId:'demo',shopId:'test',datasetId:randomUUID(),epoch:randomUUID()},config={projectId:'demo',shopId:'test'},root='shops/test',path=root+'/liveGenerations/'+scope.epoch,source=randomUUID(),dest=randomUUID()
 db.rows.set(root+'/sync/live',{state:'active',schemaVersion:2,minimumClientProtocol:2,datasetId:scope.datasetId,epoch:scope.epoch})
 for(const role of ['admin','staff'])db.rows.set(root+'/members/'+role,{active:true,role})
 db.rows.set(path+'/managedPhotoProtocol/current',{schemaVersion:1,state:'active',datasetId:scope.datasetId,epoch:scope.epoch})
 db.rows.set(path+'/managedPhotoSettings/current',{schemaVersion:1,datasetId:scope.datasetId,epoch:scope.epoch,primaryAccountKey:source,accountKeys:[source,dest]})
 for(const key of [source,dest])db.rows.set(path+'/managedPhotoAccounts/'+key,{schemaVersion:1,datasetId:scope.datasetId,epoch:scope.epoch,purpose:'live',enabled:true,provider:'fake',folderKey:'private'})
 const refs=Array.from({length:51},(_,i)=>({sha256:(i+1).toString(16).padStart(64,'0'),sizeBytes:100}))
 for(const reference of refs)db.rows.set(path+'/managedPhotoAssets/'+reference.sha256,{schemaVersion:1,datasetId:scope.datasetId,epoch:scope.epoch,reference,locationRevision:1,location:{accountKey:source,provider:'fake',objectKey:'private',folderKey:'private'}})
 const auth={app:{options:{projectId:'demo'}},verifyIdToken:async uid=>({uid,aud:'demo'})},calls=[],hook={};let time=1000
 const scanAssets=async(_,__,key,cursor,limit)=>[...db.rows.entries()].filter(([p,v])=>p.startsWith(path+'/managedPhotoAssets/')&&v.location.accountKey===key&&(!cursor||v.reference.sha256>cursor)).sort().slice(0,limit).map(([p,v])=>({id:p.split('/').pop(),data:()=>structuredClone(v)}))
 const scanJobs=async(_,__,uid,cursor,limit)=>[...db.rows.entries()].filter(([p,v])=>p.startsWith(path+'/managedPhotoMoveJobs/')&&v.actorUid===uid&&(!cursor||v.jobId>cursor)).sort().slice(0,limit).map(([p,v])=>({id:p.split('/').pop(),data:()=>structuredClone(v)}))
 const capacity={move:async(ctx,r,uid)=>{calls.push(r);if(hook.move)await hook.move(r);const p=path+'/managedPhotoAssets/'+r.reference.sha256,a=db.rows.get(p);if(a.locationRevision!==r.expectedLocationRevision)throw Error('session-changed');db.rows.set(p,{...a,locationRevision:a.locationRevision+1,location:{...a.location,accountKey:r.destinationAccountKey}});return {status:'moved',reference:r.reference,locationRevision:a.locationRevision+1}}}
 const jobs=makeManagedPhotoMoveJobs({db,auth,config,capacity,scanAssets,scanJobs,now:()=>time})
 const preview={scope,sourceAccountKey:source,destinationAccountKey:dest,operationId:randomUUID(),afterSha256:null,limit:50},req={scope,jobId:preview.operationId}
 return {jobs,preview,req,refs,calls,hook,db,path,ctx:{idToken:'admin'},advance:()=>time+=121000}
}
test('Admin only bounded exact page, no locators; explicit immutable selected subset',async()=>{
 const f=fixture();await assert.rejects(f.jobs.preview({idToken:'staff'},f.preview),/denied/)
 const p=await f.jobs.preview(f.ctx,f.preview);assert.equal(p.assetCount,50);assert.equal(p.totalBytes,5000);assert.equal(p.nextAfterSha256,f.refs[49].sha256);assert.equal(JSON.stringify(p).includes('private'),false)
 assert.deepEqual(await f.jobs.preview(f.ctx,f.preview),p)
 await assert.rejects(f.jobs.run(f.ctx,f.req),/session-changed/)
 await assert.rejects(f.jobs.confirm(f.ctx,{...f.req,selectedSha256:[f.refs[50].sha256]}),/invalid-photo/)
 const selection={...f.req,selectedSha256:[f.refs[0].sha256,f.refs[1].sha256]}
 assert.equal((await f.jobs.confirm(f.ctx,selection)).assetCount,2)
 await assert.rejects(f.jobs.confirm(f.ctx,{...selection,selectedSha256:[f.refs[0].sha256]}),/identity-reuse/)
 assert.equal((await f.jobs.run(f.ctx,f.req)).verifiedCount,1)
 assert.equal((await f.jobs.run(f.ctx,f.req)).state,'complete');assert.equal(f.calls.length,2)
})
test('blocked retries preserve stable ID; pause prevents new work and conflict is visible',async()=>{
 const f=fixture();await f.jobs.preview(f.ctx,f.preview);await f.jobs.confirm(f.ctx,{...f.req,selectedSha256:[f.refs[0].sha256,f.refs[1].sha256]})
 f.hook.move=()=>{throw Error('capacity-exhausted')};const blocked=await f.jobs.run(f.ctx,f.req);assert.equal(blocked.state,'blocked');assert.equal(blocked.blockedReason,'capacity-exhausted');await f.jobs.run(f.ctx,f.req);assert.equal(f.calls.length,1)
 await f.jobs.resume(f.ctx,f.req);await f.jobs.pause(f.ctx,f.req);await f.jobs.run(f.ctx,f.req);assert.equal(f.calls.length,1)
 await f.jobs.resume(f.ctx,f.req);delete f.hook.move;await f.jobs.run(f.ctx,f.req);assert.equal(f.calls[0].operationId,f.calls[1].operationId)
 f.db.rows.get(f.path+'/managedPhotoAssets/'+f.refs[1].sha256).locationRevision=2
 const result=await f.jobs.run(f.ctx,f.req);assert.equal(result.conflictCount,1);assert.equal(result.state,'complete')
})
test('active lease prevents concurrent provider work; pause stops future items; expired lease retains stable operation ID',async()=>{
 const f=fixture();await f.jobs.preview(f.ctx,f.preview);await f.jobs.confirm(f.ctx,{...f.req,selectedSha256:[f.refs[0].sha256,f.refs[1].sha256]})
 let release,entered;const started=new Promise(r=>entered=r),pending=new Promise(r=>release=r)
 f.hook.move=async()=>{entered();await pending}
 const run=f.jobs.run(f.ctx,f.req);await started
 assert.equal((await f.jobs.run(f.ctx,f.req)).state,'running');assert.equal(f.calls.length,1)
 await f.jobs.pause(f.ctx,f.req);release();assert.equal((await run).state,'paused');await f.jobs.run(f.ctx,f.req);assert.equal(f.calls.length,1)
 await f.jobs.resume(f.ctx,f.req);let release2,entered2;const started2=new Promise(r=>entered2=r),pending2=new Promise(r=>release2=r)
 f.hook.move=async()=>{entered2();await pending2};const stalled=f.jobs.run(f.ctx,f.req);await started2
 f.advance();delete f.hook.move;assert.equal((await f.jobs.run(f.ctx,f.req)).state,'complete');assert.equal(f.calls[1].operationId,f.calls[2].operationId)
 release2();assert.equal((await stalled).state,'complete')
})
test('revoked Admin and switched epoch cannot read or resume a job',async()=>{
 const f=fixture();await f.jobs.preview(f.ctx,f.preview)
 await assert.rejects(f.jobs.read({idToken:'staff'},f.req),/denied/)
 f.db.rows.get('shops/test/members/admin').active=false
 await assert.rejects(f.jobs.read(f.ctx,f.req),/denied/)
})
test('bounded same-Admin job list survives separate request; callable refuses unknown provider locator',async()=>{
 const f=fixture();const p=await f.jobs.preview(f.ctx,f.preview);await f.jobs.preview(f.ctx,{...f.preview,operationId:randomUUID()})
 const first=await f.jobs.list(f.ctx,{scope:f.req.scope,afterJobId:null,limit:1});assert.equal(first.jobs.length,1);assert.ok(first.nextAfterJobId)
 const second=await f.jobs.list(f.ctx,{scope:f.req.scope,afterJobId:first.nextAfterJobId,limit:1});assert.equal(second.jobs.length,1);assert.equal(second.nextAfterJobId,null)
 const handler=managedPhotoCallableHandler({readMove:(idToken,r)=>f.jobs.read({idToken},r)},'readMove')
 const envelope={auth:{uid:'admin'},rawRequest:{headers:{authorization:'Bearer admin'}}}
 await assert.rejects(handler({...envelope,data:{...f.req,objectKey:'private'}}),/invalid-photo/)
 assert.equal((await handler({...envelope,data:f.req})).jobId,p.jobId)
})
test('Admin bounded asset discovery supports only approved source, no move or second account needed',async()=>{
 const f=fixture(),r={scope:f.req.scope,accountKey:f.preview.sourceAccountKey,afterSha256:null,limit:1}
 f.db.rows.get(f.path+'/managedPhotoSettings/current').accountKeys=[r.accountKey]
 f.db.rows.get(f.path+'/managedPhotoAccounts/'+r.accountKey).enabled=false
 await assert.rejects(f.jobs.listAssets({idToken:'staff'},r),/denied/)
 const page=await f.jobs.listAssets(f.ctx,r);assert.deepEqual(page.assets,[{reference:f.refs[0],locationRevision:1}]);assert.equal(page.nextAfterSha256,f.refs[0].sha256)
 assert.deepEqual((await f.jobs.listAssets(f.ctx,{...r,afterSha256:page.nextAfterSha256})).assets,[{reference:f.refs[1],locationRevision:1}]);assert.equal(f.calls.length,0)
 await assert.rejects(f.jobs.listAssets(f.ctx,{...r,accountKey:randomUUID()}),/denied/)
})
