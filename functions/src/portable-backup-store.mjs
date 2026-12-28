import {digest} from './commit.mjs'
import {authorizeManagedPhoto,verifyManagedPhotoToken} from './managed-photo-auth.mjs'
import {
  validatePortableBackupPlan, requiredBackupObjects, requiredBackupObject, verifyPortableBackupPin,
  validatePortableBackupPin, acceptPortableBackupPin, buildPortableBackupManifest,
  verifyPortableBackupCompletion, validatePortableBackupMarker, normalizePortableRestoreSelection, preparePortableRestore,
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
  return {marker,accountRevision:selected.accountRevision}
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
