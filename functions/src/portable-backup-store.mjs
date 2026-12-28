import {createHash} from 'node:crypto'
import {FieldPath} from 'firebase-admin/firestore'
import {digest} from './commit.mjs'
import {authorizeManagedPhoto,verifyManagedPhotoToken} from './managed-photo-auth.mjs'
import {
  validatePortableBackupPlan, requiredBackupObjects, requiredBackupObject, verifyPortableBackupPin,
  validatePortableBackupPin, acceptPortableBackupPin, buildPortableBackupManifest,
  verifyPortableBackupCompletion, validatePortableBackupMarker, normalizePortableRestoreSelection, preparePortableRestore,
  encodePortableBackupManifest, PORTABLE_CHUNK_MAX_BYTES, inspectPortableRestoreSnapshot, restorePinIdentity, validateRestorePin,
} from './portable-backup.mjs'

// INTERNAL ONLY. These shop-level collections intentionally do not depend on
// the source live generation. No callable, consent flow, provider writer or
// retention/delete job is exported. Only trusted server callers may supply a
// validated capture plan, a separately consented backup account and an adapter.
const VERSION=1
const PIN_BATCH=50
const positive=value=>Number.isSafeInteger(value)&&value>0
const token=value=>typeof value==='string'&&/^[A-Za-z0-9_-]{1,128}$/.test(value)
const same=(a,b)=>{try{return digest(a)===digest(b)}catch{return false}}
const fail=code=>{throw new Error(code)}
const scopeFor=plan=>({projectId:plan.source.projectId,shopId:plan.source.shopId,...plan.destination})
const actor=options=>verifyManagedPhotoToken(options.auth,options.config,options.idToken)

function time(options) {
  const value=(options.now??Date.now)()
  if(!Number.isSafeInteger(value)||value<0)fail('invalid-portable-backup')
  return value
}

async function stillActor(options,uid) {
  if(await actor(options)!==uid)fail('denied')
}

/** Backup requires a current managed source and active Admin. Restore checks
 * current shop Admin + independent backup-purpose consent, NOT the old source
 * marker. A later Android activation still has its own target-workspace gates.
 */
async function gate(tx,options,{source,destination},uid,mode) {
  if(source.projectId!==options.config?.projectId||source.shopId!==options.config?.shopId)fail('denied')
  const shop=options.db.doc('shops/'+source.shopId)
  if(mode==='backup'){
    await authorizeManagedPhoto(tx,options.db,options.config,{scope:source,uid,action:'manage',productId:null})
  }else{
    const member=(await tx.get(shop.collection('members').doc(uid))).data()
    if(member?.active!==true||member.role!=='admin')fail('denied')
  }
  const account=(await tx.get(shop.collection('portableBackupAccounts').doc(destination.accountKey))).data()
  // Separate authorization record: a configured live account never silently
  // grants backup access. No credential or provider subject leaves this gate.
  if(account?.schemaVersion!==VERSION||account.projectId!==source.projectId||account.shopId!==source.shopId||
    account.purpose!=='backup'||account.enabled!==true||account.provider!==destination.provider||
    account.folderKey!==destination.folderKey||!positive(account.authorizationRevision))fail('denied')
  if(options.expectedBackupAccountRevision!==undefined&&account.authorizationRevision!==options.expectedBackupAccountRevision)fail('session-changed')
  return {shop,accountRevision:account.authorizationRevision}
}

function markerMatches(data,marker) {
  return same(marker.source,data.source)&&same(marker.destination,data.destination)&&
    marker.captureId===data.capture.captureId&&marker.planDigest===data.planDigest
}

function checkCapture(data,plan,uid,expected,limits) {
  if(!data||data.schemaVersion!==VERSION||!same(data.source,plan.source)||
    !same(data.destination,plan.destination)||!same(data.capture,plan.capture)||
    data.planDigest!==plan.planDigest||data.expectedPins!==expected||
    !['pending','complete'].includes(data.state)||
    (data.state==='pending'&&data.actorUid!==uid))fail('backup-identity-reuse')
  if(!Number.isSafeInteger(data.verifiedPins)||data.verifiedPins<0||data.verifiedPins>expected)fail('backup-verification-failed')
  if(data.state==='complete'){
    if(data.verifiedPins!==expected||!markerMatches(data,validatePortableBackupMarker(data.marker,limits)))fail('backup-verification-failed')
  }else if(data.marker!==undefined)fail('backup-verification-failed')
  return data
}

