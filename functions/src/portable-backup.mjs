import {createHash} from 'node:crypto'
import {TextDecoder} from 'node:util'

// Independent of the managed live-photo protocol. Preserve exact legacy and
// template photo bytes permitted by LocalBackup, not just new <=500 KB JPEGs.
export const PORTABLE_BACKUP_VERSION=1
export const PORTABLE_PHOTO_MAX_BYTES=20*1024*1024
export const PORTABLE_CHUNK_MAX_BYTES=64*1024
const LONG_MAX=9223372036854775807n
const uuid=value=>typeof value==='string' && /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(value)
const sha=value=>typeof value==='string' && /^[0-9a-f]{64}$/.test(value)
const positive=value=>Number.isSafeInteger(value) && value>0
const token=value=>typeof value==='string' && /^[A-Za-z0-9_-]{1,128}$/.test(value)
const jsonHash=value=>createHash('sha256').update(JSON.stringify(value)).digest('hex')
const same=(a,b)=>JSON.stringify(a)===JSON.stringify(b)
const lexical=(a,b)=>a<b?-1:a>b?1:0
// Internal validated and deeply frozen plans can reuse their derived object
// index during a bounded server-side copy pass. Untrusted decoded plans are
// always validated and normalized, and stricter policy cannot reuse a cache.
const validatedPlans=new WeakMap()
const objectLists=new WeakMap()
const objectIndexes=new WeakMap()
const error=code=>{throw new Error(code)}
const invalid=()=>error('invalid-portable-backup')

function shape(value,keys) {
  if(!value || typeof value!=='object' || Array.isArray(value) ||
     Object.getPrototypeOf(value)!==Object.prototype ||
     Object.keys(value).length!==keys.length || keys.some(key=>!Object.hasOwn(value,key)))invalid()
}

function policy(limits) {
  shape(limits,['maxSnapshotBytes','maxPhotoReferences','maxManifestBytes'])
  if(!positive(limits.maxSnapshotBytes)||!positive(limits.maxPhotoReferences)||!positive(limits.maxManifestBytes))invalid()
  return limits
}

function sourceScope(value) {
  shape(value,['projectId','shopId','datasetId','epoch'])
  if(!token(value.projectId)||!token(value.shopId)||!uuid(value.datasetId)||!uuid(value.epoch))invalid()
  return Object.freeze({projectId:value.projectId,shopId:value.shopId,datasetId:value.datasetId,epoch:value.epoch})
}

function target(value) {
  shape(value,['provider','accountKey','folderKey'])
  if(!token(value.provider)||!token(value.accountKey)||!token(value.folderKey))invalid()
  return Object.freeze({provider:value.provider,accountKey:value.accountKey,folderKey:value.folderKey})
}

function backupScope(source,destination) {
  // Source epoch/dataset are provenance, NOT the authorization/lookup scope for
  // restoring an independently held backup after the live generation changes.
  return Object.freeze({projectId:source.projectId,shopId:source.shopId,...destination})
}

function checkedBackupScope(value) {
  shape(value,['projectId','shopId','provider','accountKey','folderKey'])
  if(!token(value.projectId)||!token(value.shopId))invalid()
  return Object.freeze({projectId:value.projectId,shopId:value.shopId,...target({
    provider:value.provider,accountKey:value.accountKey,folderKey:value.folderKey})})
}

function exactLocation(value,destination) {
  shape(value,['provider','accountKey','folderKey','objectKey'])
  const root=target({provider:value.provider,accountKey:value.accountKey,folderKey:value.folderKey})
  if(!same(root,destination)||!token(value.objectKey))invalid()
  return Object.freeze({...root,objectKey:value.objectKey})
}

function reference(value,maxBytes) {
  shape(value,['sha256','sizeBytes'])
  if(!sha(value.sha256)||!positive(value.sizeBytes)||value.sizeBytes>maxBytes)invalid()
  return Object.freeze({sha256:value.sha256,sizeBytes:value.sizeBytes})
}

function decimalLong(value) {
  if(typeof value!=='string'||value.length>19||!/^(0|[1-9][0-9]*)$/.test(value)||BigInt(value)>LONG_MAX)invalid()
  return value
}

