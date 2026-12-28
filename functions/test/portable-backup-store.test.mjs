import test from 'node:test'
import assert from 'node:assert/strict'
import {createHash} from 'node:crypto'
import {makePortableBackupEgress} from '../src/portable-backup-egress.mjs'
import {memoryStore} from './memory-store.mjs'
import {makePortableBackupPlan,requiredBackupObjects,encodePortableBackupManifest} from '../src/portable-backup.mjs'
import {
  reservePortableBackup,findPortableBackupObject,registerPortableBackupPin,
  readPortableBackupManifest,completePortableBackupCapture,loadPortableRestoreMarker,prepareStoredPortableRestore,
  uploadPortableBackupObject,uploadPortableBackupManifest,inspectStoredRestoreSnapshot,readStoredRestoreRange,
} from '../src/portable-backup-store.mjs'

const limits={maxSnapshotBytes:1000000,maxPhotoReferences:100,maxManifestBytes:100000}
const source={projectId:'demo-bikepart',shopId:'bikepart-shop',
  datasetId:'11111111-1111-4111-8111-111111111111',epoch:'22222222-2222-4222-8222-222222222222'}
const capture={captureId:'33333333-3333-4333-8333-333333333333',revision:'10',capturedAt:'1798416000000',
  archiveVersion:3,roomVersion:1,roomIdentity:'9402e4560dbc999352e65b901f1f436a'}
const destination={provider:'drive',accountKey:'backup-account',folderKey:'backup-folder'}
const shopPath='shops/'+source.shopId
const base=shopPath+'/liveGenerations/'+source.epoch
const accountPath=shopPath+'/portableBackupAccounts/'+destination.accountKey
const snapshot=Buffer.from('synthetic transactional business material'),image=Buffer.from('synthetic exact photo')
const ref=bytes=>({sha256:createHash('sha256').update(bytes).digest('hex'),sizeBytes:bytes.length})
const photoSets=[{kind:'product',id:'44444444-4444-4444-8444-444444444444',references:[ref(image)]},
  {kind:'template',id:'55555555-5555-4555-8555-555555555555',references:[ref(image)]}]
const plan=(changes={})=>makePortableBackupPlan({source,capture,destination,snapshot:ref(snapshot),photoSets,...changes},limits)
const capturePath=p=>shopPath+'/portableBackupCaptures/'+p.capture.captureId
const objectPath=o=>shopPath+'/portableBackupObjects/'+o.objectId
const pinPath=o=>shopPath+'/portableBackupPins/'+o.pinId

function fixture() {
  const db=memoryStore(),provider=new Map(),reads=[]
  const account={schemaVersion:1,projectId:source.projectId,shopId:source.shopId,purpose:'backup',
    provider:destination.provider,folderKey:destination.folderKey,enabled:true,authorizationRevision:1}
  db.rows.set(accountPath,account)
  db.rows.set(shopPath+'/sync/live',{state:'active',schemaVersion:2,minimumClientProtocol:2,
    datasetId:source.datasetId,epoch:source.epoch})
  db.rows.set(base+'/managedPhotoProtocol/current',{state:'active',schemaVersion:1,datasetId:source.datasetId,epoch:source.epoch})
  db.rows.set(shopPath+'/members/admin',{active:true,role:'admin'})
  db.rows.set(shopPath+'/members/admin2',{active:true,role:'admin'})
  db.rows.set(shopPath+'/members/staff',{active:true,role:'staff'})
  const auth={app:{options:{projectId:source.projectId}},verifyIdToken:async (idToken,checkRevoked)=>{
    assert.equal(checkRevoked,true)
    return {uid:idToken,aud:source.projectId}
  }}
  const option={db,auth,config:{projectId:source.projectId,shopId:source.shopId},idToken:'admin',
    openRead:async ({backupScope,location,maxBytes})=>{
      assert.equal(backupScope.accountKey,destination.accountKey)
      assert.equal(backupScope.folderKey,destination.folderKey)
      assert.equal(location.folderKey,destination.folderKey)
      reads.push({location,maxBytes})
      const bytes=provider.get(location.objectKey)
      if(!bytes)throw new Error('missing')
      return [Buffer.from(bytes)]
    },now:()=>123}
  function candidate(object,p=plan()) {
    const location={...p.destination,objectKey:object.kind+'-'+object.reference.sha256}
    provider.set(location.objectKey,object.kind==='photo'?image:snapshot)
    return {kind:object.kind,reference:object.reference,location,locationRevision:1}
  }
  return {db,provider,option,candidate,account,reads}
}
const selection=p=>({source:p.source,captureId:p.capture.captureId,destination:p.destination})