function status(data) {
  return {status:data.state,verifiedPins:data.verifiedPins,totalPins:data.expectedPins}
}

async function captureState(tx,options,plan,uid,expected,limits,accountRevision) {
  const selected=await gate(tx,options,plan,uid,'backup')
  if(accountRevision!==undefined&&selected.accountRevision!==accountRevision)fail('session-changed')
  const captureRef=selected.shop.collection('portableBackupCaptures').doc(plan.capture.captureId)
  const snapshot=await tx.get(captureRef)
  if(!snapshot.exists)fail('backup-incomplete')
  return {...selected,captureRef,capture:checkCapture(snapshot.data(),plan,uid,expected,limits)}
}

/** Immutable small capture reservation. The potentially large plan/manifest
 * stays outside the Firestore document; pins are separate create-only records.
 */
export async function reservePortableBackup(options,value,limits) {
  const plan=validatePortableBackupPlan(value,limits),expected=requiredBackupObjects(plan,limits).length
  const uid=await actor(options)
  return options.db.runTransaction(async tx=>{
    const {shop}=await gate(tx,options,plan,uid,'backup')
    const captureRef=shop.collection('portableBackupCaptures').doc(plan.capture.captureId)
    const existing=await tx.get(captureRef)
    if(existing.exists)return status(checkCapture(existing.data(),plan,uid,expected,limits))
    const capture={schemaVersion:VERSION,state:'pending',source:plan.source,capture:plan.capture,
      destination:plan.destination,planDigest:plan.planDigest,actorUid:uid,expectedPins:expected,verifiedPins:0,
      createdAt:time(options)}
    tx.create(captureRef,capture)
    return status(capture)
  })
}

function checkedObject(plan,object,data) {
  const location=data?.location
  if(data?.schemaVersion!==VERSION||data.objectId!==object.objectId||
    !same(data.backupScope,scopeFor(plan))||data.kind!==object.kind||!same(data.reference,object.reference)||
    !location||!same({provider:location.provider,accountKey:location.accountKey,folderKey:location.folderKey},plan.destination)||
    !token(location.objectKey)||Object.keys(location).length!==4||!positive(data.locationRevision))fail('backup-verification-failed')
  return {kind:object.kind,reference:object.reference,location:{
    provider:location.provider,accountKey:location.accountKey,folderKey:location.folderKey,objectKey:location.objectKey},
    locationRevision:data.locationRevision}
}

function objectRefs(shop,object) {
  return {objectRef:shop.collection('portableBackupObjects').doc(object.objectId),
    pinRef:shop.collection('portableBackupPins').doc(object.pinId)}
}

/** Consult only the explicitly selected backup scope before uploading. A
 * returned locator is previous verified evidence, not proof bytes still exist;
 * registerPortableBackupPin always rereads it before pinning a new capture.
 */
export async function findPortableBackupObject(options,value,request,limits) {
  const plan=validatePortableBackupPlan(value,limits),object=requiredBackupObject(plan,request.kind,request.reference,limits)
  const expected=requiredBackupObjects(plan,limits).length,uid=await actor(options)
  return options.db.runTransaction(async tx=>{
    const selected=await captureState(tx,options,plan,uid,expected,limits)
    const snapshot=await tx.get(objectRefs(selected.shop,object).objectRef)
    return snapshot.exists?checkedObject(plan,object,snapshot.data()):null
  })
}

function checkExistingObject(plan,object,snapshot,candidate) {
  if(snapshot.exists&&!same(checkedObject(plan,object,snapshot.data()),candidate))fail('backup-object-conflict')
  if(!snapshot.exists&&candidate.locationRevision!==1)fail('backup-object-conflict')
}

function checkExistingPin(plan,pinSnapshot,objectSnapshot,object,candidate,limits) {
  if(!pinSnapshot.exists)return null
  if(!objectSnapshot.exists)fail('backup-verification-failed')
  const pin=validatePortableBackupPin(plan,pinSnapshot.data(),limits)
  if(pin.objectId!==object.objectId||!same(pin.location,candidate.location)||
    pin.locationRevision!==candidate.locationRevision)fail('backup-pin-conflict')
  return pin
}

