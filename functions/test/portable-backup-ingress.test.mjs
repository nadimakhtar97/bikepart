import test from 'node:test'
import assert from 'node:assert/strict'
import {createHash} from 'node:crypto'
import {memoryStore} from './memory-store.mjs'
import {makePortableBackupIngress} from '../src/portable-backup-ingress.mjs'
const scope={projectId:'demo-backup',shopId:'shop'},source={...scope,datasetId:'11111111-1111-4111-8111-111111111111',epoch:'22222222-2222-4222-8222-222222222222'},capture={captureId:'33333333-3333-4333-8333-333333333333',revision:'5',capturedAt:'123',archiveVersion:3,roomVersion:1,roomIdentity:'9402e4560dbc999352e65b901f1f436a'},accountKey='44444444-4444-4444-8444-444444444444',product='55555555-5555-4555-8555-555555555555'
const snapshot=Buffer.alloc(65536+19,7),photo=Buffer.from('photo bytes'),hash=b=>createHash('sha256').update(b).digest('hex'),ref=b=>({sha256:hash(b),sizeBytes:b.length})
function fixture(){
  const db=memoryStore(),shop='shops/shop',accountPath=shop+'/portableBackupAccounts/'+accountKey,uploaded=new Map()
  const account={schemaVersion:1,...scope,purpose:'backup',provider:'drive',folderKey:'backup-folder',enabled:true,authorizationRevision:1}
  db.rows.set(accountPath,account);db.rows.set(shop+'/members/admin',{role:'admin',active:true});db.rows.set(shop+'/members/staff',{role:'staff',active:true});db.rows.set(shop+'/sync/live',{state:'active',schemaVersion:2,minimumClientProtocol:2,datasetId:source.datasetId,epoch:source.epoch});db.rows.set(shop+'/liveGenerations/'+source.epoch+'/managedPhotoProtocol/current',{state:'active',schemaVersion:1,datasetId:source.datasetId,epoch:source.epoch})
  const options={db,auth:{app:{options:{projectId:scope.projectId}},verifyIdToken:async id=>({uid:id,aud:scope.projectId})},config:scope,idToken:'admin',now:()=>1000,inspectSubset:async()=>({datasetId:source.datasetId,capture,photoSets:[{kind:'product',id:product,references:[ref(photo)]}]}),jobService:{reserve:async()=>{},upload:async(plan,request,openSource)=>{const bytes=[];for await(const part of await openSource())bytes.push(part);assert.equal(hash(Buffer.concat(bytes)),request.reference.sha256);uploaded.set(request.kind,Buffer.concat(bytes));return {status:'verified',...request}},complete:async plan=>({status:'complete',captureId:plan.capture.captureId,planDigest:plan.planDigest})}}
  return {db,options,accountPath,account,uploaded,api:makePortableBackupIngress(options)}
}
const start={source,capture,accountKey,snapshot:ref(snapshot)}
async function chunk(api,uploadId,offset,bytes,captureId=capture.captureId){return api.appendChunk({captureId,uploadId,offset,chunkSha256:hash(bytes),bytesBase64:bytes.toString('base64')})}
async function stage(f){const b=await f.api.beginCapture(start);await chunk(f.api,b.uploadId,0,snapshot.subarray(0,65536));await chunk(f.api,b.uploadId,65536,snapshot.subarray(65536));return b}
test('exact aligned chunks survive retry and seal only verified full snapshot, derive dependency server-side',async()=>{
  const f=fixture(),b=await f.api.beginCapture(start);assert.equal(b.status,'pending');assert.equal(b.nextOffset,0);assert.equal((await f.api.beginCapture(start)).uploadId,b.uploadId)
  await assert.rejects(chunk(f.api,b.uploadId,65536,snapshot.subarray(65536)),/backup-offset-mismatch/)
  await assert.rejects(f.api.sealSnapshot({captureId:capture.captureId}),/backup-incomplete/)
  assert.deepEqual(await chunk(f.api,b.uploadId,0,snapshot.subarray(0,65536)),{nextOffset:65536})
  assert.deepEqual(await chunk(f.api,b.uploadId,0,snapshot.subarray(0,65536)),{nextOffset:65536})
  await assert.rejects(chunk(f.api,b.uploadId,0,Buffer.alloc(65536,8)),/backup-chunk-conflict/)
  assert.deepEqual(await chunk(f.api,b.uploadId,65536,snapshot.subarray(65536)),{nextOffset:snapshot.length})
  assert.deepEqual(await f.api.sealSnapshot({captureId:capture.captureId}),{status:'snapshot-verified',captureId:capture.captureId,verifiedPins:1,totalPins:2,dependencyCount:1})
  assert.deepEqual(f.uploaded.get('snapshot'),snapshot)
  assert.deepEqual(await f.api.listDependencies({captureId:capture.captureId,afterIndex:0,limit:100}),{references:[ref(photo)],nextIndex:null})
  assert.equal([...f.db.rows.keys()].some(p=>p.includes('/chunks/')),false)
})
test('only server-derived photo is accepted; interrupted or unauthorized upload cannot complete',async()=>{
  const f=fixture();await stage(f);await f.api.sealSnapshot({captureId:capture.captureId});await assert.rejects(f.api.beginPhoto({captureId:capture.captureId,reference:ref(Buffer.from('foreign'))}),/invalid-portable-backup/)
  const b=await f.api.beginPhoto({captureId:capture.captureId,reference:ref(photo)});assert.equal(b.status,'pending');await assert.rejects(f.api.completeCapture({captureId:capture.captureId}),/backup-incomplete/)
  f.db.rows.set(f.accountPath,{...f.account,enabled:false,authorizationRevision:2});await assert.rejects(chunk(f.api,b.uploadId,0,photo),/denied/)
  f.db.rows.set(f.accountPath,{...f.account,authorizationRevision:3});await chunk(f.api,b.uploadId,0,photo)
  assert.deepEqual(await f.api.sealPhoto({captureId:capture.captureId,uploadId:b.uploadId}),{status:'verified',reference:ref(photo)})
  assert.deepEqual(await f.api.beginPhoto({captureId:capture.captureId,reference:ref(photo)}),{status:'verified',uploadId:null,nextOffset:photo.length});assert.equal((await f.api.completeCapture({captureId:capture.captureId})).status,'complete')
})
test('staff, foreign capture identity, incorrect hash and oversized chunks fail closed',async()=>{
  const f=fixture();await assert.rejects(makePortableBackupIngress({...f.options,idToken:'staff'}).beginCapture(start),/denied/);const b=await f.api.beginCapture(start)
  await assert.rejects(f.api.beginCapture({...start,capture:{...capture,revision:'6'}}),/backup-identity-reuse/)
  await assert.rejects(f.api.appendChunk({captureId:capture.captureId,uploadId:b.uploadId,offset:0,chunkSha256:'a'.repeat(64),bytesBase64:snapshot.subarray(0,65536).toString('base64')}),/invalid-portable-backup/)
  await assert.rejects(chunk(f.api,b.uploadId,0,Buffer.alloc(65537)),/invalid-portable-backup/)
})