test('capture reservation binds the immutable plan, active Admin and independent backup-purpose account',async()=>{
  const f=fixture(),p=plan()
  await assert.rejects(reservePortableBackup({...f.option,idToken:'staff'},p,limits),/denied/)
  f.db.rows.set(accountPath,{...f.account,purpose:'live'})
  await assert.rejects(reservePortableBackup(f.option,p,limits),/denied/)
  f.db.rows.set(accountPath,f.account)
  const started=await reservePortableBackup(f.option,p,limits)
  assert.deepEqual(started,{status:'pending',verifiedPins:0,totalPins:2})
  assert.deepEqual(await reservePortableBackup(f.option,p,limits),started)
  await assert.rejects(reservePortableBackup({...f.option,idToken:'admin2'},p,limits),/backup-identity-reuse/)
  await assert.rejects(reservePortableBackup(f.option,plan({capture:{...capture,revision:'11'}}),limits),/backup-identity-reuse/)
  assert.equal(f.db.rows.get(capturePath(p)).planDigest,p.planDigest)
  assert.equal(await findPortableBackupObject(f.option,p,{kind:'photo',reference:ref(image)},limits),null)
})

test('verified object/pin transaction is idempotent, per-capture and deduplicated across backups of the same account',async()=>{
  const f=fixture(),p=plan(),objects=requiredBackupObjects(p,limits)
  await reservePortableBackup(f.option,p,limits)
  const photo=objects.find(x=>x.kind==='photo'),candidate=f.candidate(photo)
  const pin=await registerPortableBackupPin(f.option,p,candidate,limits)
  assert.deepEqual(await registerPortableBackupPin(f.option,p,candidate,limits),pin)
  assert.equal(f.db.rows.get(capturePath(p)).verifiedPins,1)
  assert.deepEqual(await findPortableBackupObject(f.option,p,{kind:'photo',reference:ref(image)},limits),candidate)
  const other=plan({capture:{...capture,captureId:'77777777-7777-4777-8777-777777777777'}})
  await reservePortableBackup(f.option,other,limits)
  const reused=await findPortableBackupObject(f.option,other,{kind:'photo',reference:ref(image)},limits)
  assert.deepEqual(reused,candidate)
  const second=await registerPortableBackupPin(f.option,other,reused,limits)
  assert.equal(second.objectId,pin.objectId);assert.notEqual(second.pinId,pin.pinId)
  assert.equal(f.db.rows.get(capturePath(other)).verifiedPins,1)
  assert.ok(f.db.rows.has(objectPath(photo)))
  assert.ok(f.db.rows.has(pinPath(photo)))
  const alternate={...candidate,location:{...candidate.location,objectKey:'alternate'},locationRevision:2}
  f.provider.set('alternate',image)
  await assert.rejects(registerPortableBackupPin(f.option,p,alternate,limits),/backup-object-conflict|backup-pin-conflict/)
  assert.equal(f.db.rows.get(capturePath(p)).verifiedPins,1)
})

test('unavailable/corrupt object or grant change during I/O cannot publish pin or count; same identity safely retries',async()=>{
  const f=fixture(),p=plan(),object=requiredBackupObjects(p,limits)[0]
  await reservePortableBackup(f.option,p,limits)
  const candidate=f.candidate(object)
  f.provider.set(candidate.location.objectKey,Buffer.from('bad'))
  await assert.rejects(registerPortableBackupPin(f.option,p,candidate,limits),/backup-verification-failed/)
  f.candidate(object)
  const revoked={...f.option,openRead:async descriptor=>{
    f.db.rows.set(accountPath,{...f.account,enabled:false})
    return f.option.openRead(descriptor)
  }}
  await assert.rejects(registerPortableBackupPin(revoked,p,candidate,limits),/backup-denied|session-changed/)
  assert.equal(f.db.rows.get(capturePath(p)).verifiedPins,0)
  assert.equal(f.db.rows.has(objectPath(object)),false)
  assert.equal(f.db.rows.has(pinPath(object)),false)
  f.db.rows.set(accountPath,{...f.account,authorizationRevision:2})
  await registerPortableBackupPin(f.option,p,candidate,limits)
  assert.equal(f.db.rows.get(capturePath(p)).verifiedPins,1)
})