function services(options,plan,uid,expected,accountRevision,limits) {
  if(typeof options.openRead!=='function')fail('denied')
  return {
    authorize:async context=>{
      if(context.operation!=='backup'||context.captureId!==plan.capture.captureId||
        !same(context.source,plan.source)||!same(context.backupScope,scopeFor(plan)))return false
      await stillActor(options,uid)
      await options.db.runTransaction(tx=>captureState(tx,options,plan,uid,expected,limits,accountRevision))
      return true
    },
    openRead:options.openRead,
  }
}

/** Exact provider upload is a separate, trusted immutable put-if-absent
 * adapter operation. This internal writer rereads the candidate outside a
 * retriable transaction, then creates the dedup object + capture pin + count in
 * one authorization-checked CAS. A concurrent alternate candidate may remain
 * on its provider, but cannot overwrite an existing object or pin.
 */
export async function registerPortableBackupPin(options,value,candidate,limits) {
  const plan=validatePortableBackupPlan(value,limits)
  const object=requiredBackupObject(plan,candidate.kind,candidate.reference,limits)
  const expected=requiredBackupObjects(plan,limits).length,uid=await actor(options)
  const accountRevision=await options.db.runTransaction(async tx=>{
    const selected=await captureState(tx,options,plan,uid,expected,limits)
    const {objectRef,pinRef}=objectRefs(selected.shop,object)
    const [objectSnapshot,pinSnapshot]=await tx.getAll(objectRef,pinRef)
    checkExistingObject(plan,object,objectSnapshot,candidate)
    const existing=checkExistingPin(plan,pinSnapshot,objectSnapshot,object,candidate,limits)
    if(selected.capture.state==='complete'&&!existing)fail('backup-verification-failed')
    return selected.accountRevision
  })
  const pin=await verifyPortableBackupPin(plan,candidate,services(options,plan,uid,expected,accountRevision,limits),limits)
  await stillActor(options,uid)
  return options.db.runTransaction(async tx=>{
    const selected=await captureState(tx,options,plan,uid,expected,limits,accountRevision)
    const {objectRef,pinRef}=objectRefs(selected.shop,object)
    const [objectSnapshot,pinSnapshot]=await tx.getAll(objectRef,pinRef)
    const verified={kind:pin.kind,reference:pin.reference,location:pin.location,locationRevision:pin.locationRevision}
    checkExistingObject(plan,object,objectSnapshot,verified)
    const existing=checkExistingPin(plan,pinSnapshot,objectSnapshot,object,verified,limits)
    const accepted=acceptPortableBackupPin(plan,existing,pin,limits)
    if(existing){
      if(selected.capture.verifiedPins<1)fail('backup-verification-failed')
      return accepted
    }
    if(selected.capture.state!=='pending'||selected.capture.verifiedPins>=expected)fail('backup-verification-failed')
    if(!objectSnapshot.exists)tx.create(objectRef,{schemaVersion:VERSION,backupScope:scopeFor(plan),
      objectId:object.objectId,...verified,verifiedAt:time(options)})
    tx.create(pinRef,accepted)
    tx.update(selected.captureRef,{verifiedPins:selected.capture.verifiedPins+1})
    return accepted
  })
}

async function readManifestAndFence(options,plan,limits) {
  const objects=requiredBackupObjects(plan,limits),expected=objects.length,uid=await actor(options)
  const accountRevision=await options.db.runTransaction(async tx=>{
    const selected=await captureState(tx,options,plan,uid,expected,limits)
    if(selected.capture.verifiedPins!==expected)fail('backup-incomplete')
    return selected.accountRevision
  })
  const pins=[]
  for(let i=0;i<objects.length;i+=PIN_BATCH){
    await stillActor(options,uid)
    const group=objects.slice(i,i+PIN_BATCH)
    const batch=await options.db.runTransaction(async tx=>{
      const selected=await captureState(tx,options,plan,uid,expected,limits,accountRevision)
      if(selected.capture.verifiedPins!==expected)fail('backup-incomplete')
      const refs=group.flatMap(object=>{const paths=objectRefs(selected.shop,object);return [paths.pinRef,paths.objectRef]})
      const records=await tx.getAll(...refs)
      return group.map((object,index)=>{
        const pinSnapshot=records[index*2],objectSnapshot=records[index*2+1]
        if(!pinSnapshot.exists||!objectSnapshot.exists)fail('backup-incomplete')
        const registered=checkedObject(plan,object,objectSnapshot.data())
        return checkExistingPin(plan,pinSnapshot,objectSnapshot,object,registered,limits)
      })
    })
    pins.push(...batch)
  }
  return {manifest:buildPortableBackupManifest(plan,pins,limits),accountRevision,uid,expected}
}