test('explicit cancellation releases a bounded abandoned staging slot and only removes temporary chunks',async()=>{
  const f=fixture(),b=await f.api.beginCapture(start);await chunk(f.api,b.uploadId,0,snapshot.subarray(0,65536));assert.deepEqual(await f.api.cancelCapture({captureId:capture.captureId}),{status:'cancelled',captureId:capture.captureId});assert.equal([...f.db.rows.keys()].some(p=>p.includes('/chunks/')),false);assert.deepEqual(await f.api.cancelCapture({captureId:capture.captureId}),{status:'cancelled',captureId:capture.captureId});await assert.rejects(f.api.beginCapture(start),/backup-identity-reuse/)
})

test('existing independently verified backup object avoids redundant mobile photo upload',async()=>{
  const f=fixture(),api=makePortableBackupIngress({...f.options,jobService:{...f.options.jobService,reuse:async(plan,request)=>({status:'verified',...request})}});const b=await api.beginCapture(start);await chunk(api,b.uploadId,0,snapshot.subarray(0,65536));await chunk(api,b.uploadId,65536,snapshot.subarray(65536));await api.sealSnapshot({captureId:capture.captureId});assert.deepEqual(await api.beginPhoto({captureId:capture.captureId,reference:ref(photo)}),{status:'verified',uploadId:null,nextOffset:photo.length});assert.equal((await api.completeCapture({captureId:capture.captureId})).status,'complete');assert.equal(f.uploaded.has('photo'),false)
})