function captureIdentity(value) {
  shape(value,['captureId','revision','capturedAt','archiveVersion','roomVersion','roomIdentity'])
  if(!uuid(value.captureId)||value.archiveVersion!==3||value.roomVersion!==1||
     typeof value.roomIdentity!=='string'||!/^[0-9a-f]{32}$/.test(value.roomIdentity))invalid()
  return Object.freeze({captureId:value.captureId,revision:decimalLong(value.revision),
    capturedAt:decimalLong(value.capturedAt),archiveVersion:value.archiveVersion,
    roomVersion:value.roomVersion,roomIdentity:value.roomIdentity})
}

function orderedPhotoSets(value,limits) {
  if(!Array.isArray(value)||value.length>limits.maxPhotoReferences)invalid()
  const owners=new Set(),sizes=new Map()
  let count=0
  const sets=value.map(set=>{
    shape(set,['kind','id','references'])
    if(!['product','template'].includes(set.kind)||!uuid(set.id)||
       !Array.isArray(set.references)||set.references.length<1||
       (set.kind==='template'&&set.references.length!==1)||
       set.references.length>limits.maxPhotoReferences-count)invalid()
    count+=set.references.length
    const owner=set.kind+':'+set.id
    if(owners.has(owner))invalid()
    owners.add(owner)
    const seen=new Set()
    const references=set.references.map(raw=>{
      const ref=reference(raw,PORTABLE_PHOTO_MAX_BYTES)
      if(seen.has(ref.sha256)||(sizes.has(ref.sha256)&&sizes.get(ref.sha256)!==ref.sizeBytes))invalid()
      seen.add(ref.sha256);sizes.set(ref.sha256,ref.sizeBytes)
      return ref
    })
    return Object.freeze({kind:set.kind,id:set.id,references:Object.freeze(references)})
  })
  sets.sort((a,b)=>lexical(a.kind+':'+a.id,b.kind+':'+b.id))
  return Object.freeze(sets)
}

/** Internal, trusted capture descriptor only. The snapshot object contains
 * frozen LocalBackup v3 business/schema/manifest material, NOT a standalone
 * restorable ZIP with the photo blobs removed. The integration must derive
 * ordered refs from those same transactional business rows and reconstruct and
 * validate the complete existing archive before Android activation.
 */
export function makePortableBackupPlan(input,limits) {
  policy(limits)
  shape(input,['source','capture','destination','snapshot','photoSets'])
  const plan={schemaVersion:PORTABLE_BACKUP_VERSION,source:sourceScope(input.source),
    capture:captureIdentity(input.capture),destination:target(input.destination),
    snapshot:reference(input.snapshot,limits.maxSnapshotBytes),
    photoSets:orderedPhotoSets(input.photoSets,limits)}
  const verified=Object.freeze({...plan,planDigest:jsonHash(plan)})
  validatedPlans.set(verified,JSON.stringify([limits.maxSnapshotBytes,limits.maxPhotoReferences,limits.maxManifestBytes]))
  return verified
}

export function validatePortableBackupPlan(value,limits) {
  policy(limits)
  const key=JSON.stringify([limits.maxSnapshotBytes,limits.maxPhotoReferences,limits.maxManifestBytes])
  if(value && validatedPlans.get(value)===key)return value
  shape(value,['schemaVersion','source','capture','destination','snapshot','photoSets','planDigest'])
  if(value.schemaVersion!==PORTABLE_BACKUP_VERSION)invalid()
  const actual=makePortableBackupPlan({source:value.source,capture:value.capture,
    destination:value.destination,snapshot:value.snapshot,photoSets:value.photoSets},limits)
  if(value.planDigest!==actual.planDigest)invalid()
  return actual
}

function objectId(scope,kind,ref) {
  return jsonHash(['portable-backup-object-v1',scope,kind,ref])
}

function objectsFor(plan) {
  if(objectLists.has(plan))return objectLists.get(plan)
  const scope=backupScope(plan.source,plan.destination)
  const photos=new Map()
  for(const set of plan.photoSets)for(const ref of set.references)photos.set(ref.sha256,ref)
  const entry=(kind,ref)=>{
    const id=objectId(scope,kind,ref)
    return Object.freeze({kind,reference:ref,objectId:id,
      pinId:jsonHash(['portable-backup-pin-v1',plan.planDigest,id])})
  }
  const objects=Object.freeze([entry('snapshot',plan.snapshot),
    ...[...photos.values()].sort((a,b)=>lexical(a.sha256,b.sha256)).map(ref=>entry('photo',ref))])
  objectLists.set(plan,objects)
  objectIndexes.set(plan,new Map(objects.map(object=>[object.kind+':'+object.reference.sha256,object])))
  return objects
}

