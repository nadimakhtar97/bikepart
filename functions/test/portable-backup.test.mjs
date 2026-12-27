import test from 'node:test'
import assert from 'node:assert/strict'
import {createHash} from 'node:crypto'
import {
  makePortableBackupPlan, requiredBackupObjects, verifyPortableBackupPin,
  acceptPortableBackupPin, buildPortableBackupManifest, encodePortableBackupManifest,
  verifyPortableBackupCompletion, preparePortableRestore, inspectPortableRestoreSnapshot,
} from '../src/portable-backup.mjs'

const limits={maxSnapshotBytes:2_000_000,maxPhotoReferences:100,maxManifestBytes:100_000}
const source={projectId:'demo-bikepart',shopId:'bikepart-shop',
  datasetId:'11111111-1111-4111-8111-111111111111',epoch:'22222222-2222-4222-8222-222222222222'}
const capture={captureId:'33333333-3333-4333-8333-333333333333',revision:'9223372036854775807',
  capturedAt:'1798416000000',archiveVersion:3,roomVersion:1,roomIdentity:'9402e4560dbc999352e65b901f1f436a'}
const destination={provider:'drive',accountKey:'backup-account',folderKey:'backup-folder'}
const secondDestination={...destination,accountKey:'other-backup-account'}
const photoA=Buffer.from('canonical-photo-a'),photoB=Buffer.alloc(600_001,7) // legacy/template bytes must not be silently recompressed
const snapshotBytes=Buffer.from('synthetic business archive, without duplicated photo blobs')
const ref=bytes=>({sha256:createHash('sha256').update(bytes).digest('hex'),sizeBytes:bytes.length})
const photos=[
  {kind:'product',id:'44444444-4444-4444-8444-444444444444',references:[ref(photoB),ref(photoA)]},
  {kind:'template',id:'55555555-5555-4555-8555-555555555555',references:[ref(photoA)]},
  {kind:'product',id:'66666666-6666-4666-8666-666666666666',references:[ref(photoB)]},
]
const input=overrides=>({source,capture,destination,snapshot:ref(snapshotBytes),photoSets:photos,...overrides})
const plan=overrides=>makePortableBackupPlan(input(overrides),limits)
const bytesByHash=new Map([snapshotBytes,photoA,photoB].map(bytes=>[ref(bytes).sha256,bytes]))
const scopeFor=p=>({projectId:p.source.projectId,shopId:p.source.shopId,...p.destination})
const locationFor=(p,object)=>({...p.destination,objectKey:object.kind+'-'+object.reference.sha256})

function fakeStorage(p) {
  const objects=new Map(),reads=[]
  const key=location=>JSON.stringify([location.provider,location.accountKey,location.folderKey,location.objectKey])
  const target=scopeFor(p)
  let allowed=true
  function put(location,bytes){objects.set(key(location),Buffer.from(bytes))}
  for(const object of requiredBackupObjects(p,limits)) put(locationFor(p,object),bytesByHash.get(object.reference.sha256))
  return {
    put,remove:location=>objects.delete(key(location)),reads,setAllowed:value=>{allowed=value},
    services:{
      authorize:async context=>allowed && JSON.stringify(context.backupScope)===JSON.stringify(target),
      openRead:async ({backupScope,location,maxBytes})=>{
        assert.deepEqual(backupScope,target)
        assert.equal(location.accountKey,target.accountKey)
        assert.equal(location.folderKey,target.folderKey)
        reads.push({location,maxBytes})
        const bytes=objects.get(key(location))
        if(!bytes)throw new Error('missing-object')
        return (async function*(){for(let i=0;i<bytes.length;i+=4096)yield bytes.subarray(i,i+4096)})()
      },
    },
  }
}

async function durablePins(p,storage) {
  const pins=new Map()
  for(const object of requiredBackupObjects(p,limits)){
    const candidate=await verifyPortableBackupPin(p,{kind:object.kind,reference:object.reference,
      location:locationFor(p,object),locationRevision:1},storage.services,limits)
    pins.set(candidate.pinId,acceptPortableBackupPin(p,pins.get(candidate.pinId),candidate,limits))
  }
  return [...pins.values()]
}

async function completed(p,storage) {
  const pins=await durablePins(p,storage)
  const manifest=buildPortableBackupManifest(p,pins,limits)
  const encoded=encodePortableBackupManifest(manifest,limits)
  const location={...p.destination,objectKey:'manifest-'+p.capture.captureId}
  storage.put(location,encoded)
  const marker=await verifyPortableBackupCompletion(manifest,{location,locationRevision:1},storage.services,limits)
  return {manifest,marker,location,encoded,pins}
}

function selection(p){return {source:p.source,captureId:p.capture.captureId,destination:p.destination}}

function staging(p,overrides={}) {
  const objects=new Map();let discarded=0,finished=0
  return {
    objects,get discarded(){return discarded},get finished(){return finished},
    service:{
      openObject:async ({kind,reference})=>{
        const chunks=[]
        return {write:async chunk=>{chunks.push(Buffer.from(chunk))},
          finish:async ()=>{objects.set(kind+':'+reference.sha256,Buffer.concat(chunks))}}
      },
      inspectBusinessSnapshot:async ()=>({datasetId:p.source.datasetId,capture:p.capture,photoSets:p.photoSets,...overrides}),
      finish:async ()=>{finished++},
      discard:async ()=>{discarded++;objects.clear()},
    },
  }
}