/** Trusted provider writer reads this canonical manifest, persists it in the
 * separately authorized backup destination, then asks completePortableBackupCapture
 * to read it back and commit a small marker. No large manifest Firestore doc.
 */
export async function readPortableBackupManifest(options,value,limits) {
  return (await readManifestAndFence(options,validatePortableBackupPlan(value,limits),limits)).manifest
}

/** Durability boundary: all expected pin/object records read in bounded
 * batches, all immutable; manifest provider readback exact. Final transaction
 * rechecks source/account/actor, immutable plan and complete pin count. No
 * writer in this service updates or deletes a pin or a verified object.
 */
export async function completePortableBackupCapture(options,value,receipt,limits) {
  const plan=validatePortableBackupPlan(value,limits)
  const {manifest,accountRevision,uid,expected}=await readManifestAndFence(options,plan,limits)
  const marker=await verifyPortableBackupCompletion(manifest,receipt,
    services(options,plan,uid,expected,accountRevision,limits),limits)
  await stillActor(options,uid)
  return options.db.runTransaction(async tx=>{
    const selected=await captureState(tx,options,plan,uid,expected,limits,accountRevision)
    if(selected.capture.verifiedPins!==expected)fail('backup-incomplete')
    if(selected.capture.state==='complete'){
      if(!same(selected.capture.marker,marker))fail('backup-completion-conflict')
      return validatePortableBackupMarker(selected.capture.marker,limits)
    }
    tx.update(selected.captureRef,{state:'complete',marker,completedAt:time(options)})
    // Immutable redacted restore history, independent of historical live epoch.
    tx.create(selected.shop.collection('portableBackupAccounts').doc(plan.destination.accountKey).collection('completedCaptures').doc(plan.capture.captureId),{
      source:plan.source,capture:plan.capture,snapshot:plan.snapshot,dependencyCount:expected-1,planDigest:plan.planDigest})
    return marker
  })
}

async function restoreState(tx,options,selection,uid,limits,accountRevision) {
  const selected=await gate(tx,options,selection,uid,'restore')
  if(accountRevision!==undefined&&selected.accountRevision!==accountRevision)fail('session-changed')
  const data=(await tx.get(selected.shop.collection('portableBackupCaptures').doc(selection.captureId))).data()
  if(!data||data.schemaVersion!==VERSION||!same(data.source,selection.source)||
    !same(data.destination,selection.destination)||data.capture?.captureId!==selection.captureId)fail('backup-selection-mismatch')
  if(data.state!=='complete')fail('backup-incomplete')
  if(!positive(data.expectedPins)||data.verifiedPins!==data.expectedPins)fail('backup-verification-failed')
  const marker=validatePortableBackupMarker(data.marker,limits)
  if(!markerMatches(data,marker))fail('backup-verification-failed')
  return {marker,accountRevision:selected.accountRevision,shop:selected.shop}
}

/** Trusted restore orchestrator only. A completed provider manifest marker is
 * independent of the now-active live epoch, and requires current Admin +
 * separate backup consent. Never expose private handles to an external client.
 */
export async function loadPortableRestoreMarker(options,value,limits) {
  const selection=normalizePortableRestoreSelection(value),uid=await actor(options)
  return (await options.db.runTransaction(tx=>restoreState(tx,options,selection,uid,limits))).marker
}

/** Read the trusted durable marker and run isolated verification with a
 * refreshed current-Admin, backup-account and marker fence before/after all
 * provider reads. The staging writer must be isolated. Android must still
 * reconstruct the existing v3 archive and run full validation before activation.
 */