/** Stable content key permits reuse across captures only in exactly the same
 * separately authorized backup scope. It deliberately includes object kind.
 */
export function requiredBackupObjects(value,limits) {
  return objectsFor(validatePortableBackupPlan(value,limits))
}

function makePin(plan,object,location,locationRevision) {
  if(!positive(locationRevision))invalid()
  const scope=backupScope(plan.source,plan.destination)
  const body={schemaVersion:PORTABLE_BACKUP_VERSION,planDigest:plan.planDigest,
    captureId:plan.capture.captureId,backupScope:scope,kind:object.kind,reference:object.reference,
    objectId:object.objectId,location:exactLocation(location,plan.destination),locationRevision}
  // The ID is stable on retry; changing the exact object key/revision under
  // this capture/pin ID is an identity conflict, not a permissible update.
  return Object.freeze({...body,pinId:object.pinId})
}

function objectFor(plan,kind,ref,limits) {
  if(!['snapshot','photo'].includes(kind))invalid()
  const checked=reference(ref,kind==='snapshot'?limits.maxSnapshotBytes:PORTABLE_PHOTO_MAX_BYTES)
  objectsFor(plan)
  const item=objectIndexes.get(plan).get(kind+':'+checked.sha256)
  if(!item||!same(item.reference,checked))invalid()
  return item
}

/** Resolve one expected content identity from the frozen plan without scanning all pins. */
export function requiredBackupObject(value,kind,ref,limits) {
  return objectFor(validatePortableBackupPlan(value,limits),kind,ref,limits)
}

function checkedPin(plan,pin,limits) {
  shape(pin,['schemaVersion','planDigest','captureId','backupScope','kind','reference','objectId',
    'location','locationRevision','pinId'])
  const object=objectFor(plan,pin.kind,pin.reference,limits)
  const actual=makePin(plan,object,pin.location,pin.locationRevision)
  if(pin.schemaVersion!==actual.schemaVersion||pin.planDigest!==actual.planDigest||
     pin.captureId!==actual.captureId||pin.objectId!==actual.objectId||pin.pinId!==actual.pinId||
     !same(checkedBackupScope(pin.backupScope),actual.backupScope))invalid()
  return actual
}

/** Normalize trusted durable pin evidence before registry/manifest comparison. */
export function validatePortableBackupPin(value,pin,limits) {
  return checkedPin(validatePortableBackupPlan(value,limits),pin,limits)
}

function authContext(operation,source,captureId,destination) {
  return Object.freeze({operation,source,captureId,backupScope:backupScope(source,destination)})
}

async function authorized(services,context) {
  if(typeof services?.authorize!=='function')invalid()
  let valid=false
  try{valid=await services.authorize(context)===true}catch{}
  if(!valid)error('backup-denied')
}

/** Bounded, sequential readback. The trusted provider adapter must enforce the
 * exact backup account/folder/location and byte/chunk bounds before returning
 * chunks. Bytes from this helper are never given to an active workspace.
 */
async function verifyStream(services,context,kind,ref,location,onChunk) {
  if(typeof services?.openRead!=='function')invalid()
  await authorized(services,context)
  let stream
  try{stream=await services.openRead({backupScope:context.backupScope,kind,reference:ref,location,
    maxBytes:ref.sizeBytes,maxChunkBytes:PORTABLE_CHUNK_MAX_BYTES})}
  catch{error('backup-unavailable')}
  if(!stream||(!stream[Symbol.asyncIterator]&&!stream[Symbol.iterator]))error('backup-unavailable')
  let count=0
  const hash=createHash('sha256')
  try{
    for await(const chunk of stream){
      if(!(chunk instanceof Uint8Array)||chunk.byteLength<1||chunk.byteLength>PORTABLE_CHUNK_MAX_BYTES||
        chunk.byteLength>ref.sizeBytes-count)error('backup-verification-failed')
      const owned=Buffer.from(chunk)
      count+=owned.length;hash.update(owned)
      if(onChunk)try{await onChunk(owned)}catch{error('backup-staging-failed')}
    }
  }catch(cause){
    if(['backup-verification-failed','backup-staging-failed'].includes(cause?.message))throw cause
    error('backup-unavailable')
  }
  if(count!==ref.sizeBytes||hash.digest('hex')!==ref.sha256)error('backup-verification-failed')
  await authorized(services,context)
}