test('plan preserves product photo order, deduplicates legacy and canonical hashes within one backup scope',()=>{
  const p=plan(),objects=requiredBackupObjects(p,limits)
  assert.equal(objects.length,3)
  assert.equal(objects[0].kind,'snapshot')
  assert.deepEqual(p.photoSets.find(set=>set.id===photos[0].id).references,[ref(photoB),ref(photoA)])
  assert.equal(p.photoSets.find(set=>set.kind==='template').references.length,1)
  assert.equal(p.planDigest,plan({photoSets:[...photos].reverse()}).planDigest)
  assert.notEqual(p.planDigest,plan({photoSets:[{...photos[0],references:[ref(photoA),ref(photoB)]},...photos.slice(1)]}).planDigest)
  const newer=plan({capture:{...capture,captureId:'77777777-7777-4777-8777-777777777777'}})
  assert.notEqual(newer.planDigest,p.planDigest)
  assert.deepEqual(requiredBackupObjects(newer,limits).map(x=>x.objectId),objects.map(x=>x.objectId))
  assert.notDeepEqual(requiredBackupObjects(plan({destination:secondDestination}),limits).map(x=>x.objectId),objects.map(x=>x.objectId))
})

test('plan fails closed on invalid/ambiguous identities, limits and dependency shape',()=>{
  for(const changes of [
    {source:{...source,datasetId:'wrong'}},{capture:{...capture,revision:'9223372036854775808'}},
    {capture:{...capture,revision:'01'}},{capture:{...capture,archiveVersion:4}},
    {capture:{...capture,roomVersion:0}},{snapshot:{...ref(snapshotBytes),sizeBytes:limits.maxSnapshotBytes+1}},
    {destination:{...destination,secretRef:'secret'}},
    {photoSets:[photos[0],photos[0]]},{photoSets:[{...photos[1],references:[ref(photoA),ref(photoB)]}]},
    {photoSets:[{...photos[0],references:[ref(photoA),ref(photoA)]}]},
    {photoSets:[photos[0],{...photos[2],references:[{sha256:ref(photoA).sha256,sizeBytes:99}]}]},
    {photoSets:[{...photos[0],references:[{sha256:ref(photoA).sha256,sizeBytes:20*1024*1024+1}]}]},
  ])assert.throws(()=>plan(changes),/invalid-portable-backup/)
  assert.throws(()=>makePortableBackupPlan(input(),{...limits,maxPhotoReferences:3}),/invalid-portable-backup/)
})

test('interrupted pin registration is retryable and cannot publish missing, extra or changed locations',async()=>{
  const p=plan(),storage=fakeStorage(p),objects=requiredBackupObjects(p,limits),pins=[]
  const first=await verifyPortableBackupPin(p,{kind:objects[0].kind,reference:objects[0].reference,
    location:locationFor(p,objects[0]),locationRevision:1},storage.services,limits)
  pins.push(acceptPortableBackupPin(p,undefined,first,limits))
  assert.throws(()=>buildPortableBackupManifest(p,pins,limits),/backup-incomplete/)
  const reread=await verifyPortableBackupPin(p,{kind:objects[0].kind,reference:objects[0].reference,
    location:locationFor(p,objects[0]),locationRevision:1},storage.services,limits)
  assert.deepEqual(acceptPortableBackupPin(p,pins[0],reread,limits),pins[0])
  const reordered={...pins[0],backupScope:Object.fromEntries(Object.entries(pins[0].backupScope).reverse())}
  assert.deepEqual(acceptPortableBackupPin(p,reordered,reread,limits),pins[0])
  const alternate={...locationFor(p,objects[0]),objectKey:'different-copy'}
  storage.put(alternate,snapshotBytes)
  const changed=await verifyPortableBackupPin(p,{kind:objects[0].kind,reference:objects[0].reference,
    location:alternate,locationRevision:2},storage.services,limits)
  assert.throws(()=>acceptPortableBackupPin(p,pins[0],changed,limits),/backup-pin-conflict/)
  const all=await durablePins(p,storage)
  assert.throws(()=>buildPortableBackupManifest(p,[...all,all[0]],limits),/invalid-portable-backup/)
  assert.throws(()=>buildPortableBackupManifest(p,[...all.slice(1),{...all[0],location:{...all[0].location,accountKey:'other'}}],limits),/invalid-portable-backup/)
  assert.equal(buildPortableBackupManifest(p,all,limits).pins.length,3)
})