test('current Admin can discover and explicitly cancel stale-source or disabled-account incomplete staging, never Staff',async()=>{
  const f=fixture(),b=await f.api.beginCapture(start);await chunk(f.api,b.uploadId,0,snapshot.subarray(0,65536));f.db.rows.set('shops/shop/members/admin2',{role:'admin',active:true});f.db.rows.set('shops/shop/members/admin',{role:'admin',active:false});f.db.rows.set('shops/shop/sync/live',{state:'active',schemaVersion:2,minimumClientProtocol:2,datasetId:'88888888-8888-4888-8888-888888888888',epoch:'99999999-9999-4999-8999-999999999999'});f.db.rows.set(f.accountPath,{...f.account,enabled:false,authorizationRevision:2});const other=makePortableBackupIngress({...f.options,idToken:'admin2'}),staff=makePortableBackupIngress({...f.options,idToken:'staff'});await assert.rejects(staff.listPendingCaptures({scope}),/denied/);const pending=await other.listPendingCaptures({scope});assert.equal(pending.captures.length,1);assert.equal(pending.captures[0].captureId,capture.captureId);await assert.rejects(staff.cancelCapture({captureId:capture.captureId}),/denied/);assert.equal((await other.cancelCapture({captureId:capture.captureId})).status,'cancelled');assert.deepEqual(await other.listPendingCaptures({scope}),{captures:[]})
})

test('descriptor cancellation before begin commits a terminal tombstone, not a budget slot',async()=>{
  const f=fixture(),request={captureId:capture.captureId,descriptor:start}
  await assert.rejects(f.api.cancelCapture({captureId:capture.captureId}),/denied/)
  await assert.rejects(makePortableBackupIngress({...f.options,idToken:'staff'}).cancelCapture(request),/denied/)
  assert.deepEqual(await f.api.cancelCapture(request),{status:'cancelled',captureId:capture.captureId})
  assert.deepEqual(await f.api.cancelCapture(request),{status:'cancelled',captureId:capture.captureId})
  assert.deepEqual(await f.api.listPendingCaptures({scope}),{captures:[]})
  await assert.rejects(f.api.beginCapture(start),/backup-identity-reuse/)
  await assert.rejects(f.api.cancelCapture({...request,descriptor:{...start,snapshot:ref(Buffer.from('different'))}}),/backup-identity-reuse/)
})

test('begin first then exact descriptor cancellation preserves verified provider objects and rejects mismatches',async()=>{
  const f=fixture(),request={captureId:capture.captureId,descriptor:start};await stage(f);await f.api.sealSnapshot({captureId:capture.captureId})
  await assert.rejects(f.api.cancelCapture({...request,descriptor:{...start,capture:{...capture,revision:'6'}}}),/backup-identity-reuse/)
  f.db.rows.set('shops/shop/members/other',{role:'admin',active:true})
  await assert.rejects(makePortableBackupIngress({...f.options,idToken:'other'}).cancelCapture(request),/backup-identity-reuse/)
  assert.deepEqual(await f.api.cancelCapture(request),{status:'cancelled',captureId:capture.captureId})
  assert.deepEqual(f.uploaded.get('snapshot'),snapshot)
  await assert.rejects(f.api.beginCapture(start),/backup-identity-reuse/)
})

test('disabled approved account can terminally cancel a never-begun exact draft, wrong scope/account cannot',async()=>{
  const f=fixture(),request={captureId:capture.captureId,descriptor:start}
  await assert.rejects(f.api.cancelCapture({...request,descriptor:{...start,source:{...source,shopId:'other'}}}),/denied/)
  await assert.rejects(f.api.cancelCapture({...request,descriptor:{...start,accountKey:'99999999-9999-4999-8999-999999999999'}}),/denied/)
  f.db.rows.set(f.accountPath,{...f.account,enabled:false})
  assert.deepEqual(await f.api.cancelCapture(request),{status:'cancelled',captureId:capture.captureId})
})

test('absent ingress with independent capture, completion or budget evidence cannot claim terminal cancellation',async()=>{
  const request={captureId:capture.captureId,descriptor:start}
  for(const [path,data,reason] of [
    ['shops/shop/portableBackupCaptures/'+capture.captureId,{state:'pending',verifiedPins:1},'backup-verification-failed'],
    ['shops/shop/portableBackupAccounts/'+accountKey+'/completedCaptures/'+capture.captureId,{state:'complete'},'backup-completion-conflict'],
    ['shops/shop/portableBackupIngressBudget/current',{schemaVersion:1,activeCaptureIds:[capture.captureId]},'backup-verification-failed']]){
    const f=fixture();f.db.rows.set(path,data)
    await assert.rejects(f.api.cancelCapture(request),new RegExp(reason))
    assert.equal(f.db.rows.has('shops/shop/portableBackupIngressJobs/'+capture.captureId),false)
    assert.deepEqual(f.db.rows.get(path),data)
  }
})