/** Read back an independently authorized backup object. Returns pin evidence,
 * not a persisted pin. Account credentials, authorization, upload reservation,
 * immutable put and durable create-only pin CAS are caller responsibilities.
 */
export async function verifyPortableBackupPin(value,candidate,services,limits) {
  const plan=validatePortableBackupPlan(value,limits)
  shape(candidate,['kind','reference','location','locationRevision'])
  const object=objectFor(plan,candidate.kind,candidate.reference,limits)
  const pin=makePin(plan,object,candidate.location,candidate.locationRevision)
  await verifyStream(services,authContext('backup',plan.source,plan.capture.captureId,plan.destination),
    pin.kind,pin.reference,pin.location)
  return pin
}

/** Pure create-only CAS rule for a transaction over one durable pin record.
 * Never accept candidate evidence from an external client. A retry of an
 * identical pin wins; a different location or revision cannot replace it.
 */
export function acceptPortableBackupPin(value,prior,candidate,limits) {
  const plan=validatePortableBackupPlan(value,limits)
  const pin=checkedPin(plan,candidate,limits)
  if(prior===undefined||prior===null)return pin
  const existing=checkedPin(plan,prior,limits)
  if(!same(existing,pin))error('backup-pin-conflict')
  return existing
}

/** Private manifest built from a trusted read of already durable verified pins.
 * Do not place thousands of pins or this potentially large manifest in one
 * Firestore document. The eventual writer must prove durable pin completeness
 * and CAS the immutable capture/manifest digest before offering a restore point.
 */
export function buildPortableBackupManifest(value,durablePins,limits) {
  const plan=validatePortableBackupPlan(value,limits),objects=objectsFor(plan)
  if(!Array.isArray(durablePins)||durablePins.length>objects.length)invalid()
  const byObject=new Map(),locations=new Set()
  for(const raw of durablePins){
    const pin=checkedPin(plan,raw,limits)
    if(byObject.has(pin.objectId)||locations.has(pin.location.objectKey))invalid()
    byObject.set(pin.objectId,pin);locations.add(pin.location.objectKey)
  }
  if(byObject.size!==objects.length)error('backup-incomplete')
  const pins=objects.map(object=>byObject.get(object.objectId)??error('backup-incomplete'))
  return Object.freeze({schemaVersion:PORTABLE_BACKUP_VERSION,plan,pins:Object.freeze(pins)})
}

function checkedManifest(value,limits) {
  shape(value,['schemaVersion','plan','pins'])
  if(value.schemaVersion!==PORTABLE_BACKUP_VERSION)invalid()
  return buildPortableBackupManifest(value.plan,value.pins,limits)
}

export function encodePortableBackupManifest(value,limits) {
  const actual=checkedManifest(value,limits)
  const bytes=Buffer.from(JSON.stringify(actual),'utf8')
  if(bytes.length>limits.maxManifestBytes)invalid()
  return bytes
}

/** Return a *candidate* completion marker only after the exact manifest itself
 * was written and independently read back. No database transaction or provider
 * write occurs here. The eventual service must reauthorize and atomically commit
 * this marker against the immutable capture plan and durable verified pins.
 */
export async function verifyPortableBackupCompletion(value,receipt,services,limits) {
  const manifest=checkedManifest(value,limits),plan=manifest.plan
  shape(receipt,['location','locationRevision'])
  if(!positive(receipt.locationRevision))invalid()
  const location=exactLocation(receipt.location,plan.destination)
  if(manifest.pins.some(pin=>pin.location.objectKey===location.objectKey))invalid()
  const bytes=encodePortableBackupManifest(manifest,limits)
  const ref=reference({sha256:createHash('sha256').update(bytes).digest('hex'),sizeBytes:bytes.length},limits.maxManifestBytes)
  await verifyStream(services,authContext('backup',plan.source,plan.capture.captureId,plan.destination),
    'manifest',ref,location)
  return Object.freeze({schemaVersion:PORTABLE_BACKUP_VERSION,state:'complete',source:plan.source,
    captureId:plan.capture.captureId,destination:plan.destination,planDigest:plan.planDigest,
    manifest:Object.freeze({reference:ref,location,locationRevision:receipt.locationRevision})})
}