export async function prepareStoredPortableRestore(options,value,staging,limits) {
  if(typeof options.openRead!=='function')fail('denied')
  const selection=normalizePortableRestoreSelection(value),uid=await actor(options)
  const {marker,accountRevision}=await options.db.runTransaction(tx=>restoreState(tx,options,selection,uid,limits))
  return preparePortableRestore(marker,selection,{
    authorize:async context=>{
      if(context.operation!=='restore'||context.captureId!==selection.captureId||
        !same(context.source,selection.source)||!same(context.backupScope,scopeFor(selection)))return false
      await stillActor(options,uid)
      const current=await options.db.runTransaction(tx=>restoreState(tx,options,selection,uid,limits,accountRevision))
      return same(current.marker,marker)
    },
    openRead:options.openRead,staging,
  },limits)
}


// Provider IDs are reserved before any write and never replaced after an
// uncertain response. An unreferenced or corrupt object is retained for
// explicit investigation, never silently overwritten or automatically deleted.
async function reservedUpload(options,plan,descriptor,uid,expected,limits,accountRevision) {
  const adapter=options.adapter
  if(typeof adapter?.allocateObjectKey!=='function'||typeof adapter?.putIfAbsent!=='function'||typeof adapter?.openRead!=='function')fail('denied')
  const identity={schemaVersion:VERSION,backupScope:scopeFor(plan),kind:descriptor.kind,reference:descriptor.reference}
  const reservationId=descriptor.objectId??digest(['portable-backup-manifest-v1',plan.planDigest])
  async function read(tx,proposed) {
    const selected=await captureState(tx,options,plan,uid,expected,limits,accountRevision)
    const ref=selected.shop.collection('portableBackupUploads').doc(reservationId)
    const prior=(await tx.get(ref)).data()
    if(prior){
      const {objectKey,...stored}=prior
      if(!same(stored,identity)||!token(objectKey))fail('backup-object-conflict')
      return objectKey
    }
    if(selected.capture.state==='complete')fail('backup-verification-failed')
    if(proposed){tx.create(ref,{...identity,objectKey:proposed});return proposed}
    return null
  }
  const previous=await options.db.runTransaction(tx=>read(tx))
  if(previous)return previous
  await stillActor(options,uid)
  const proposed=await adapter.allocateObjectKey({backupScope:scopeFor(plan),kind:descriptor.kind,reference:descriptor.reference})
  if(!token(proposed))fail('backup-verification-failed')
  await stillActor(options,uid)
  return options.db.runTransaction(tx=>read(tx,proposed))
}

// Source is a trusted immutable staged object and may be opened repeatedly.
// Validate before provider creation, and during upload too. Never materialize
// a large object into a single buffer. Whole-object retry, not byte-offset
// continuation; completed objects remain reusable after interruption.
async function* verifiedSource(open,ref) {
  const stream=await open(),hash=createHash('sha256');let size=0
  if(!stream||(!stream[Symbol.iterator]&&!stream[Symbol.asyncIterator]))fail('backup-verification-failed')
  for await(const chunk of stream){
    if(!(chunk instanceof Uint8Array)||chunk.byteLength<1||chunk.byteLength>PORTABLE_CHUNK_MAX_BYTES||chunk.byteLength>ref.sizeBytes-size)fail('backup-verification-failed')
    const bytes=Buffer.from(chunk);size+=bytes.length;hash.update(bytes);yield bytes
  }
  if(size!==ref.sizeBytes||hash.digest('hex')!==ref.sha256)fail('backup-verification-failed')
}
async function uploadFence(options,plan,uid,expected,limits,accountRevision) {
  await stillActor(options,uid)
  await options.db.runTransaction(tx=>captureState(tx,options,plan,uid,expected,limits,accountRevision))
}
async function putReserved(options,plan,descriptor,open,uid,expected,limits,accountRevision){
  if(typeof open!=='function')fail('invalid-portable-backup')
  // Preflight the immutable producer before allocating/uploading a provider ID.
  for await(const unused of verifiedSource(open,descriptor.reference)){}
  await uploadFence(options,plan,uid,expected,limits,accountRevision)
  const objectKey=await reservedUpload(options,plan,descriptor,uid,expected,limits,accountRevision)
  const location={...plan.destination,objectKey}
  await uploadFence(options,plan,uid,expected,limits,accountRevision)
  await options.adapter.putIfAbsent({backupScope:scopeFor(plan),kind:descriptor.kind,reference:descriptor.reference,
    location,openSource:()=>verifiedSource(open,descriptor.reference)})
  await uploadFence(options,plan,uid,expected,limits,accountRevision)
  return {location,locationRevision:1}
}