test('completion requires every immutable pin and exact manifest readback; complete marker is immutable',async()=>{
  const f=fixture(),p=plan()
  await reservePortableBackup(f.option,p,limits)
  await assert.rejects(readPortableBackupManifest(f.option,p,limits),/backup-incomplete/)
  for(const object of requiredBackupObjects(p,limits))await registerPortableBackupPin(f.option,p,f.candidate(object),limits)
  const manifest=await readPortableBackupManifest(f.option,p,limits)
  const location={...destination,objectKey:'manifest'}
  f.provider.set(location.objectKey,Buffer.from('corrupt'))
  await assert.rejects(completePortableBackupCapture(f.option,p,{location,locationRevision:1},limits),/backup-verification-failed/)
  assert.equal(f.db.rows.get(capturePath(p)).state,'pending')
  f.provider.set(location.objectKey,encodePortableBackupManifest(manifest,limits))
  const marker=await completePortableBackupCapture(f.option,p,{location,locationRevision:1},limits)
  assert.equal(f.db.rows.get(capturePath(p)).state,'complete')
  assert.deepEqual(await completePortableBackupCapture(f.option,p,{location,locationRevision:1},limits),marker)
  const alternate={...location,objectKey:'alternate-manifest'}
  f.provider.set(alternate.objectKey,encodePortableBackupManifest(manifest,limits))
  await assert.rejects(completePortableBackupCapture(f.option,p,{location:alternate,locationRevision:2},limits),/backup-completion-conflict/)
  assert.deepEqual(f.db.rows.get(capturePath(p)).marker,marker)
})

test('completed marker remains independently accessible after live epoch changes, only to current Admin with backup consent',async()=>{
  const f=fixture(),p=plan()
  await reservePortableBackup(f.option,p,limits)
  await assert.rejects(loadPortableRestoreMarker(f.option,selection(p),limits),/backup-incomplete/)
  for(const object of requiredBackupObjects(p,limits))await registerPortableBackupPin(f.option,p,f.candidate(object),limits)
  const manifest=await readPortableBackupManifest(f.option,p,limits),location={...destination,objectKey:'manifest'}
  f.provider.set(location.objectKey,encodePortableBackupManifest(manifest,limits))
  const marker=await completePortableBackupCapture(f.option,p,{location,locationRevision:1},limits)
  // Old live generation unavailable; restore must not use its marker or asset metadata.
  f.db.rows.delete(base+'/managedPhotoProtocol/current')
  f.db.rows.set(shopPath+'/sync/live',{state:'active',schemaVersion:2,minimumClientProtocol:2,
    datasetId:'88888888-8888-4888-8888-888888888888',epoch:'99999999-9999-4999-8999-999999999999'})
  await assert.rejects(reservePortableBackup(f.option,p,limits),/session-changed/)
  assert.deepEqual(await loadPortableRestoreMarker({...f.option,idToken:'admin2'},selection(p),limits),marker)
  await assert.rejects(loadPortableRestoreMarker({...f.option,idToken:'staff'},selection(p),limits),/denied/)
  f.db.rows.set(shopPath+'/members/admin',{active:false,role:'admin'})
  await assert.rejects(loadPortableRestoreMarker(f.option,selection(p),limits),/denied/)
  f.db.rows.set(accountPath,{...f.account,enabled:false})
  await assert.rejects(loadPortableRestoreMarker({...f.option,idToken:'admin2'},selection(p),limits),/denied/)
})