function checkedMarker(value,limits) {
  shape(value,['schemaVersion','state','source','captureId','destination','planDigest','manifest'])
  if(value.schemaVersion!==PORTABLE_BACKUP_VERSION||value.state!=='complete'||!uuid(value.captureId)||!sha(value.planDigest))invalid()
  const source=sourceScope(value.source),destination=target(value.destination)
  shape(value.manifest,['reference','location','locationRevision'])
  if(!positive(value.manifest.locationRevision))invalid()
  return Object.freeze({schemaVersion:PORTABLE_BACKUP_VERSION,state:'complete',source,
    captureId:value.captureId,destination,planDigest:value.planDigest,manifest:Object.freeze({
      reference:reference(value.manifest.reference,limits.maxManifestBytes),
      location:exactLocation(value.manifest.location,destination),locationRevision:value.manifest.locationRevision,
    })})
}

export function validatePortableBackupMarker(value,limits) {
  policy(limits)
  return checkedMarker(value,limits)
}

export function normalizePortableRestoreSelection(selection) {
  shape(selection,['source','captureId','destination'])
  if(!uuid(selection.captureId))invalid()
  return Object.freeze({source:sourceScope(selection.source),captureId:selection.captureId,
    destination:target(selection.destination)})
}

function verifySnapshotDependencies(plan,descriptor,limits) {
  try{
    shape(descriptor,['datasetId','capture','photoSets'])
    if(descriptor.datasetId!==plan.source.datasetId||!same(captureIdentity(descriptor.capture),plan.capture)||
       !same(orderedPhotoSets(descriptor.photoSets,limits),plan.photoSets))error('backup-dependency-mismatch')
  }catch{error('backup-dependency-mismatch')}
}

async function verifiedRestoreManifest(marker,context,services,limits) {
  const chunks=[]
    await verifyStream(services,context,'manifest',marker.manifest.reference,marker.manifest.location,bytes=>chunks.push(bytes))
    const encoded=Buffer.concat(chunks)
    let manifest
    try{
      manifest=checkedManifest(JSON.parse(new TextDecoder('utf-8',{fatal:true}).decode(encoded)),limits)
    }catch{invalid()}
    if(!encodePortableBackupManifest(manifest,limits).equals(encoded)||
      manifest.plan.planDigest!==marker.planDigest||manifest.plan.capture.captureId!==marker.captureId||
      !same(manifest.plan.source,marker.source)||!same(manifest.plan.destination,marker.destination)||
      manifest.pins.some(pin=>pin.location.objectKey===marker.manifest.location.objectKey))invalid()
  return manifest
}
/** Transport preflight verifies provider-held canonical manifest and exact
 * business snapshot/derived dependencies; no activation and no claim that
 * every photo has been delivered yet. Android verifies full object digest
 * from bounded range responses before existing RestoreValidation. */
export async function inspectPortableRestoreSnapshot(value,selection,services,limits){
  policy(limits);const marker=checkedMarker(value,limits),selected=normalizePortableRestoreSelection(selection)
  if(!same(selected.source,marker.source)||!same(selected.destination,marker.destination)||selected.captureId!==marker.captureId)error('backup-selection-mismatch')
  const context=authContext('restore',marker.source,marker.captureId,marker.destination),stage=services.staging
  if(!stage||['openObject','inspectBusinessSnapshot','discard'].some(k=>typeof stage[k]!=='function'))invalid()
  try{
    const manifest=await verifiedRestoreManifest(marker,context,services,limits),pin=manifest.pins.find(p=>p.kind==='snapshot')
    if(!pin)invalid();const writer=await stage.openObject({kind:pin.kind,reference:pin.reference})
    if(!writer||typeof writer.write!=='function'||typeof writer.finish!=='function')invalid()
    await verifyStream(services,context,pin.kind,pin.reference,pin.location,chunk=>writer.write(chunk));await writer.finish()
    let descriptor;try{descriptor=await stage.inspectBusinessSnapshot()}catch{error('backup-dependency-mismatch')}
    verifySnapshotDependencies(manifest.plan,descriptor,limits);await authorized(services,context);return manifest
  }catch(cause){await stage.discard();throw cause}
}
/** Locate a verified immutable pin by exact marker-bound content identity,
 * independent of old live generation. Registry callers still verify record
 * equality and current account/role before serving anything. */