/** Trusted bounded producer API, NOT a client-callable large payload. An
 * independently authorized account adapter is resolved by trusted callers.
 * A verified registry hit always gets fresh readback, but needs no source upload.
 */
export async function uploadPortableBackupObject(options,value,request,openSource,limits){
  const plan=validatePortableBackupPlan(value,limits),descriptor=requiredBackupObject(plan,request.kind,request.reference,limits)
  const uid=await actor(options),expected=requiredBackupObjects(plan,limits).length
  if(typeof options.adapter?.openRead!=='function')fail('denied')
  const {accountRevision}=await options.db.runTransaction(tx=>captureState(tx,options,plan,uid,expected,limits))
  const fenced={...options,openRead:context=>options.adapter.openRead(context),expectedBackupAccountRevision:accountRevision}
  const existing=await findPortableBackupObject(fenced,plan,request,limits)
  const candidate=existing??{kind:descriptor.kind,reference:descriptor.reference,
    ...await putReserved(fenced,plan,descriptor,openSource,uid,expected,limits,accountRevision)}
  return registerPortableBackupPin(fenced,plan,candidate,limits)
}

/** Server constructs canonical manifest, never accepts caller-supplied manifest
 * bytes. Resume using the same generated ID and then re-read exact bytes before
 * the existing transaction marks the capture complete.
 */
export async function uploadPortableBackupManifest(options,value,limits){
  const plan=validatePortableBackupPlan(value,limits)
  if(typeof options.adapter?.openRead!=='function')fail('denied')
  const {manifest,accountRevision,uid,expected}=await readManifestAndFence(options,plan,limits)
  const fenced={...options,openRead:context=>options.adapter.openRead(context),expectedBackupAccountRevision:accountRevision}
  const current=await options.db.runTransaction(tx=>captureState(tx,fenced,plan,uid,expected,limits,accountRevision))
  if(current.capture.state==='complete'){
    const {location,locationRevision}=current.capture.marker.manifest
    return completePortableBackupCapture(fenced,plan,{location,locationRevision},limits)
  }
  const bytes=encodePortableBackupManifest(manifest,limits)
  const descriptor={kind:'manifest',reference:{sha256:createHash('sha256').update(bytes).digest('hex'),sizeBytes:bytes.length}}
  async function* open(){for(let offset=0;offset<bytes.length;offset+=PORTABLE_CHUNK_MAX_BYTES)yield bytes.subarray(offset,offset+PORTABLE_CHUNK_MAX_BYTES)}
  const receipt=await putReserved(fenced,plan,descriptor,open,uid,expected,limits,accountRevision)
  return completePortableBackupCapture(fenced,plan,receipt,limits)
}


/** Derive historical selection exclusively from a completed server marker.
 * Client provides opaque account/capture ID only, never a source locator. */