test('stored restore preflight reauthorizes every read and stages exact independent bytes without old live state',async()=>{
  const f=fixture(),p=plan()
  await reservePortableBackup(f.option,p,limits)
  for(const object of requiredBackupObjects(p,limits))await registerPortableBackupPin(f.option,p,f.candidate(object),limits)
  const manifest=await readPortableBackupManifest(f.option,p,limits),location={...destination,objectKey:'manifest'}
  f.provider.set(location.objectKey,encodePortableBackupManifest(manifest,limits))
  await completePortableBackupCapture(f.option,p,{location,locationRevision:1},limits)
  f.db.rows.delete(base+'/managedPhotoProtocol/current')
  f.db.rows.delete(shopPath+'/sync/live')
  function staged(){
    const objects=new Map()
    let finished=false,discarded=false
    return {objects,get finished(){return finished},get discarded(){return discarded},services:{
      openObject:async ({kind})=>{
        const chunks=[]
        return {write:async chunk=>chunks.push(Buffer.from(chunk)),
          finish:async ()=>objects.set(kind,Buffer.concat(chunks))}
      },
      inspectBusinessSnapshot:async ()=>({datasetId:source.datasetId,capture,photoSets}),
      finish:async ()=>{finished=true},discard:async ()=>{objects.clear();discarded=true},
    }}
  }
  const actual=staged()
  const result=await prepareStoredPortableRestore({...f.option,idToken:'admin2'},selection(p),actual.services,limits)
  assert.equal(result.state,'verified-staging');assert.equal(actual.finished,true)
  assert.deepEqual(actual.objects.get('snapshot'),snapshot)
  assert.deepEqual(actual.objects.get('photo'),image)
  const cancelled=staged()
  const changed={...f.option,openRead:async descriptor=>{
    if(descriptor.kind==='photo')f.db.rows.set(accountPath,{...f.account,authorizationRevision:2})
    return f.option.openRead(descriptor)
  }}
  await assert.rejects(prepareStoredPortableRestore(changed,selection(p),cancelled.services,limits),/backup-denied/)
  assert.equal(cancelled.discarded,true);assert.equal(cancelled.finished,false);assert.equal(cancelled.objects.size,0)
})


function uploadFixture(f) {
  let allocations=0,writes=0,failAfterWrite=false
  const adapter={
    async allocateObjectKey(){return 'reserved-'+(++allocations)},
    async putIfAbsent({location,openSource}){
      writes++;if(!f.provider.has(location.objectKey)){
        let bytes=[];for await(const chunk of await openSource())bytes.push(chunk)
        f.provider.set(location.objectKey,Buffer.concat(bytes))
      }
      if(failAfterWrite){failAfterWrite=false;throw Error('retry')}
    },openRead:f.option.openRead,
  }
  return {options:{...f.option,adapter},counts:()=>({allocations,writes}),loseResponse:()=>{failAfterWrite=true}}
}
test('streamed write reserves generated ID before provider side effects and reuses it after lost response',async()=>{
  const f=fixture(),u=uploadFixture(f),p=plan(),photo=requiredBackupObjects(p,limits).find(x=>x.kind==='photo')
  await reservePortableBackup(u.options,p,limits)
  u.loseResponse()
  const request={kind:'photo',reference:photo.reference}
  await assert.rejects(uploadPortableBackupObject(u.options,p,request,async()=>[image],limits),/retry/)
  assert.equal(f.db.rows.get(capturePath(p)).verifiedPins,0)
  const pin=await uploadPortableBackupObject(u.options,p,request,async()=>[image],limits)
  assert.equal(pin.location.objectKey,'reserved-1')
  assert.deepEqual(u.counts(),{allocations:1,writes:2})
  const other=plan({capture:{...capture,captureId:'77777777-7777-4777-8777-777777777777'}})
  await reservePortableBackup(u.options,other,limits)
  await uploadPortableBackupObject(u.options,other,request,async()=>{throw Error('must not reread source')},limits)
  assert.deepEqual(u.counts(),{allocations:1,writes:2})
})
test('bounded upload rejects changed source and revocation before any pin',async()=>{
  const f=fixture(),u=uploadFixture(f),p=plan(),photo=requiredBackupObjects(p,limits).find(x=>x.kind==='photo')
  await reservePortableBackup(u.options,p,limits)
  const request={kind:'photo',reference:photo.reference}
  await assert.rejects(uploadPortableBackupObject(u.options,p,request,async()=>[Buffer.from('wrong')],limits),/verification-failed/)
  await assert.rejects(uploadPortableBackupObject(u.options,p,request,async function*(){yield image;f.db.rows.set(accountPath,{...f.account,authorizationRevision:2})},limits),/session-changed/)
  assert.equal(f.db.rows.get(capturePath(p)).verifiedPins,0)
})
test('manifest writer builds from durable pins and retries immutable manifest object before completing marker',async()=>{
  const f=fixture(),u=uploadFixture(f),p=plan()
  await reservePortableBackup(u.options,p,limits)
  await assert.rejects(uploadPortableBackupManifest(u.options,p,limits),/backup-incomplete/)
  for(const obj of requiredBackupObjects(p,limits))await uploadPortableBackupObject(u.options,p,{kind:obj.kind,reference:obj.reference},async()=>[obj.kind==='photo'?image:snapshot],limits)
  u.loseResponse()
  await assert.rejects(uploadPortableBackupManifest(u.options,p,limits),/retry/)
  await assert.rejects(loadPortableRestoreMarker(u.options,selection(p),limits),/backup-incomplete/)
  const marker=await uploadPortableBackupManifest(u.options,p,limits)
  assert.equal(marker.manifest.location.objectKey,'reserved-3')
  assert.deepEqual(await loadPortableRestoreMarker(u.options,selection(p),limits),marker)
  assert.deepEqual(await uploadPortableBackupManifest(u.options,p,limits),marker)
  assert.equal(u.counts().allocations,3)
})