export function restorePinIdentity(value,kind,ref,limits){
  const marker=checkedMarker(value,limits);if(!['snapshot','photo'].includes(kind))invalid()
  const checked=reference(ref,kind==='snapshot'?limits.maxSnapshotBytes:PORTABLE_PHOTO_MAX_BYTES),scope=backupScope(marker.source,marker.destination),id=objectId(scope,kind,checked)
  return {kind,reference:checked,objectId:id,pinId:jsonHash(['portable-backup-pin-v1',marker.planDigest,id])}
}
export function validateRestorePin(value,descriptor,pin,limits){
  const marker=checkedMarker(value,limits),object=restorePinIdentity(marker,descriptor.kind,descriptor.reference,limits)
  shape(pin,['schemaVersion','planDigest','captureId','backupScope','kind','reference','objectId','location','locationRevision','pinId'])
  const expected=makePin({source:marker.source,destination:marker.destination,capture:{captureId:marker.captureId},planDigest:marker.planDigest},object,pin.location,pin.locationRevision)
  if(!same(checkedBackupScope(pin.backupScope),expected.backupScope)||
    !same(reference(pin.reference,descriptor.kind==='snapshot'?limits.maxSnapshotBytes:PORTABLE_PHOTO_MAX_BYTES),expected.reference)||
    !same(exactLocation(pin.location,marker.destination),expected.location)||
    ['schemaVersion','planDigest','captureId','kind','objectId','locationRevision','pinId'].some(k=>pin[k]!==expected[k]))invalid()
  return expected
}

/** Internal restore preflight from a trusted durable completion marker and
 * explicit independently authorized backup selection. Verify the manifest
 * itself, then stage each distinct object, comparing ordered photo dependencies
 * to the trusted business snapshot inspector before reading the photos.
 *
 * The staging adapter MUST be isolated and must not activate the workspace.
 * This function returns verified-staging evidence, NOT a restorable Room
 * generation: reconstruct LocalBackup v3 and run existing full RestoreValidation
 * and activation checks in the later Android integration. No current live
 * locator, old-generation membership lookup or credentials are accepted here.
 */
export async function preparePortableRestore(value,selection,services,limits) {
  policy(limits)
  const marker=checkedMarker(value,limits)
  const selected=normalizePortableRestoreSelection(selection)
  if(!same(selected.source,marker.source)||!same(selected.destination,marker.destination)||
    selected.captureId!==marker.captureId)error('backup-selection-mismatch')
  const staging=services?.staging
  if(!staging||['openObject','inspectBusinessSnapshot','finish','discard'].some(key=>typeof staging[key]!=='function'))invalid()
  const context=authContext('restore',marker.source,marker.captureId,marker.destination)
  try{
    const manifest=await verifiedRestoreManifest(marker,context,services,limits)
    for(const pin of manifest.pins){
      await authorized(services,context)
      let writer
      try{writer=await staging.openObject({kind:pin.kind,reference:pin.reference})}catch{error('backup-staging-failed')}
      if(!writer||typeof writer.write!=='function'||typeof writer.finish!=='function')error('backup-staging-failed')
      await verifyStream(services,context,pin.kind,pin.reference,pin.location,chunk=>writer.write(chunk))
      try{await writer.finish()}catch{error('backup-staging-failed')}
      if(pin.kind==='snapshot'){
        // An inspector must parse the staged business material, not simply echo
        // the outer manifest. Reject incomplete/foreign dependency declarations.
        let descriptor
        try{descriptor=await staging.inspectBusinessSnapshot()}catch{error('backup-dependency-mismatch')}
        verifySnapshotDependencies(manifest.plan,descriptor,limits)
      }
    }
    await authorized(services,context)
    try{await staging.finish(manifest)}catch{error('backup-staging-failed')}
    await authorized(services,context)
    return Object.freeze({state:'verified-staging',manifest})
  }catch(cause){
    try{await staging.discard()}catch{error('backup-staging-discard-failed')}
    throw cause
  }
}