export async function lookupPortableRestoreSelection(options,request,limits){
  if(!token(request.accountKey)||typeof request.captureId!=='string'||!/^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/.test(request.captureId))fail('denied')
  const uid=await actor(options)
  return options.db.runTransaction(async tx=>{
    const shop=options.db.doc('shops/'+options.config.shopId),data=(await tx.get(shop.collection('portableBackupCaptures').doc(request.captureId))).data()
    if(!data||data.destination?.accountKey!==request.accountKey)fail('denied')
    const selection=normalizePortableRestoreSelection({source:data.source,captureId:request.captureId,destination:data.destination})
    const state=await restoreState(tx,options,selection,uid,limits);return {selection,marker:state.marker,accountRevision:state.accountRevision}
  })
}
export async function listPortableCompletedCaptures(options,request,limits){
  const {scope,accountKey,afterCaptureId,limit}=request
  if(!scope||Object.keys(scope).length!==2||scope.projectId!==options.config.projectId||scope.shopId!==options.config.shopId||!token(accountKey)||!(afterCaptureId===null||typeof afterCaptureId==='string'&&/^[a-f0-9-]{36}$/.test(afterCaptureId))||!Number.isSafeInteger(limit)||limit<1||limit>50)fail('denied')
  const uid=await actor(options)
  return options.db.runTransaction(async tx=>{
    const shop=options.db.doc('shops/'+scope.shopId),accountRef=shop.collection('portableBackupAccounts').doc(accountKey),account=(await tx.get(accountRef)).data()
    if(!account)fail('denied')
    await gate(tx,options,{source:scope,destination:{provider:account.provider,accountKey,folderKey:account.folderKey}},uid,'restore')
    let query=accountRef.collection('completedCaptures').orderBy(FieldPath.documentId()).limit(limit+1);if(afterCaptureId!==null)query=query.startAfter(afterCaptureId)
    const rows=(await tx.get(query)).docs,selected=rows.slice(0,limit),captures=[]
    for(const row of selected){const data=row.data(),captureId=row.id,state=await restoreState(tx,options,normalizePortableRestoreSelection({source:data.source,captureId,destination:{provider:account.provider,accountKey,folderKey:account.folderKey}}),uid,limits)
      if(data.planDigest!==state.marker.planDigest||data.capture?.captureId!==captureId)fail('backup-verification-failed');captures.push({source:data.source,capture:data.capture,snapshot:data.snapshot,dependencyCount:data.dependencyCount,planDigest:data.planDigest})}
    return {captures,nextCaptureId:rows.length>limit?selected.at(-1).id:null}
  })
}
function restoreServices(options,selection,uid,state,limits,staging){
  return {authorize:async context=>{
    if(context.operation!=='restore'||context.captureId!==selection.captureId||!same(context.source,selection.source)||!same(context.backupScope,scopeFor(selection)))return false
    await stillActor(options,uid);const current=await options.db.runTransaction(tx=>restoreState(tx,options,selection,uid,limits,state.accountRevision));return same(current.marker,state.marker)
  },openRead:options.openRead,staging}
}
export async function inspectStoredRestoreSnapshot(options,value,staging,limits){
  const selection=normalizePortableRestoreSelection(value),uid=await actor(options),state=await options.db.runTransaction(tx=>restoreState(tx,options,selection,uid,limits))
  return inspectPortableRestoreSnapshot(state.marker,selection,restoreServices(options,selection,uid,state,limits,staging),limits)
}
export async function readStoredRestoreRange(options,value,request,limits){
  const selection=normalizePortableRestoreSelection(value),uid=await actor(options),offset=request.offset
  if(!Number.isSafeInteger(offset)||offset<0||offset%PORTABLE_CHUNK_MAX_BYTES!==0||typeof options.adapter?.readRange!=='function')fail('invalid-portable-backup')
  async function read(tx,revision){
    const state=await restoreState(tx,options,selection,uid,limits,revision),object=restorePinIdentity(state.marker,request.kind,request.reference,limits)
    if(offset>=object.reference.sizeBytes)fail('invalid-portable-backup')
    const {objectRef,pinRef}=objectRefs(state.shop,object),[objectData,pinData]=await tx.getAll(objectRef,pinRef)
    if(!objectData.exists||!pinData.exists)fail('backup-verification-failed')
    const pin=validateRestorePin(state.marker,object,pinData.data(),limits),registered=checkedObject(selection,object,objectData.data())
    if(!same(registered,{kind:pin.kind,reference:pin.reference,location:pin.location,locationRevision:pin.locationRevision}))fail('backup-verification-failed')
    return {pin,marker:state.marker,revision:state.accountRevision}
  }
  const before=await options.db.runTransaction(tx=>read(tx))
  const bytes=await options.adapter.readRange({backupScope:before.pin.backupScope,kind:before.pin.kind,reference:before.pin.reference,location:before.pin.location,offset})
  if(!(bytes instanceof Uint8Array)||bytes.length!==Math.min(PORTABLE_CHUNK_MAX_BYTES,before.pin.reference.sizeBytes-offset))fail('backup-verification-failed')
  await stillActor(options,uid);const after=await options.db.runTransaction(tx=>read(tx,before.revision));if(!same(before.pin,after.pin)||!same(before.marker,after.marker))fail('session-changed')
  return Buffer.from(bytes)
}