test('historical restore egress verifies manifest and subset, returns redacted descriptor and only exact authorized bounded chunks',async()=>{
  const f=fixture(),u=uploadFixture(f),p=plan();await reservePortableBackup(u.options,p,limits)
  for(const obj of requiredBackupObjects(p,limits))await uploadPortableBackupObject(u.options,p,{kind:obj.kind,reference:obj.reference},async()=>[obj.kind==='photo'?image:snapshot],limits)
  await uploadPortableBackupManifest(u.options,p,limits)
  f.db.rows.set(shopPath+'/sync/live',{state:'active',schemaVersion:2,minimumClientProtocol:2,datasetId:'88888888-8888-4888-8888-888888888888',epoch:'99999999-9999-4999-8999-999999999999'})
  const adapter={...u.options.adapter,readRange:async({location,offset})=>f.provider.get(location.objectKey).subarray(offset,offset+65536)}
  const option={...u.options,adapter,inspectSubset:async()=>({datasetId:source.datasetId,capture:p.capture,photoSets:p.photoSets}),jobService:{inspectRestore:(selection,stage)=>inspectStoredRestoreSnapshot({...u.options,adapter},selection,stage,limits),readRestoreRange:(selection,request)=>readStoredRestoreRange({...u.options,adapter},selection,request,limits)}}
  const api=makePortableBackupEgress(option),request={accountKey:destination.accountKey,captureId:p.capture.captureId}
  await assert.rejects(api.readRestoreChunk({...request,kind:'photo',reference:ref(image),offset:0}),/backup-incomplete/)
  const opened=await api.openRestore(request);assert.deepEqual(opened,{source:p.source,capture:p.capture,snapshot:p.snapshot,dependencyCount:1,planDigest:p.planDigest})
  assert.deepEqual(await api.listRestoreDependencies({...request,afterIndex:0,limit:100}),{references:[ref(image)],nextIndex:null})
  const piece=await api.readRestoreChunk({...request,kind:'photo',reference:ref(image),offset:0});assert.deepEqual(Buffer.from(piece.bytesBase64,'base64'),image);assert.equal(piece.nextOffset,image.length);assert.equal(piece.chunkSha256,ref(image).sha256)
  await assert.rejects(api.readRestoreChunk({...request,kind:'photo',reference:ref(Buffer.from('foreign')),offset:0}),/backup-verification-failed|invalid-portable-backup/)
  f.db.rows.set(accountPath,{...f.account,enabled:false,authorizationRevision:2});await assert.rejects(api.readRestoreChunk({...request,kind:'photo',reference:ref(image),offset:0}),/denied|session-changed/)
})