test('pin requires exact destination, bounded readback and current independent authorization',async()=>{
  const p=plan(),storage=fakeStorage(p),object=requiredBackupObjects(p,limits)[1]
  const request={kind:object.kind,reference:object.reference,location:locationFor(p,object),locationRevision:1}
  await assert.rejects(verifyPortableBackupPin(p,{...request,location:{...request.location,folderKey:'live-folder'}},storage.services,limits),/invalid-portable-backup/)
  storage.put(request.location,Buffer.alloc(object.reference.sizeBytes,33))
  await assert.rejects(verifyPortableBackupPin(p,request,storage.services,limits),/backup-verification-failed/)
  storage.put(request.location,Buffer.alloc(object.reference.sizeBytes+1))
  await assert.rejects(verifyPortableBackupPin(p,request,storage.services,limits),/backup-verification-failed/)
  storage.remove(request.location)
  await assert.rejects(verifyPortableBackupPin(p,request,storage.services,limits),/backup-unavailable/)
  storage.put(request.location,bytesByHash.get(object.reference.sha256))
  const revoked={...storage.services,openRead:async descriptor=>{
    const stream=await storage.services.openRead(descriptor)
    storage.setAllowed(false);return stream
  }}
  await assert.rejects(verifyPortableBackupPin(p,request,revoked,limits),/backup-denied/)
})

test('completion candidate requires exact manifest reread; malformed/partial snapshots cannot restore',async()=>{
  const p=plan(),storage=fakeStorage(p),pins=await durablePins(p,storage),manifest=buildPortableBackupManifest(p,pins,limits)
  const location={...destination,objectKey:'manifest-'+capture.captureId}
  storage.put(location,Buffer.from('wrong'))
  await assert.rejects(verifyPortableBackupCompletion(manifest,{location,locationRevision:1},storage.services,limits),/backup-verification-failed/)
  const done=await completed(p,storage)
  const stage=staging(p)
  await assert.rejects(preparePortableRestore({...done.marker,state:'pending'},selection(p),{...storage.services,staging:stage.service},limits),/invalid-portable-backup/)
  assert.equal(stage.finished,0)
  assert.equal(stage.objects.size,0)
  const foreign={...selection(p),source:{...source,datasetId:'88888888-8888-4888-8888-888888888888'}}
  await assert.rejects(preparePortableRestore(done.marker,foreign,{...storage.services,staging:stage.service},limits),/backup-selection-mismatch/)
})

test('restore uses only authorized backup locations, verifies every exact blob and preserves ordered dependencies',async()=>{
  const p=plan(),storage=fakeStorage(p),done=await completed(p,storage),stage=staging(p)
  storage.reads.length=0
  const restored=await preparePortableRestore(done.marker,selection(p),{...storage.services,staging:stage.service},limits)
  assert.equal(restored.state,'verified-staging')
  assert.equal(stage.finished,1)
  assert.equal(stage.discarded,0)
  assert.deepEqual(restored.manifest.plan.photoSets,p.photoSets)
  assert.equal(storage.reads.length,4) // independent manifest, business snapshot, two unique photo blobs
  assert.ok(storage.reads.every(read=>read.location.accountKey===destination.accountKey))
  for(const object of requiredBackupObjects(p,limits))
    assert.deepEqual(stage.objects.get(object.kind+':'+object.reference.sha256),bytesByHash.get(object.reference.sha256))
})

test('restore aborts on manifest tamper, missing/corrupt blob, wrong business refs or revoked grant',async()=>{
  const p=plan(),storage=fakeStorage(p),done=await completed(p,storage)
  const reject=async (stage,services,code)=>{
    await assert.rejects(preparePortableRestore(done.marker,selection(p),{...services,staging:stage.service},limits),code)
    assert.equal(stage.finished,0);assert.equal(stage.discarded,1);assert.equal(stage.objects.size,0)
  }
  storage.put(done.location,Buffer.from(done.encoded.toString().replace('backup-folder','foreign-folder')))
  await reject(staging(p),storage.services,/backup-verification-failed/)
  storage.put(done.location,done.encoded)
  const blob=requiredBackupObjects(p,limits).find(x=>x.kind==='photo')
  const location=locationFor(p,blob)
  storage.remove(location)
  await reject(staging(p),storage.services,/backup-unavailable/)
  storage.put(location,Buffer.alloc(blob.reference.sizeBytes,99))
  await reject(staging(p),storage.services,/backup-verification-failed/)
  storage.put(location,bytesByHash.get(blob.reference.sha256))
  storage.reads.length=0
  await reject(staging(p,{photoSets:[photos[1]]}),storage.services,/backup-dependency-mismatch/)
  assert.equal(storage.reads.length,2) // do not download further photos after snapshot disagreement
  let calls=0
  const revoked={...storage.services,authorize:async request=>++calls<=3 && storage.services.authorize(request)}
  await reject(staging(p),revoked,/backup-denied/)
})

test('restore transport preflight verifies exact manifest and business subset before advertising dependencies, not photo activation',async()=>{
  const p=plan(),storage=fakeStorage(p),done=await completed(p,storage),stage=staging(p);storage.reads.length=0
  const manifest=await inspectPortableRestoreSnapshot(done.marker,selection(p),{...storage.services,staging:stage.service},limits)
  assert.deepEqual(manifest.plan,p);assert.equal(storage.reads.length,2);assert.equal(stage.finished,0)
})
