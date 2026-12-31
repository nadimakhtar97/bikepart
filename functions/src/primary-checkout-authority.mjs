// Inactive, testable device-proof primitives. Not a callable or a stock writer.
// A valid signature is necessary but never sufficient: the caller must also
// verify Firebase Auth, current authority record, membership and operation
// sequence in the same transaction before applying a mutation.
import { createHash, createPublicKey, randomBytes, randomUUID, verify } from 'node:crypto'
import { uuid, validateRequest } from './validate.mjs'
import { decimal } from './lww.mjs'
import { canonical, digest } from './commit.mjs'
import { processAuthorizedPrimaryCatalog, processAuthorizedPrimaryArrivalCost } from './process-request.mjs'

const hashHex=value=>typeof value==='string' && /^[a-f0-9]{64}$/.test(value)
const identifier=value=>typeof value==='string' && /^[A-Za-z0-9_-]{1,128}$/.test(value)
// Google/Firebase installation actors use ASCII IDs. Keep the signed protocol
// alphabet explicit so JVM and Node serialize the same bytes.
const userId=identifier
const nonnegative=value=>Number.isSafeInteger(value) && value>=0
const positive=value=>Number.isSafeInteger(value) && value>0
function deny(){throw new Error('authority-denied')}
function changed(){throw new Error('authority-session-changed')}
function exactShape(value,keys){
  return value!==null && typeof value==='object' && !Array.isArray(value) &&
    Object.keys(value).length===keys.length && keys.every(key=>Object.hasOwn(value,key))
}
function decodeCanonical(value,max){
  if(typeof value!=='string'||value.length<1||value.length>max*2||!/^[A-Za-z0-9_-]+$/.test(value))deny()
  const bytes=Buffer.from(value,'base64url')
  if(bytes.length<1||bytes.length>max||bytes.toString('base64url')!==value)deny()
  return bytes
}
function validScope(scope){
  return exactShape(scope,['projectId','shopId','datasetId','liveEpoch','checkoutFence']) &&
    identifier(scope.projectId) && identifier(scope.shopId) && uuid(scope.datasetId) && uuid(scope.liveEpoch) &&
    nonnegative(scope.checkoutFence)
}

/** SHA-256 fingerprint of the canonical P-256 SPKI public key, not a UID
 * or client-provided installation ID. The matching private key stays on the device.
 */
export function readDeviceKey(encoded){
  const bytes=decodeCanonical(encoded,256)
  let publicKey
  try{publicKey=createPublicKey({key:bytes,format:'der',type:'spki'})}catch{deny()}
  if(publicKey.asymmetricKeyType!=='ec'||publicKey.asymmetricKeyDetails?.namedCurve!=='prime256v1'||
    !publicKey.export({type:'spki',format:'der'}).equals(bytes))deny()
  return {installationId:createHash('sha256').update(bytes).digest('hex'),publicKey}
}

/** Fixed field order and domain separation permit Kotlin/JCA interoperability.
 * Sign these exact UTF-8 bytes using SHA256withECDSA, DER signature, base64url.
 * The payload digest must be computed from the actual validated immutable payload.
 */
export function authorityProofBytes(envelope){
  if(!exactShape(envelope,['purpose','scope','authorityEpoch','installationId','actorUid','operationId','sequence','payloadSha256'])||
    envelope.purpose!=='publish-stock'||!validScope(envelope.scope)||!positive(envelope.authorityEpoch)||
    !hashHex(envelope.installationId)||!userId(envelope.actorUid)||!uuid(envelope.operationId)||
    !positive(envelope.sequence)||!hashHex(envelope.payloadSha256))deny()
  const s=envelope.scope
  return Buffer.from(JSON.stringify(['bikepart-primary-stock-proof-v1',envelope.purpose,s.projectId,s.shopId,
    s.datasetId,s.liveEpoch,s.checkoutFence,envelope.authorityEpoch,envelope.installationId,envelope.actorUid,
    envelope.operationId,envelope.sequence,envelope.payloadSha256]),'utf8')
}

export function verifyAuthorityProof(encodedKey,envelope,encodedSignature){
  try{
    const {installationId,publicKey}=readDeviceKey(encodedKey)
    if(envelope.installationId!==installationId)return false
    const signature=decodeCanonical(encodedSignature,72)
    return verify('sha256',authorityProofBytes(envelope),{key:publicKey,dsaEncoding:'der'},signature)
  }catch{return false}
}

/** Scope is checked against trusted config and an authoritative live marker,
 * not a client snapshot. The checkoutFence is fetched in the current transaction.
 */
export function requireAuthorityScope(config,live,scope){
  if(!validScope(scope)||scope.projectId!==config?.projectId||scope.shopId!==config?.shopId)deny()
  const fence=live && Object.hasOwn(live,'checkoutFence')?live.checkoutFence:0
  if(live?.state!=='active'||live.schemaVersion!==2||live.minimumClientProtocol!==2||
    live.datasetId!==scope.datasetId||live.epoch!==scope.liveEpoch||!nonnegative(fence)||fence!==scope.checkoutFence)changed()
}

/** Same role semantics as current FirebaseShopAccess and Firestore rules.
 * This checks user permission only; device identity is separately checked.
 */
function requireActiveMember(member){
  if(member?.active!==true||!['admin','owner','staff'].includes(member.role)||!Array.isArray(member.permissions))deny()
}
export function requireCheckoutMember(member){
  requireActiveMember(member)
  if(member.role==='staff'&&!member.permissions.includes('checkout'))deny()
}

// Registering a key is not a checkout grant. Existing stock-only staff
// need their own proof to submit stock commands without gaining sales access.
function requireEnrollmentMember(member){
  requireActiveMember(member)
  if(member.role==='staff'&&!member.permissions.some(p=>['checkout','editProducts','receiveStock','correctStock'].includes(p)))deny()
}

/**
 * Precondition for a new ordered publication; no writes are performed here.
 * authenticatedUid comes only from verified Firebase authentication. The caller
 * must validate the actual payload, verify the original requesting cashier and
 * operation-specific permissions, then atomically publish receipt/stock and
 * advance lastConfirmedSequence in this SAME transaction. The epoch prevents
 * stale authority from publishing after retirement/replacement.
 *
 * A previously published operation needs immutable receipt lookup by its
 * original ID; this gate deliberately does not permit replaying its deduction.
 */
async function readAuthorizedPrimaryPublication(tx,db,config,{authenticatedUid,envelope,payloadBytes,signature}){
  // Shape validation also ensures safe paths and safe integer sequence.
  authorityProofBytes(envelope)
  if(!userId(authenticatedUid)||authenticatedUid!==envelope.actorUid||
    !Buffer.isBuffer(payloadBytes)||payloadBytes.length===0||
    createHash('sha256').update(payloadBytes).digest('hex')!==envelope.payloadSha256)deny()
  const {scope}=envelope
  if(scope.projectId!==config?.projectId||scope.shopId!==config?.shopId)deny()
  const shop=db.doc('shops/'+scope.shopId)
  const authorityRef=shop.collection('checkoutAuthority').doc('current')
  const [live,member,record]=await tx.getAll(shop.collection('sync').doc('live'),
    shop.collection('members').doc(authenticatedUid),authorityRef)
  const authority=record.data()
  requireAuthorityScope(config,live.data(),scope)
  requireActiveMember(member.data())
  if(!['active','draining'].includes(authority?.state)||authority.schemaVersion!==1||
    authority.datasetId!==scope.datasetId||authority.liveEpoch!==scope.liveEpoch||
    authority.authorityEpoch!==envelope.authorityEpoch||
    authority.primaryInstallationId!==envelope.installationId||
    !nonnegative(authority.lastConfirmedSequence))changed()
  if(!verifyAuthorityProof(authority.publicKeySpki,envelope,signature))deny()
  return {authorityRef,authority,shop,member:member.data()}
}
export async function authorizePrimaryPublication(tx,db,config,proof){
  const result=await readAuthorizedPrimaryPublication(tx,db,config,proof)
  requireCheckoutMember(result.member)
  if(proof.envelope.sequence!==result.authority.lastConfirmedSequence+1)changed()
  return result
}

const ENROLLMENT_TTL_MILLIS=5*60*1000
function time(options){
  const now=(options.now??Date.now)()
  if(!nonnegative(now)||!Number.isSafeInteger(now+ENROLLMENT_TTL_MILLIS))deny()
  return now
}
async function verifiedUid(options){
  const {config,auth,idToken}=options
  if(!identifier(config?.projectId)||!identifier(config?.shopId)||
    auth?.app?.options?.projectId!==config.projectId||
    typeof idToken!=='string'||idToken.length<1||idToken.length>8192)deny()
  let decoded
  try{decoded=await auth.verifyIdToken(idToken,true)}catch{deny()}
  if(decoded?.aud!==config.projectId||!userId(decoded.uid)||
    (options.expectedAuthenticatedUid!==undefined && decoded.uid!==options.expectedAuthenticatedUid))deny()
  return decoded.uid
}
function shopFor(options,scope){
  if(!validScope(scope)||scope.projectId!==options.config?.projectId||scope.shopId!==options.config?.shopId)deny()
  return options.db.doc('shops/'+scope.shopId)
}

/** Canonical, one-time challenge bytes. The public key hash (installation ID)
 * commits to the exact canonical P-256 SPKI, so possession cannot be proven by
 * copying a public phone code or using another installation under the same UID.
 */
export function enrollmentProofBytes(challenge){
  if(!exactShape(challenge,['challengeId','scope','actorUid','installationId','nonce','expiresAt'])||
    !uuid(challenge.challengeId)||!validScope(challenge.scope)||!userId(challenge.actorUid)||
    !hashHex(challenge.installationId)||!hashHex(challenge.nonce)||!nonnegative(challenge.expiresAt))deny()
  const s=challenge.scope
  return Buffer.from(JSON.stringify(['bikepart-primary-enrollment-v1',challenge.challengeId,
    s.projectId,s.shopId,s.datasetId,s.liveEpoch,s.checkoutFence,challenge.actorUid,
    challenge.installationId,challenge.nonce,challenge.expiresAt]),'utf8')
}

export async function beginPrimaryEnrollment(options,request){
  if(!exactShape(request,['scope','publicKeySpki']))deny()
  const uid=await verifiedUid(options),shop=shopFor(options,request.scope)
  const {installationId}=readDeviceKey(request.publicKeySpki)
  const challenge={challengeId:randomUUID(),scope:{...request.scope},actorUid:uid,installationId,
    nonce:randomBytes(32).toString('hex'),expiresAt:time(options)+ENROLLMENT_TTL_MILLIS}
  return options.db.runTransaction(async tx=>{
    const [live,member]=await tx.getAll(shop.collection('sync').doc('live'),shop.collection('members').doc(uid))
    requireAuthorityScope(options.config,live.data(),challenge.scope)
    requireEnrollmentMember(member.data())
    tx.create(shop.collection('checkoutEnrollmentChallenges').doc(challenge.challengeId),
      {schemaVersion:1,challenge,publicKeySpki:request.publicKeySpki,state:'pending'})
    return challenge
  })
}

export async function finishPrimaryEnrollment(options,request){
  if(!exactShape(request,['scope','challengeId','signature'])||!uuid(request.challengeId))deny()
  const uid=await verifiedUid(options),shop=shopFor(options,request.scope)
  return options.db.runTransaction(async tx=>{
    const challengeRef=shop.collection('checkoutEnrollmentChallenges').doc(request.challengeId)
    const [live,member,snapshot]=await tx.getAll(shop.collection('sync').doc('live'),
      shop.collection('members').doc(uid),challengeRef)
    const saved=snapshot.data(),challenge=saved?.challenge
    requireAuthorityScope(options.config,live.data(),request.scope)
    requireEnrollmentMember(member.data())
    if(saved?.schemaVersion!==1||!['pending','consumed'].includes(saved.state)||
      challenge?.actorUid!==uid||challenge.challengeId!==request.challengeId||
      challenge.expiresAt<=time(options))deny()
    const verifiedChallenge={...challenge,scope:request.scope}
    if(!enrollmentProofBytes(challenge).equals(enrollmentProofBytes(verifiedChallenge)))changed()
    const {installationId,publicKey}=readDeviceKey(saved.publicKeySpki)
    if(installationId!==challenge.installationId||
      !verify('sha256',enrollmentProofBytes(challenge),
        {key:publicKey,dsaEncoding:'der'},decodeCanonical(request.signature,72)))deny()
    const deviceRef=shop.collection('checkoutInstallations').doc(installationId)
    const existing=(await tx.get(deviceRef)).data()
    const device={schemaVersion:1,installationId,publicKeySpki:saved.publicKeySpki,enrolledUid:uid,
      datasetId:request.scope.datasetId,liveEpoch:request.scope.liveEpoch}
    if(existing && (existing.installationId!==device.installationId||existing.enrolledUid!==uid||
        existing.publicKeySpki!==device.publicKeySpki||existing.datasetId!==device.datasetId||
        existing.liveEpoch!==device.liveEpoch||existing.schemaVersion!==1))changed()
    if(saved.state==='consumed'){
      if(!existing)changed()
      return {installationId}
    }
    if(!existing)tx.create(deviceRef,device)
    tx.update(challengeRef,{state:'consumed'})
    return {installationId}
  })
}

/** Admin chooses the already verified installation under the current dataset.
 * This can prepare a first primary, but never grants active stock authority.
 * Activation, drain and recovery replacement require a verified baseline and
 * separate transaction in later phases; there is no automatic failover.
 */
export async function preparePrimaryAuthority(options,request){
  if(!exactShape(request,['scope','installationId'])||!hashHex(request.installationId))deny()
  const uid=await verifiedUid(options),shop=shopFor(options,request.scope)
  return options.db.runTransaction(tx=>preparePrimaryAuthorityInTransaction(tx,shop,options.config,request,uid))
}

/** Server-only transaction entry point for an already authenticated Admin.
 * Reuse the exact same scope, enrollment, retirement and baseline guards for
 * direct selection and an approval decision in the same transaction. No
 * activation or stock mutation is performed here.
 */
export async function preparePrimaryAuthorityInTransaction(tx,shop,config,request,uid,expectedRequesterUid){
  if(!exactShape(request,['scope','installationId'])||!hashHex(request.installationId)||!userId(uid)||
    !validScope(request.scope)||shop.path!=='shops/'+config?.shopId)deny()
  const authorityRef=shop.collection('checkoutAuthority').doc('current')
  const [live,admin,deviceSnapshot,current]=await tx.getAll(shop.collection('sync').doc('live'),
    shop.collection('members').doc(uid),shop.collection('checkoutInstallations').doc(request.installationId),authorityRef)
  requireAuthorityScope(config,live.data(),request.scope)
  if(admin.data()?.active!==true||admin.data().role!=='admin')deny()
  const device=deviceSnapshot.data()
  if(device?.schemaVersion!==1||device.installationId!==request.installationId||
    device.datasetId!==request.scope.datasetId||device.liveEpoch!==request.scope.liveEpoch||
    !userId(device.enrolledUid)||(expectedRequesterUid!==undefined&&device.enrolledUid!==expectedRequesterUid)||
    readDeviceKey(device.publicKeySpki).installationId!==device.installationId)deny()
  requireCheckoutMember((await tx.get(shop.collection('members').doc(device.enrolledUid))).data())
  const scope=request.scope,prior=current.data()
  let authorityEpoch=1,lastConfirmedSequence=0
  if(prior){
    if(prior.state==='preparing'){
      requirePreparedAuthority(prior,scope)
      if(prior.primaryInstallationId!==device.installationId||prior.publicKeySpki!==device.publicKeySpki)changed()
      await requirePreparedBaseline(tx,shop,scope,prior)
      return prior
    }
    requireDrainAuthority(prior,scope,prior.authorityEpoch,prior.primaryInstallationId)
    if(prior.state!=='retired'||prior.primaryInstallationId===device.installationId||!positive(prior.authorityEpoch+1))changed()
    const transition=(await tx.get(shop.collection('checkoutAuthorityTransitions').doc(String(prior.authorityEpoch)))).data()
    requireDrainTransition(transition,prior,scope,'retired')
    authorityEpoch=prior.authorityEpoch+1;lastConfirmedSequence=prior.lastConfirmedSequence
  }else await requireEmptyStockBaseline(tx,shop,scope)
  const next={schemaVersion:1,state:'preparing',datasetId:scope.datasetId,liveEpoch:scope.liveEpoch,
    authorityEpoch,primaryInstallationId:device.installationId,publicKeySpki:device.publicKeySpki,lastConfirmedSequence}
  if(prior)tx.set(authorityRef,next);else tx.create(authorityRef,next)
  writeCheckoutWake(tx,shop,request.scope,next.authorityEpoch)
  return next
}

/** Single server-owned non-PII wake hint. Tokens may coalesce; clients must
 * fetch verified status, queue and stock pages instead of trusting a hint.
 * Write only when the authoritative mutation commits, never on idempotent reads. */
function writeCheckoutWake(tx,shop,scope,epoch){
  tx.set(shop.collection('primaryCheckoutSignals').doc('current'),{schemaVersion:1,
    datasetId:scope.datasetId,liveEpoch:scope.liveEpoch,checkoutFence:scope.checkoutFence,
    authorityEpoch:epoch,token:randomUUID()})
}

/** Minimal status projection; never disclose key material, challenge, enrolled
 * actor, full authority record or private stock operations to other phones. */
export function primaryAuthorityStatus(record){
  if(record===undefined)return {state:'unconfigured',primaryInstallationId:null,authorityEpoch:null,lastConfirmedSequence:null}
  if(record?.schemaVersion!==1||!['preparing','active','draining','retired','recovery-required'].includes(record.state)||
    !hashHex(record.primaryInstallationId)||!positive(record.authorityEpoch)||!nonnegative(record.lastConfirmedSequence))changed()
  return {state:record.state,primaryInstallationId:record.primaryInstallationId,
    authorityEpoch:record.authorityEpoch,lastConfirmedSequence:record.lastConfirmedSequence}
}
export async function readPrimaryAuthorityStatus(options,request){
  if(!exactShape(request,['scope']))deny()
  const uid=await verifiedUid(options),shop=shopFor(options,request.scope)
  return options.db.runTransaction(async tx=>{
    const [live,member,snapshot]=await tx.getAll(shop.collection('sync').doc('live'),
      shop.collection('members').doc(uid),shop.collection('checkoutAuthority').doc('current'))
    requireAuthorityScope(options.config,live.data(),request.scope)
    if(member.data()?.active!==true||!['admin','owner','staff'].includes(member.data()?.role))deny()
    const record=snapshot.data()
    if(record && (record.datasetId!==request.scope.datasetId||record.liveEpoch!==request.scope.liveEpoch))changed()
    return primaryAuthorityStatus(record)
  })
}


/** Admin freezes admission for the current installation, but cannot replace it
 * yet. Already committed old-phone operations and admitted requests must drain. */
export async function requestPrimaryDrain(options,request){
  if(!exactShape(request,['scope','authorityEpoch','installationId'])||!positive(request.authorityEpoch)||!hashHex(request.installationId))deny()
  const uid=await verifiedUid(options),scope=request.scope,shop=shopFor(options,scope)
  return options.db.runTransaction(async tx=>{
    const prepared=await preparePrimaryDrainInTransaction(tx,shop,options.config,request,uid,()=>time(options))
    prepared.commit()
    return prepared.result
  })
}

/** Shared direct/approval drain preflight. Read every guard before buffering
 * writes; an approval effect may catch only preflight domain errors, then
 * atomically commit its own terminal record together with this transition.
 * No nested transaction, no seal, no selection or stock mutation. */
export async function preparePrimaryDrainInTransaction(tx,shop,config,request,uid,now){
  if(!exactShape(request,['scope','authorityEpoch','installationId'])||!positive(request.authorityEpoch)||!hashHex(request.installationId)||!userId(uid))deny()
  const {scope}=request,ref=shop.collection('checkoutAuthority').doc('current'),transitionRef=shop.collection('checkoutAuthorityTransitions').doc(String(request.authorityEpoch))
  const [live,admin,snap,transitionSnap]=await tx.getAll(shop.collection('sync').doc('live'),shop.collection('members').doc(uid),ref,transitionRef)
  requireAuthorityScope(config,live.data(),scope)
  if(admin.data()?.active!==true||admin.data().role!=='admin')deny()
  const record=snap.data(),transition=transitionSnap.data()
  requireDrainAuthority(record,scope,request.authorityEpoch,request.installationId)
  if(record.state==='draining'){
    requireDrainTransition(transition,record,scope,'draining')
    return {result:primaryAuthorityStatus(record),replayed:true,commit:()=>{}}
  }
  if(record.state!=='active'||transitionSnap.exists)changed()
  const requestedAt=now()
  if(!nonnegative(requestedAt)||!Number.isSafeInteger(requestedAt+ENROLLMENT_TTL_MILLIS))deny()
  const next={schemaVersion:1,mode:'normal',state:'draining',datasetId:scope.datasetId,liveEpoch:scope.liveEpoch,
    checkoutFence:scope.checkoutFence,authorityEpoch:record.authorityEpoch,installationId:record.primaryInstallationId,
    drainId:randomUUID(),requestedBy:uid,requestedAt}
  const result=primaryAuthorityStatus({...record,state:'draining'})
  let committed=false
  return {result,replayed:false,commit:()=>{
    if(committed)changed()
    committed=true
    tx.create(transitionRef,next)
    tx.update(ref,{state:'draining'})
    writeCheckoutWake(tx,shop,scope,record.authorityEpoch)
  }}
}
function requireDrainAuthority(record,scope,epoch,installation){
  if(record?.schemaVersion!==1||!['active','draining','retired'].includes(record.state)||record.datasetId!==scope.datasetId||
    record.liveEpoch!==scope.liveEpoch||record.authorityEpoch!==epoch||record.primaryInstallationId!==installation||
    !nonnegative(record.lastConfirmedSequence)||readDeviceKey(record.publicKeySpki).installationId!==installation)changed()
}
function requireDrainTransition(transition,record,scope,state){
  const lost=state==='retired'&&transition?.mode==='lost'
  if(transition?.schemaVersion!==1||(transition.mode!=='normal'&&!lost)||transition.state!==state||transition.datasetId!==scope.datasetId||
    transition.liveEpoch!==scope.liveEpoch||transition.checkoutFence!==scope.checkoutFence||
    transition.authorityEpoch!==record.authorityEpoch||transition.installationId!==record.primaryInstallationId||
    !uuid(transition.drainId)||!userId(transition.requestedBy)||!nonnegative(transition.requestedAt))changed()
  if(state==='retired'&&(!userId(transition.sealedBy)||!nonnegative(transition.sealedAt)||
    transition.sealedSequence!==record.lastConfirmedSequence))changed()
  if(lost&&(transition.physicalRetirementAcknowledged!==true||transition.unsyncedSalesAcknowledged!==true||
    transition.recoveryVerified!==true||transition.recoveryId!==transition.drainId||transition.scanPhase!=='complete'||
    transition.verifiedSequence!==record.lastConfirmedSequence||!nonnegative(transition.countedProducts)||
    transition.verifiedStock!==transition.countedProducts||transition.verifiedCatalog!==transition.countedProducts))changed()
}
async function requireDrainedQueues(tx,shop,epoch){
  const [sales,stock]=await Promise.all([
    tx.get(shop.collection('primaryCheckoutQueue').doc(String(epoch)).collection('requests').limit(1)),
    tx.get(shop.collection('primaryStockQueue').doc(String(epoch)).collection('requests').limit(1)),
  ])
  if(!sales.empty||!stock.empty)throw new Error('authority-drain-pending')
}
export function sealProofBytes(challenge){
  if(!exactShape(challenge,['scope','drainId','actorUid','installationId','authorityEpoch','lastConfirmedSequence'])||
    !validScope(challenge.scope)||!uuid(challenge.drainId)||!userId(challenge.actorUid)||!hashHex(challenge.installationId)||
    !positive(challenge.authorityEpoch)||!nonnegative(challenge.lastConfirmedSequence))deny()
  const s=challenge.scope
  return Buffer.from(JSON.stringify(['bikepart-primary-seal-v1',s.projectId,s.shopId,s.datasetId,s.liveEpoch,s.checkoutFence,
    challenge.drainId,challenge.actorUid,challenge.installationId,challenge.authorityEpoch,challenge.lastConfirmedSequence]),'utf8')
}
/** The selected primary signs this only AFTER persisting its local irreversible
 * seal and proving the exact server sequence matches all local committed work. */
export async function beginPrimarySeal(options,request){
  if(!exactShape(request,['scope']))deny()
  const uid=await verifiedUid(options),scope=request.scope,shop=shopFor(options,scope)
  return options.db.runTransaction(async tx=>{
    const [live,member,snap]=await tx.getAll(shop.collection('sync').doc('live'),shop.collection('members').doc(uid),shop.collection('checkoutAuthority').doc('current'))
    requireAuthorityScope(options.config,live.data(),scope);requireCheckoutMember(member.data())
    const record=snap.data()
    requireDrainAuthority(record,scope,record?.authorityEpoch,record?.primaryInstallationId)
    if(!['draining','retired'].includes(record.state))changed()
    const transition=(await tx.get(shop.collection('checkoutAuthorityTransitions').doc(String(record.authorityEpoch)))).data()
    requireDrainTransition(transition,record,scope,record.state)
    await requireDrainedQueues(tx,shop,record.authorityEpoch)
    return {scope:{...scope},drainId:transition.drainId,actorUid:uid,installationId:record.primaryInstallationId,
      authorityEpoch:record.authorityEpoch,lastConfirmedSequence:record.lastConfirmedSequence}
  })
}
export async function finishPrimarySeal(options,request){
  if(!exactShape(request,['scope','challenge','signature']))deny()
  const uid=await verifiedUid(options),scope=request.scope,shop=shopFor(options,scope),challenge=request.challenge
  const bytes=sealProofBytes(challenge)
  if(uid!==challenge.actorUid||canonical(scope)!==canonical(challenge.scope))deny()
  return options.db.runTransaction(async tx=>{
    const ref=shop.collection('checkoutAuthority').doc('current'),transitionRef=shop.collection('checkoutAuthorityTransitions').doc(String(challenge.authorityEpoch))
    const [live,member,snap,transitionSnap]=await tx.getAll(shop.collection('sync').doc('live'),shop.collection('members').doc(uid),ref,transitionRef)
    requireAuthorityScope(options.config,live.data(),scope);requireCheckoutMember(member.data())
    const record=snap.data(),transition=transitionSnap.data()
    requireDrainAuthority(record,scope,challenge.authorityEpoch,challenge.installationId)
    if(!['draining','retired'].includes(record.state))changed()
    requireDrainTransition(transition,record,scope,record.state)
    if(challenge.drainId!==transition.drainId||challenge.lastConfirmedSequence!==record.lastConfirmedSequence)changed()
    const key=readDeviceKey(record.publicKeySpki)
    if(!verify('sha256',bytes,{key:key.publicKey,dsaEncoding:'der'},decodeCanonical(request.signature,72)))deny()
    await requireDrainedQueues(tx,shop,record.authorityEpoch)
    if(record.state==='retired')return primaryAuthorityStatus(record)
    tx.update(ref,{state:'retired'})
    tx.update(transitionRef,{state:'retired',sealedBy:uid,sealedAt:time(options),sealedSequence:record.lastConfirmedSequence})
    writeCheckoutWake(tx,shop,scope,record.authorityEpoch)
    return primaryAuthorityStatus({...record,state:'retired'})
  })
}

/** Explicit business recovery. No server can remotely stop an offline phone;
 * the Admin must acknowledge physical retirement and unknown unsynced sales. */
export async function declarePrimaryLost(options,request){
  if(!exactShape(request,['scope','authorityEpoch','installationId','physicalRetirementAcknowledged','unsyncedSalesAcknowledged'])||
    !positive(request.authorityEpoch)||!hashHex(request.installationId)||request.physicalRetirementAcknowledged!==true||request.unsyncedSalesAcknowledged!==true)deny()
  const uid=await verifiedUid(options),scope=request.scope,shop=shopFor(options,scope)
  return options.db.runTransaction(async tx=>{
    const ref=shop.collection('checkoutAuthority').doc('current'),transitionRef=shop.collection('checkoutAuthorityTransitions').doc(String(request.authorityEpoch))
    const [live,admin,snap,transitionSnap]=await tx.getAll(shop.collection('sync').doc('live'),shop.collection('members').doc(uid),ref,transitionRef)
    requireAuthorityScope(options.config,live.data(),scope);requireRecoveryAdmin(admin.data())
    const record=snap.data(),prior=transitionSnap.data()
    if(record?.schemaVersion!==1||record.datasetId!==scope.datasetId||record.liveEpoch!==scope.liveEpoch||
      record.authorityEpoch!==request.authorityEpoch||record.primaryInstallationId!==request.installationId||!nonnegative(record.lastConfirmedSequence))changed()
    if(record.state==='recovery-required'){
      requireLostTransition(record,prior,scope,request.authorityEpoch,prior?.recoveryId,['counting','verifying'])
      return lostStatus(record,prior)
    }
    requireDrainAuthority(record,scope,request.authorityEpoch,request.installationId)
    if(record.state==='draining')requireDrainTransition(prior,record,scope,'draining')
    else if(record.state!=='active'||transitionSnap.exists)changed()
    const recoveryId=randomUUID(),next={schemaVersion:1,mode:'lost',state:'counting',datasetId:scope.datasetId,
      liveEpoch:scope.liveEpoch,checkoutFence:scope.checkoutFence,authorityEpoch:record.authorityEpoch,installationId:record.primaryInstallationId,
      recoveryId,drainId:recoveryId,requestedBy:uid,requestedAt:time(options),physicalRetirementAcknowledged:true,
      unsyncedSalesAcknowledged:true,countedProducts:0,resolvedRequests:0,...(prior?{priorDrain:prior}:{})}
    tx.set(transitionRef,next);tx.update(ref,{state:'recovery-required'})
    writeCheckoutWake(tx,shop,scope,record.authorityEpoch)
    return lostStatus({...record,state:'recovery-required'},next)
  })
}
function requireRecoveryAdmin(member){if(member?.active!==true||member.role!=='admin')deny()}
function requireLostTransition(record,transition,scope,epoch,recoveryId,states){
  if(record?.schemaVersion!==1||(record.state!=='recovery-required'&&!(record.state==='retired'&&states.includes('retired')&&transition?.state==='retired'))||record.datasetId!==scope.datasetId||record.liveEpoch!==scope.liveEpoch||
    record.authorityEpoch!==epoch||!nonnegative(record.lastConfirmedSequence)||transition?.schemaVersion!==1||transition.mode!=='lost'||
    !states.includes(transition.state)||transition.datasetId!==scope.datasetId||transition.liveEpoch!==scope.liveEpoch||transition.checkoutFence!==scope.checkoutFence||
    transition.authorityEpoch!==epoch||transition.installationId!==record.primaryInstallationId||!uuid(recoveryId)||transition.recoveryId!==recoveryId||
    transition.drainId!==recoveryId||!userId(transition.requestedBy)||!nonnegative(transition.requestedAt)||transition.physicalRetirementAcknowledged!==true||
    transition.unsyncedSalesAcknowledged!==true||!nonnegative(transition.countedProducts)||!nonnegative(transition.resolvedRequests)||
    (record.state==='retired'&&transition.state!=='retired')||(record.state==='recovery-required'&&transition.state==='retired'))changed()
  if(record.state==='retired')requireDrainTransition(transition,record,scope,'retired')
}
function lostStatus(record,transition){
  return {state:transition.state,recoveryId:transition.recoveryId,authorityEpoch:record.authorityEpoch,
    lastConfirmedSequence:record.lastConfirmedSequence,countedProducts:transition.countedProducts,resolvedRequests:transition.resolvedRequests,
    scanPhase:transition.scanPhase??null,verifiedStock:transition.verifiedStock??0,verifiedCatalog:transition.verifiedCatalog??0}
}
function recoveryRequest(request,extras=[],discover=false){
  if(!exactShape(request,['scope','authorityEpoch','recoveryId',...extras])||!validScope(request.scope)||
    !positive(request.authorityEpoch)||(!uuid(request.recoveryId)&&!(discover&&request.recoveryId===null)))deny()
}
async function recoveryContext(tx,options,shop,request,uid,states,discover=false){
  const scope=request.scope,ref=shop.collection('checkoutAuthority').doc('current'),transitionRef=shop.collection('checkoutAuthorityTransitions').doc(String(request.authorityEpoch))
  const [live,member,snap,t]=await tx.getAll(shop.collection('sync').doc('live'),shop.collection('members').doc(uid),ref,transitionRef)
  requireAuthorityScope(options.config,live.data(),scope);requireRecoveryAdmin(member.data())
  const record=snap.data(),transition=t.data();requireLostTransition(record,transition,scope,request.authorityEpoch,discover&&request.recoveryId===null?transition?.recoveryId:request.recoveryId,states)
  return {record,transition,ref,transitionRef}
}
export async function readLostRecoveryStatus(options,request){
  recoveryRequest(request,[],true)
  const uid=await verifiedUid(options),shop=shopFor(options,request.scope)
  return options.db.runTransaction(async tx=>{
    const {record,transition}=await recoveryContext(tx,options,shop,request,uid,['counting','verifying','retired'],true)
    return lostStatus(record,transition)
  })
}
/** Explicitly resolve old admitted requests as unknown, not as confirmed
 * receipts or automatically retryable checkout. Keep the immutable evidence. */
export async function resolveLostRecoveryRequests(options,request){
  recoveryRequest(request)
  const uid=await verifiedUid(options),scope=request.scope,shop=shopFor(options,scope),epoch=request.authorityEpoch
  return options.db.runTransaction(async tx=>{
    const {record,transition,transitionRef}=await recoveryContext(tx,options,shop,request,uid,['counting'])
    const queues=await Promise.all([tx.get(shop.collection('primaryCheckoutQueue').doc(String(epoch)).collection('requests').limit(20)),
      tx.get(shop.collection('primaryStockQueue').doc(String(epoch)).collection('requests').limit(20))])
    const entries=queues.flatMap((page,i)=>page.docs.map(doc=>({doc,stock:i===1,id:doc.id??doc.ref.path.split('/').at(-1)})))
    const plans=[]
    for(const {doc,stock,id} of entries){
      if(!uuid(id)||doc.data()?.requestId!==id)changed()
      const ref=shop.collection(stock?'primaryStockRequests':'primaryCheckoutRequests').doc(id),row=(await tx.get(ref)).data()
      if(!sameRequestScope(row,scope,epoch)||row.requestId!==id||!['pending','claimed'].includes(row.state))changed()
      const operation=stock?id:row.cartId
      if(!uuid(operation))changed()
      const existing=await tx.getAll(shop.collection('sales').doc(operation),shop.collection('stockOperations').doc(operation),
        shop.collection('primaryStockCommits').doc(operation))
      if(existing.some(s=>s.exists))changed() // never overwrite confirmed evidence
      plans.push({ref,queueRef:doc.ref})
    }
    for(const {ref,queueRef} of plans){
      tx.update(ref,{state:'rejected',rejectionReason:'primary-lost-review',recoveryId:request.recoveryId,unknownOutcome:true})
      tx.delete(queueRef)
    }
    if(plans.length){
      tx.update(transitionRef,{resolvedRequests:transition.resolvedRequests+plans.length})
      writeCheckoutWake(tx,shop,scope,record.authorityEpoch)
    }
    return {resolved:plans.length,done:queues.every(p=>p.docs.length<20)}
  })
}
function checkedRecoveryStock(head,product,scope,record,productId){
  if(!exactShape(head,['schemaVersion','datasetId','liveEpoch','authorityEpoch','onHand','revision','operationId'])||head.schemaVersion!==1||
    head.datasetId!==scope.datasetId||head.liveEpoch!==scope.liveEpoch||!positive(head.authorityEpoch)||head.authorityEpoch>record.authorityEpoch||
    !positive(head.revision)||head.revision>record.lastConfirmedSequence||!uuid(head.operationId)||!product||typeof product.deleted!=='boolean'||
    typeof product.fields?.archived!=='boolean'||product.fields.sku!=='BP-'+productId.toUpperCase())changed()
  decimal(head.onHand)
}
function validRecoveryCount(count,scope,record,recoveryId,productId,head){
  return count?.schemaVersion===1&&count.recoveryId===recoveryId&&count.datasetId===scope.datasetId&&count.liveEpoch===scope.liveEpoch&&
    count.checkoutFence===scope.checkoutFence&&count.authorityEpoch===record.authorityEpoch&&count.productId===productId&&positive(count.version)&&
    count.resultRevision===head.revision&&count.actualQuantity===head.onHand&&uuid(count.requestId)
}
/** Admin-confirmed physical counts, each retry has immutable request identity.
 * A recount must explicitly compare the current count version, and is audited. */
export async function recordLostRecoveryCounts(options,request){
  recoveryRequest(request,['counts'])
  if(!Array.isArray(request.counts)||request.counts.length<1||request.counts.length>40)deny()
  const ids=new Set(),requests=new Set()
  for(const count of request.counts){
    if(!exactShape(count,['productId','quantity','requestId','expectedCountVersion'])||!uuid(count.productId)||!uuid(count.requestId)||
      (count.expectedCountVersion!==null&&!positive(count.expectedCountVersion))||ids.has(count.productId)||requests.has(count.requestId))deny()
    decimal(count.quantity);ids.add(count.productId);requests.add(count.requestId)
  }
  const uid=await verifiedUid(options),scope=request.scope,shop=shopFor(options,scope),epoch=request.authorityEpoch
  return options.db.runTransaction(async tx=>{
    const {record,transition,ref,transitionRef}=await recoveryContext(tx,options,shop,request,uid,['counting'])
    let sequence=record.lastConfirmedSequence,countedProducts=transition.countedProducts
    const plans=[],results=[],generation=shop.collection('liveGenerations').doc(scope.liveEpoch)
    for(const input of request.counts){
      const {productId,quantity,requestId,expectedCountVersion}=input
      const countRef=transitionRef.collection('counts').doc(productId),requestRef=transitionRef.collection('countRequests').doc(requestId)
      const headRef=shop.collection('stockBalances').doc(productId),productRef=generation.collection('publicHeads').doc('products-'+productId)
      const operationRef=shop.collection('stockOperations').doc(requestId),commitRef=shop.collection('primaryStockCommits').doc(requestId)
      const [saved,prior,snap,productSnap,operation,commit,sale,secondaryStock,secondaryCheckout,cartPointer,cartHead,catalogResult]=await tx.getAll(requestRef,countRef,headRef,productRef,
        operationRef,commitRef,shop.collection('sales').doc(requestId),shop.collection('primaryStockRequests').doc(requestId),shop.collection('primaryCheckoutRequests').doc(requestId),
        shop.collection('primaryCheckoutCartRequests').doc(requestId),generation.collection('cartHeads').doc('carts-'+requestId),generation.collection('results').doc(requestId))
      if(saved.exists){
        const value=saved.data()
        if(value.recoveryId!==request.recoveryId||value.productId!==productId||value.actualQuantity!==quantity||value.expectedCountVersion!==expectedCountVersion)changed()
        results.push(value.result);continue
      }
      if([operation,commit,sale,secondaryStock,secondaryCheckout,cartPointer,cartHead,catalogResult].some(s=>s.exists))changed()
      const head=snap.data(),product=productSnap.data(),old=prior.data()
      checkedRecoveryStock(head,product,scope,record,productId)
      if(product.fields.archived&&quantity!=='0')changed()
      if(old){if(!validRecoveryCount(old,scope,record,request.recoveryId,productId,head)||expectedCountVersion!==old.version)changed()}
      else{if(expectedCountVersion!==null)changed();countedProducts++}
      const version=old?old.version+1:1
      if(!positive(version)||!nonnegative(countedProducts))changed()
      const changedStock=head.onHand!==quantity
      if(changedStock){sequence++;if(!positive(sequence))changed()}
      const result={productId,quantity,version,resultRevision:changedStock?sequence:head.revision}
      const count={schemaVersion:1,recoveryId:request.recoveryId,datasetId:scope.datasetId,liveEpoch:scope.liveEpoch,checkoutFence:scope.checkoutFence,
        authorityEpoch:epoch,productId,requestId,version,actualQuantity:quantity,before:head.onHand,resultRevision:result.resultRevision,actorUid:uid,recordedAt:time(options)}
      plans.push({input,result,count,countRef,requestRef,headRef,operationRef,commitRef,changedStock,head});results.push(result)
    }
    for(const plan of plans){
      const {input,result,count,countRef,requestRef,headRef,operationRef,commitRef,changedStock,head}=plan
      if(changedStock){
        const payload=JSON.stringify({schemaVersion:1,kind:'correction',actorUid:uid,operationId:input.requestId,
          productId:input.productId,quantity:input.quantity,correctionKind:'PhysicalCount',reason:'Lost primary physical reconciliation',
          before:head.onHand,after:input.quantity,recordedAt:String(count.recordedAt)})
        const evidence={schemaVersion:1,datasetId:scope.datasetId,liveEpoch:scope.liveEpoch,checkoutFence:scope.checkoutFence,
          authorityEpoch:epoch,sequence:result.resultRevision,operationId:input.requestId,payloadSha256:createHash('sha256').update(payload,'utf8').digest('hex')}
        tx.update(headRef,{authorityEpoch:epoch,onHand:input.quantity,revision:result.resultRevision,operationId:input.requestId})
        tx.create(operationRef,{...evidence,kind:'correction',actorUid:uid,productId:input.productId,outcome:'confirmed',payloadJson:payload,
          recoveryId:request.recoveryId,beforeBalance:head.onHand,resultBalance:input.quantity,resultRevision:result.resultRevision})
        tx.create(commitRef,{...evidence,kind:'correction',actorUid:uid,outcome:'confirmed',writer:'admin-recovery',recoveryId:request.recoveryId,payloadJson:payload})
        tx.create(projectionRef(shop,result.resultRevision),{...evidence,kind:'correction',stock:[{productId:input.productId,before:head.onHand,after:input.quantity}]})
      }
      tx.set(countRef,count)
      tx.create(requestRef,{recoveryId:request.recoveryId,productId:input.productId,actualQuantity:input.quantity,expectedCountVersion:input.expectedCountVersion,result})
    }
    if(plans.length){
      tx.update(transitionRef,{countedProducts})
      if(sequence!==record.lastConfirmedSequence)tx.update(ref,{lastConfirmedSequence:sequence})
      writeCheckoutWake(tx,shop,scope,epoch)
    }
    return {counts:results,lastConfirmedSequence:sequence,countedProducts}
  })
}
/** Admin recovery-only list. A current quantity is the server record, not a
 * promise about unsynced sales; the explicitly entered physical count is separate. */
export async function readLostRecoveryCountPage(options,request){
  recoveryRequest(request,['afterProductId','limit'])
  if((request.afterProductId!==null&&!uuid(request.afterProductId))||!positive(request.limit)||request.limit>100)deny()
  const uid=await verifiedUid(options),scope=request.scope,shop=shopFor(options,scope)
  return options.db.runTransaction(async tx=>{
    const {record,transitionRef}=await recoveryContext(tx,options,shop,request,uid,['counting','verifying'])
    let query=shop.collection('stockBalances').orderBy('__name__')
    if(request.afterProductId!==null)query=query.startAfter(request.afterProductId)
    const page=await tx.get(query.limit(request.limit+1)),docs=page.docs.slice(0,request.limit),generation=shop.collection('liveGenerations').doc(scope.liveEpoch)
    const products=[];let previous=request.afterProductId
    for(const doc of docs){
      const productId=doc.id??doc.ref.path.split('/').at(-1),head=doc.data()
      if(!uuid(productId)||(previous!==null&&productId<=previous))changed()
      const [productSnap,countSnap]=await tx.getAll(generation.collection('publicHeads').doc('products-'+productId),transitionRef.collection('counts').doc(productId))
      const product=productSnap.data(),count=countSnap.data();checkedRecoveryStock(head,product,scope,record,productId)
      if(count&&!validRecoveryCount(count,scope,record,request.recoveryId,productId,head))changed()
      products.push({productId,title:product.fields.title??'',onHand:head.onHand,archived:product.fields.archived,deleted:product.deleted,
        countedQuantity:count?.actualQuantity??null,countVersion:count?.version??null});previous=productId
    }
    return {products,nextProductId:previous,done:page.docs.length<=request.limit}
  })
}
export async function beginLostRecoveryVerification(options,request){
  recoveryRequest(request)
  const uid=await verifiedUid(options),scope=request.scope,shop=shopFor(options,scope)
  return options.db.runTransaction(async tx=>{
    const {record,transition,transitionRef}=await recoveryContext(tx,options,shop,request,uid,['counting','verifying','retired'])
    if(transition.state==='retired')return lostStatus(record,transition)
    await requireDrainedQueues(tx,shop,record.authorityEpoch)
    if(transition.state==='verifying')return lostStatus(record,transition)
    const next={state:'verifying',scanPhase:'stock',scanCursor:null,verifiedSequence:record.lastConfirmedSequence,verifiedStock:0,verifiedCatalog:0}
    tx.update(transitionRef,next)
    return lostStatus(record,{...transition,...next})
  })
}
/** Coverage is two bounded, server-cursor scans. No client-selected cursor or
 * missing SKU may skip the physical count. Count entry is frozen while scanning. */
export async function verifyLostRecoveryPage(options,request){
  recoveryRequest(request)
  const uid=await verifiedUid(options),scope=request.scope,shop=shopFor(options,scope),epoch=request.authorityEpoch
  return options.db.runTransaction(async tx=>{
    const {record,transition,ref,transitionRef}=await recoveryContext(tx,options,shop,request,uid,['verifying','retired'])
    if(transition.state==='retired')return {...lostStatus(record,transition),missingProductIds:[]}
    if(transition.verifiedSequence!==record.lastConfirmedSequence||!['stock','catalog'].includes(transition.scanPhase)||
      (transition.scanCursor!==null&&typeof transition.scanCursor!=='string')||!nonnegative(transition.verifiedStock)||!nonnegative(transition.verifiedCatalog))changed()
    const stockPhase=transition.scanPhase==='stock',generation=shop.collection('liveGenerations').doc(scope.liveEpoch)
    let query=(stockPhase?shop.collection('stockBalances'):generation.collection('publicHeads')).orderBy('__name__')
    if(transition.scanCursor!==null)query=query.startAfter(transition.scanCursor)
    else if(!stockPhase)query=query.startAt('products-')
    if(!stockPhase)query=query.endBefore('products.')
    const page=await tx.get(query.limit(101)),docs=page.docs.slice(0,100),missing=[];let previous=transition.scanCursor
    for(const doc of docs){
      const id=doc.id??doc.ref.path.split('/').at(-1),productId=stockPhase?id:id.slice('products-'.length)
      if(!uuid(productId)||(!stockPhase&&!id.startsWith('products-'))||(previous!==null&&id<=previous))changed()
      const [other,countSnap]=await tx.getAll(stockPhase?generation.collection('publicHeads').doc('products-'+productId):shop.collection('stockBalances').doc(productId),transitionRef.collection('counts').doc(productId))
      const head=stockPhase?doc.data():other.data(),product=stockPhase?other.data():doc.data(),count=countSnap.data()
      checkedRecoveryStock(head,product,scope,record,productId)
      if(!count)missing.push(productId)
      else if(!validRecoveryCount(count,scope,record,request.recoveryId,productId,head)||(product.fields.archived&&head.onHand!=='0'))changed()
      previous=id
    }
    if(missing.length){
      const reset={state:'counting',scanPhase:null,scanCursor:null,verifiedSequence:null,verifiedStock:0,verifiedCatalog:0}
      tx.update(transitionRef,reset)
      return {...lostStatus(record,{...transition,...reset}),missingProductIds:missing}
    }
    const done=page.docs.length<=100,progress={scanCursor:previous,
      verifiedStock:transition.verifiedStock+(stockPhase?docs.length:0),verifiedCatalog:transition.verifiedCatalog+(stockPhase?0:docs.length)}
    if(done&&stockPhase){progress.scanPhase='catalog';progress.scanCursor=null}
    if(done&&!stockPhase){
      await requireDrainedQueues(tx,shop,epoch)
      if(progress.verifiedStock!==progress.verifiedCatalog||progress.verifiedStock!==transition.countedProducts)changed()
      const retired={...progress,state:'retired',scanPhase:'complete',scanCursor:null,recoveryVerified:true,
        sealedBy:uid,sealedAt:time(options),sealedSequence:record.lastConfirmedSequence}
      tx.update(transitionRef,retired);tx.update(ref,{state:'retired'})
      writeCheckoutWake(tx,shop,scope,epoch)
      return {...lostStatus({...record,state:'retired'},{...transition,...retired}),missingProductIds:[]}
    }
    tx.update(transitionRef,progress)
    return {...lostStatus(record,{...transition,...progress}),missingProductIds:[]}
  })
}

/** First assignment only: no migration, cleanup or implicit import. Bounded
 * existence probes include tombstones and partially committed legacy artifacts.
 * A normal shop can retain its non-stock category/setup metadata.
 * Preparation fences every legacy writer before activation; recheck in the
 * activation transaction as well. Local Room emptiness is a separate gate.
 */
async function requireEmptyStockBaseline(tx,shop,scope){
  const names=['stockBalances','stockOperations','sales','stockCheckoutAttempts','stockCheckoutProofs','offlineSaleReviews','primaryStockCommits']
  const generation=shop.collection('liveGenerations').doc(scope.liveEpoch)
  const [designation,...existing]=await Promise.all([
    tx.get(shop.collection('offlineCheckout').doc('current')),
    ...names.map(name=>tx.get(shop.collection(name).limit(1))),
    tx.get(generation.collection('publicHeads').orderBy('__name__').startAt('products-').endBefore('products.').limit(1)),
  ])
  if(designation.exists||existing.some(snapshot=>!snapshot.empty))throw new Error('authority-baseline-not-empty')
}

/** Separate signed activation domain: an enrollment proof cannot activate the
 * first authority. The signed request commits to the unique prepared epoch.
 */
export function activationProofBytes(challenge){
  if(!exactShape(challenge,['challengeId','scope','actorUid','installationId','authorityEpoch','baselineSequence','publicRevision','privateRevision','audienceKey','nonce','expiresAt'])||
    !uuid(challenge.challengeId)||!validScope(challenge.scope)||!userId(challenge.actorUid)||
    !hashHex(challenge.installationId)||!positive(challenge.authorityEpoch)||!nonnegative(challenge.baselineSequence)||
    (challenge.authorityEpoch===1&&challenge.baselineSequence!==0)||!nonnegative(challenge.publicRevision)||
    !nonnegative(challenge.privateRevision)||!hashHex(challenge.audienceKey)||
    !hashHex(challenge.nonce)||!nonnegative(challenge.expiresAt))deny()
  const s=challenge.scope
  return Buffer.from(JSON.stringify(['bikepart-primary-activation-v1',challenge.challengeId,
    s.projectId,s.shopId,s.datasetId,s.liveEpoch,s.checkoutFence,challenge.actorUid,
    challenge.installationId,challenge.authorityEpoch,challenge.baselineSequence,challenge.publicRevision,challenge.privateRevision,
    challenge.audienceKey,challenge.nonce,challenge.expiresAt]),'utf8')
}
function requirePreparedAuthority(record,scope){
  if(record?.schemaVersion!==1||!['preparing','active'].includes(record.state)||
    record.datasetId!==scope.datasetId||record.liveEpoch!==scope.liveEpoch||!positive(record.authorityEpoch)||
    !nonnegative(record.lastConfirmedSequence)||readDeviceKey(record.publicKeySpki).installationId!==record.primaryInstallationId)changed()
  if(record.state==='preparing'&&record.authorityEpoch===1&&record.lastConfirmedSequence!==0)changed()
}
async function requireReplacementBaseline(tx,shop,scope,record,baseline=record.lastConfirmedSequence){
  if(record.authorityEpoch<=1||!nonnegative(baseline))changed()
  const previous=(await tx.get(shop.collection('checkoutAuthorityTransitions').doc(String(record.authorityEpoch-1)))).data()
  if(!previous||!hashHex(previous.installationId)||previous.installationId===record.primaryInstallationId)changed()
  requireDrainTransition(previous,{authorityEpoch:record.authorityEpoch-1,primaryInstallationId:previous.installationId,
    lastConfirmedSequence:baseline},scope,'retired')
}
async function requirePreparedBaseline(tx,shop,scope,record){
  requirePreparedAuthority(record,scope)
  if(record.state!=='preparing')changed()
  if(record.authorityEpoch===1)await requireEmptyStockBaseline(tx,shop,scope)
  else await requireReplacementBaseline(tx,shop,scope,record)
}
function activationAudience(uid,member){
  const known=new Set(['editProducts','receiveStock','correctStock','checkout','readSales'])
  const granted=[...new Set(member.permissions.filter(permission=>known.has(permission)))].sort()
  return createHash('sha256').update(canonical({uid,role:member.role,permissions:granted})).digest('hex')
}
/** Pin catalog metadata to the same durable stock baseline. A stale existing
 * secondary must catch up its product metadata before becoming a writer. */
async function activationCatalogBaseline(tx,shop,scope,uid,member){
  const generation=shop.collection('liveGenerations').doc(scope.liveEpoch)
  const refs=[generation.collection('head').doc('public')]
  if(member.role==='admin')refs.push(generation.collection('head').doc('private'))
  const heads=await tx.getAll(...refs)
  const read=snap=>{
    if(!snap?.exists)return 0
    const revision=snap.data()?.revision
    if(!nonnegative(revision))changed()
    return revision
  }
  return {publicRevision:read(heads[0]),privateRevision:read(heads[1]),audienceKey:activationAudience(uid,member)}
}
export async function beginPrimaryActivation(options,request){
  if(!exactShape(request,['scope']))deny()
  const uid=await verifiedUid(options),shop=shopFor(options,request.scope)
  return options.db.runTransaction(async tx=>{
    const [live,member,snapshot]=await tx.getAll(shop.collection('sync').doc('live'),
      shop.collection('members').doc(uid),shop.collection('checkoutAuthority').doc('current'))
    requireAuthorityScope(options.config,live.data(),request.scope)
    requireCheckoutMember(member.data())
    const record=snapshot.data()
    requirePreparedAuthority(record,request.scope)
    if(record.state!=='preparing')changed()
    await requirePreparedBaseline(tx,shop,request.scope,record)
    const catalog=await activationCatalogBaseline(tx,shop,request.scope,uid,member.data())
    const challenge={challengeId:randomUUID(),scope:{...request.scope},actorUid:uid,
      installationId:record.primaryInstallationId,authorityEpoch:record.authorityEpoch,baselineSequence:record.lastConfirmedSequence,
      ...catalog,nonce:randomBytes(32).toString('hex'),expiresAt:time(options)+ENROLLMENT_TTL_MILLIS}
    tx.create(shop.collection('checkoutActivationChallenges').doc(challenge.challengeId),
      {schemaVersion:1,challenge,state:'pending'})
    return challenge
  })
}
export async function finishPrimaryActivation(options,request){
  if(!exactShape(request,['scope','challengeId','signature'])||!uuid(request.challengeId))deny()
  const uid=await verifiedUid(options),shop=shopFor(options,request.scope)
  return options.db.runTransaction(async tx=>{
    const challengeRef=shop.collection('checkoutActivationChallenges').doc(request.challengeId)
    const authorityRef=shop.collection('checkoutAuthority').doc('current')
    const [live,member,snapshot,authoritySnapshot]=await tx.getAll(shop.collection('sync').doc('live'),
      shop.collection('members').doc(uid),challengeRef,authorityRef)
    requireAuthorityScope(options.config,live.data(),request.scope)
    requireCheckoutMember(member.data())
    const record=authoritySnapshot.data(),saved=snapshot.data(),challenge=saved?.challenge
    requirePreparedAuthority(record,request.scope)
    if(saved?.schemaVersion!==1||!['pending','consumed'].includes(saved.state)||
      challenge?.actorUid!==uid||challenge.challengeId!==request.challengeId||
      challenge.installationId!==record.primaryInstallationId||challenge.authorityEpoch!==record.authorityEpoch||
      challenge.expiresAt<=time(options))deny()
    const bytes=activationProofBytes(challenge)
    if(!bytes.equals(activationProofBytes({...challenge,scope:request.scope})))changed()
    const {publicKey}=readDeviceKey(record.publicKeySpki)
    if(!verify('sha256',bytes,{key:publicKey,dsaEncoding:'der'},decodeCanonical(request.signature,72)))deny()
    if(challenge.audienceKey!==activationAudience(uid,member.data()))changed()
    if(saved.state==='consumed'){
      if(record.state!=='active'||record.lastConfirmedSequence<challenge.baselineSequence)changed()
      if(record.authorityEpoch>1)await requireReplacementBaseline(tx,shop,request.scope,record,challenge.baselineSequence)
      return primaryAuthorityStatus(record)
    }
    if(record.state!=='preparing'||challenge.baselineSequence!==record.lastConfirmedSequence)changed()
    await requirePreparedBaseline(tx,shop,request.scope,record)
    const catalog=await activationCatalogBaseline(tx,shop,request.scope,uid,member.data())
    if(catalog.publicRevision!==challenge.publicRevision||catalog.privateRevision!==challenge.privateRevision||
      catalog.audienceKey!==challenge.audienceKey)changed()
    const active={...record,state:'active'}
    tx.update(authorityRef,{state:'active'})
    tx.update(challengeRef,{state:'consumed'})
    writeCheckoutWake(tx,shop,request.scope,record.authorityEpoch)
    return primaryAuthorityStatus(active)
  })
}


/** Parse only the signed local-sale protocol. This deliberately does not accept
 * a secondary cashier different from the authenticated primary executor;
 * mediated requests will require separate committed request evidence.
 * Exact decimal strings survive the Android Long / JavaScript boundary.
 */
function validatePrimarySale(raw,envelope){
  let sale
  try{sale=JSON.parse(raw)}catch{deny()}
  const optional=['customerPhone','draftDisplay','secondaryRequest']
  const required=['schemaVersion','kind','cashierUid','saleId','cartId','cartNumber','customer','recordedAt',
    'totalRupees','cashRupees','changeRupees','originDeviceId','originLabel','deviceId','lines']
  if(!exactShape(sale,[...required,...optional.filter(key=>sale&&Object.hasOwn(sale,key))])||
    sale.schemaVersion!==1||sale.kind!=='sale'||!userId(sale.cashierUid)||
    (!Object.hasOwn(sale,'secondaryRequest')&&sale.cashierUid!==envelope.actorUid)||
    sale.saleId!==envelope.operationId||sale.cartId!==sale.saleId||!uuid(sale.deviceId)||!uuid(sale.originDeviceId)||
    !Array.isArray(sale.lines)||sale.lines.length<1||sale.lines.length>200)deny()
  if(Object.hasOwn(sale,'secondaryRequest')&&(!exactShape(sale.secondaryRequest,['requestId','payloadSha256'])||
    !uuid(sale.secondaryRequest.requestId)||!hashHex(sale.secondaryRequest.payloadSha256)))deny()
  const boundedText=(value,max)=>typeof value==='string'&&Buffer.byteLength(value,'utf8')<=max&&!value.includes('\0')
  if(!boundedText(sale.customer,512)||!boundedText(sale.originLabel,512)||
    (Object.hasOwn(sale,'customerPhone')&&!boundedText(sale.customerPhone,128)))deny()
  if(Object.hasOwn(sale,'draftDisplay')){
    const d=sale.draftDisplay
    if(!exactShape(d,['version','day','ordinal'])||d.version!==1||typeof d.day!=='string'||!/^\d{4}-\d{2}-\d{2}$/.test(d.day)||
      !Number.isFinite(Date.parse(d.day+'T00:00:00Z'))||new Date(d.day+'T00:00:00Z').toISOString().slice(0,10)!==d.day||
      decimal(d.ordinal)<1n||decimal(d.ordinal)>=9223372036854775807n)deny()
  }
  if(decimal(sale.cartNumber)<1n||decimal(sale.recordedAt)>BigInt(Number.MAX_SAFE_INTEGER))deny()
  const total=decimal(sale.totalRupees),cash=decimal(sale.cashRupees),change=decimal(sale.changeRupees)
  if(cash<total||cash-total!==change)deny()
  const seen=new Set()
  let sum=0n
  for(const line of sale.lines){
    if(!exactShape(line,['productId','sku','title','category','description','fitment','quantity','quotedPriceRupees','previousBalance','resultingBalance','movement'])||
      !uuid(line.productId)||seen.has(line.productId)||line.sku!=='BP-'+line.productId.toUpperCase()||
      !['title','category','description','fitment'].every(key=>boundedText(line[key],4096)))deny()
    seen.add(line.productId)
    const quantity=decimal(line.quantity),before=decimal(line.previousBalance),after=decimal(line.resultingBalance)
    if(quantity<1n||before<quantity||before-quantity!==after||line.movement!==('-'+quantity.toString()))deny()
    sum+=quantity*decimal(line.quotedPriceRupees)
    if(sum>9223372036854775807n)deny()
  }
  if(sum!==total)deny()
  return sale
}

/** The primary executor signs the receipt, but a mediated sale must match
 * the authenticated original request, including cashier, quote and cart.
 * Read all proof before any stock mutation. */
function matchesMediatedSale(sale,row){
  if(row.cashierUid!==sale.cashierUid||row.cartId!==sale.cartId||
    row.requestId!==sale.secondaryRequest.requestId||row.payloadSha256!==sale.secondaryRequest.payloadSha256||
    createHash('sha256').update(row.payload,'utf8').digest('hex')!==row.payloadSha256)deny()
  const cart=validateSecondaryCart(row.payload)
  if(cart.cartId!==sale.cartId||cart.cartNumber!==sale.cartNumber||cart.customer!==sale.customer||
    cart.customerPhone!==(sale.customerPhone??'')||cart.originDeviceId!==sale.originDeviceId||
    cart.originLabel!==sale.originLabel||cart.cashRupees!==sale.cashRupees||cart.lines.length!==sale.lines.length||
    canonical(cart.draftDisplay??null)!==canonical(sale.draftDisplay??null))deny()
  const lines=new Map(sale.lines.map(l=>[l.productId,l]))
  for(const requested of cart.lines){
    const line=lines.get(requested.productId)
    if(!line||line.quantity!==requested.quantity||line.quotedPriceRupees!==requested.quotedPriceRupees)deny()
  }
  return cart
}

/** Atomic ordered server projection of one signed primary Room sale. The new
 * balance representation uses exact decimal strings; no legacy allocations or
 * checkout holds are carried forward. A primary opening/stock mutation writer
 * must initialize these balances before this sale writer can consume them.
 * Only the local test harness exposes this until the complete runtime cutover.
 */
export async function publishPrimarySale(options,request){
  if(!exactShape(request,['envelope','payload','signature'])||typeof request.payload!=='string'||
    Buffer.byteLength(request.payload,'utf8')>480000)deny()
  const uid=await verifiedUid(options),envelope=request.envelope
  authorityProofBytes(envelope)
  const payloadBytes=Buffer.from(request.payload,'utf8')
  let sale
  try{sale=validatePrimarySale(request.payload,envelope)}catch{deny()}
  return options.db.runTransaction(async tx=>{
    const {authorityRef,authority,shop,member}=await readAuthorizedPrimaryPublication(tx,options.db,options.config,{
      authenticatedUid:uid,envelope,payloadBytes,signature:request.signature})
    requireCheckoutMember(member)
    const scope=envelope.scope,saleRef=shop.collection('sales').doc(sale.saleId)
    const commitRef=shop.collection('primaryStockCommits').doc(sale.saleId)
    const confirmation={outcome:'confirmed',operationId:sale.saleId,sequence:envelope.sequence,payloadSha256:envelope.payloadSha256}
    const evidence={schemaVersion:1,datasetId:scope.datasetId,liveEpoch:scope.liveEpoch,checkoutFence:scope.checkoutFence,
      authorityEpoch:envelope.authorityEpoch,installationId:envelope.installationId,actorUid:uid,...confirmation}
    const terminalRef=shop.collection('primaryCartTerminals').doc(sale.cartId)
    const pointerRef=shop.collection('primaryCheckoutCartRequests').doc(sale.cartId)
    const [committed,priorSale,otherOperation,pointerSnap,terminal,stockRequest]=await tx.getAll(commitRef,saleRef,
      shop.collection('stockOperations').doc(sale.saleId),pointerRef,terminalRef,shop.collection('primaryStockRequests').doc(sale.saleId))
    if(otherOperation.exists||stockRequest.exists)changed()
    const pointer=pointerSnap.data(),mediated=sale.secondaryRequest
    let requestRow=null,requestRef=null,queueRef=null,cart=null
    if(pointer){
      if(!sameRequestScope(pointer,scope,envelope.authorityEpoch)||pointer.cartId!==sale.cartId||!uuid(pointer.requestId))changed()
      requestRef=shop.collection('primaryCheckoutRequests').doc(pointer.requestId)
      requestRow=(await tx.get(requestRef)).data()
      if(!sameRequestScope(requestRow,scope,envelope.authorityEpoch)||requestRow.cartId!==sale.cartId||
        requestRow.requestId!==pointer.requestId)changed()
      queueRef=shop.collection('primaryCheckoutQueue').doc(String(envelope.authorityEpoch)).collection('requests').doc(pointer.requestId)
    }
    if(mediated){
      if(!requestRow||requestRow.claimedInstallationId!==authority.primaryInstallationId)deny()
      cart=matchesMediatedSale(sale,requestRow)
    }
    if(committed.exists){
      const original=committed.data(),receipt=priorSale.data()
      if(!exactShape(original,Object.keys(evidence))||Object.keys(evidence).some(key=>original[key]!==evidence[key])||
        envelope.sequence>authority.lastConfirmedSequence||receipt?.payloadJson!==request.payload||
        receipt?.payloadSha256!==envelope.payloadSha256||receipt?.actorUid!==sale.cashierUid||
        (mediated&&(receipt.executorUid!==uid||requestRow.state!=='confirmed'||requestRow.receiptSha256!==envelope.payloadSha256))||
        terminal.data()?.payloadSha256!==envelope.payloadSha256)changed()
      return confirmation
    }
    if(priorSale.exists||terminal.exists||envelope.sequence!==authority.lastConfirmedSequence+1)changed()
    if(mediated){
      if(requestRow.state!=='claimed')changed()
      const cashier=(await tx.get(shop.collection('members').doc(sale.cashierUid))).data()
      requireCheckoutMember(cashier)
    } else if(requestRow?.state==='confirmed')changed()
    const generation=shop.collection('liveGenerations').doc(scope.liveEpoch)
    const refs=sale.lines.map(line=>shop.collection('stockBalances').doc(line.productId))
    const heads=sale.lines.map(line=>generation.collection('publicHeads').doc('products-'+line.productId))
    const balances=await tx.getAll(...refs),products=await tx.getAll(...heads)
    for(let i=0;i<sale.lines.length;i++){
      const line=sale.lines[i],balance=balances[i].data(),product=products[i].data()
      if(!exactShape(balance,['schemaVersion','datasetId','liveEpoch','authorityEpoch','onHand','revision','operationId'])||
        balance.schemaVersion!==1||balance.datasetId!==scope.datasetId||balance.liveEpoch!==scope.liveEpoch||
        (!positive(balance.authorityEpoch)||balance.authorityEpoch>envelope.authorityEpoch)||balance.onHand!==line.previousBalance||!uuid(balance.operationId)||
        !nonnegative(balance.revision)||balance.revision>authority.lastConfirmedSequence||
        product?.deleted!==false||product.fields?.archived!==false||product.fields.sku!==line.sku)changed()
    }
    for(let i=0;i<sale.lines.length;i++){
      tx.update(refs[i],{authorityEpoch:envelope.authorityEpoch,onHand:sale.lines[i].resultingBalance,revision:envelope.sequence,operationId:sale.saleId})
    }
    tx.create(saleRef,{schemaVersion:1,actorUid:sale.cashierUid,...(mediated?{executorUid:uid,requestId:mediated.requestId}:{}),datasetId:scope.datasetId,liveEpoch:scope.liveEpoch,
      authorityEpoch:envelope.authorityEpoch,sequence:envelope.sequence,operationId:sale.saleId,outcome:'confirmed',
      payloadSha256:envelope.payloadSha256,payloadJson:request.payload,
      receipt:{recordedAt:Number(sale.recordedAt),customer:sale.customer,customerPhone:sale.customerPhone??''}})
    tx.create(terminalRef,{schemaVersion:1,cartId:sale.cartId,saleId:sale.saleId,actorUid:sale.cashierUid,
      datasetId:scope.datasetId,liveEpoch:scope.liveEpoch,authorityEpoch:envelope.authorityEpoch,
      payloadSha256:envelope.payloadSha256,...(mediated?{requestId:mediated.requestId,cartEditVersion:cart.editVersion}:{})})
    if(mediated){
      tx.update(requestRef,{state:'confirmed',receiptSha256:envelope.payloadSha256})
      tx.delete(queueRef)
    } else if(requestRow&&['pending','claimed'].includes(requestRow.state)){
      // A local primary transaction won this shared cart. Its receipt is
      // never attributed to the secondary; the secondary cannot resell.
      tx.update(requestRef,{state:'rejected',rejectionReason:'cart-already-sold'})
      tx.delete(queueRef)
    }
    tx.create(commitRef,evidence)
    writeProjectionEvent(tx,shop,evidence,'sale',sale.lines.map(line=>({productId:line.productId,before:line.previousBalance,after:line.resultingBalance})))
    tx.update(authorityRef,{lastConfirmedSequence:envelope.sequence})
    return confirmation
  })
}


/** Stock mutations use the same installation, epoch and sequence as sale
 * publication. Receive/correct permissions are independent from checkout.
 * Only an administrator can publish private buying-cost evidence. */
function validatePrimaryMovement(raw,envelope,member){
  let body
  try{body=JSON.parse(raw)}catch{deny()}
  if(!['arrival','correction'].includes(body?.kind))deny()
  const common=['schemaVersion','kind','actorUid','operationId','productId','quantity','before','after','recordedAt']
  const keys=body.kind==='arrival'?(Object.hasOwn(body,'unitCostRupees')?[...common,'unitCostRupees']:common):
    [...common,'correctionKind','reason']
  const mediated=Object.hasOwn(body,'secondaryRequest')
  if(!exactShape(body,mediated?[...keys,'secondaryRequest']:keys)||body.schemaVersion!==1||
    !userId(body.actorUid)||(!mediated&&body.actorUid!==envelope.actorUid)||
    body.operationId!==envelope.operationId||!uuid(body.productId))deny()
  if(mediated){
    const linked=body.secondaryRequest,redacted=Object.hasOwn(linked,'executionPayloadSha256')
    if(!exactShape(linked,redacted?['requestId','payloadSha256','executionPayloadSha256']:['requestId','payloadSha256'])||
      linked.requestId!==body.operationId||!hashHex(linked.payloadSha256)||redacted&&!hashHex(linked.executionPayloadSha256))deny()
  }
  const permission=body.kind==='arrival'?'receiveStock':'correctStock'
  if(mediated)requireCheckoutMember(member)
  else if(member.role!=='admin'&&!member.permissions.includes(permission))deny()
  const q=decimal(body.quantity),before=decimal(body.before),after=decimal(body.after)
  if(decimal(body.recordedAt)>BigInt(Number.MAX_SAFE_INTEGER))deny()
  if(body.kind==='arrival'){
    if(q===0n||before+q!==after)deny()
    if(Object.hasOwn(body,'unitCostRupees')&&(member.role!=='admin'||q*decimal(body.unitCostRupees)>9223372036854775807n))deny()
  }else{
    if(!['PhysicalCount','Damage','Loss'].includes(body.correctionKind)||typeof body.reason!=='string'||
      body.reason.trim()!==body.reason||!body.reason.length||Buffer.byteLength(body.reason,'utf8')>4096||body.reason.includes('\0'))deny()
    if(body.correctionKind==='PhysicalCount'?after!==q:q===0n||before<q||before-q!==after)deny()
  }
  return body
}
export async function publishPrimaryMovement(options,request){
  if(!exactShape(request,['envelope','payload','signature'])||typeof request.payload!=='string'||
    Buffer.byteLength(request.payload,'utf8')>12000)deny()
  const uid=await verifiedUid(options),envelope=request.envelope
  authorityProofBytes(envelope)
  const payloadBytes=Buffer.from(request.payload,'utf8')
  return options.db.runTransaction(async tx=>{
    const {authorityRef,authority,shop,member}=await readAuthorizedPrimaryPublication(tx,options.db,options.config,{
      authenticatedUid:uid,envelope,payloadBytes,signature:request.signature})
    let movement
    try{movement=validatePrimaryMovement(request.payload,envelope,member)}catch{deny()}
    const scope=envelope.scope,id=movement.operationId,operationRef=shop.collection('stockOperations').doc(id)
    const commitRef=shop.collection('primaryStockCommits').doc(id)
    const confirmation={outcome:'confirmed',operationId:id,sequence:envelope.sequence,payloadSha256:envelope.payloadSha256}
    const evidence={schemaVersion:1,datasetId:scope.datasetId,liveEpoch:scope.liveEpoch,checkoutFence:scope.checkoutFence,
      authorityEpoch:envelope.authorityEpoch,installationId:envelope.installationId,actorUid:uid,...confirmation}
    const requestRef=shop.collection('primaryStockRequests').doc(id),privateRef=shop.collection('primaryStockPrivateCosts').doc(id)
    const [committed,prior,otherSale,requestSnap,privateSnap]=await tx.getAll(commitRef,operationRef,shop.collection('sales').doc(id),requestRef,privateRef)
    if(otherSale.exists)changed()
    const mediated=movement.secondaryRequest,row=requestSnap.data()
    let intent=null,queueRef=null,privateEvidence=null,costRequest=null
    if(mediated){
      requireCheckoutMember(member)
      if(!sameRequestScope(row,scope,envelope.authorityEpoch)||row.requestId!==id||
        row.claimedInstallationId!==authority.primaryInstallationId)deny()
      intent=matchesStockIntent(movement,row)
      if(Object.hasOwn(intent,'unitCostRupees'))privateEvidence=privateArrivalEvidence(movement,row,scope,
        envelope.authorityEpoch,envelope.sequence,envelope.payloadSha256)
      costRequest=arrivalCostRequest(intent,row,scope)
      queueRef=shop.collection('primaryStockQueue').doc(String(envelope.authorityEpoch)).collection('requests').doc(id)
    }else if(requestSnap.exists)changed()
    if(committed.exists){
      const original=committed.data(),receipt=prior.data()
      if(!exactShape(original,Object.keys(evidence))||Object.keys(evidence).some(key=>original[key]!==evidence[key])||
        envelope.sequence>authority.lastConfirmedSequence||receipt?.payloadJson!==request.payload||
        (receipt?.privateCostSeparate===true)!==Boolean(privateEvidence)||privateSnap.exists!==Boolean(privateEvidence)||
        privateEvidence&&canonical(privateSnap.data())!==canonical(privateEvidence)||
        receipt?.payloadSha256!==envelope.payloadSha256||receipt?.actorUid!==movement.actorUid||receipt?.kind!==movement.kind||
        (mediated&&(receipt.executorUid!==uid||receipt.requestId!==id||row.state!=='confirmed'||
          row.confirmationSha256!==envelope.payloadSha256||row.sequence!==envelope.sequence)))changed()
      if(costRequest)await verifyArrivalCostResult(tx,shop,costRequest)
      return confirmation
    }
    if(prior.exists||privateSnap.exists||envelope.sequence!==authority.lastConfirmedSequence+1)changed()
    if(mediated){
      if(row.state!=='claimed')changed()
      const requester=(await tx.get(shop.collection('members').doc(row.requesterUid))).data()
      if(!canStockIntent(requester,intent))deny()
    }
    const balanceRef=shop.collection('stockBalances').doc(movement.productId)
    const headRef=shop.collection('liveGenerations').doc(scope.liveEpoch).collection('publicHeads').doc('products-'+movement.productId)
    const [balanceSnapshot,productSnapshot]=await tx.getAll(balanceRef,headRef)
    const balance=balanceSnapshot.data(),product=productSnapshot.data()
    if(!exactShape(balance,['schemaVersion','datasetId','liveEpoch','authorityEpoch','onHand','revision','operationId'])||
      balance.schemaVersion!==1||balance.datasetId!==scope.datasetId||balance.liveEpoch!==scope.liveEpoch||
      (!positive(balance.authorityEpoch)||balance.authorityEpoch>envelope.authorityEpoch)||balance.onHand!==movement.before||!uuid(balance.operationId)||
      !nonnegative(balance.revision)||balance.revision>authority.lastConfirmedSequence||
      product?.deleted!==false||product.fields?.archived!==false||product.fields.sku!=='BP-'+movement.productId.toUpperCase())changed()
    if(costRequest){
      const result=await processAuthorizedPrimaryArrivalCost(tx,options.db,scope.shopId,costRequest)
      if(!['applied','superseded'].includes(result.status))throw new Error(result.status?.startsWith('waiting-')?'authority-catalog-waiting':'authority-session-changed')
    }
    tx.update(balanceRef,{authorityEpoch:envelope.authorityEpoch,onHand:movement.after,revision:envelope.sequence,operationId:id})
    tx.create(operationRef,{schemaVersion:1,actorUid:movement.actorUid,...(mediated?{executorUid:uid,requestId:id}:{}),
      datasetId:scope.datasetId,liveEpoch:scope.liveEpoch,
      authorityEpoch:envelope.authorityEpoch,sequence:envelope.sequence,operationId:id,productId:movement.productId,
      kind:movement.kind,outcome:'confirmed',payloadSha256:envelope.payloadSha256,payloadJson:request.payload,
      privateCostIncluded:Object.hasOwn(movement,'unitCostRupees')||Boolean(privateEvidence),
      ...(privateEvidence?{privateCostSeparate:true}:{}),
      quantity:movement.quantity,beforeBalance:movement.before,resultBalance:movement.after,resultRevision:envelope.sequence})
    if(privateEvidence)tx.create(privateRef,privateEvidence)
    if(mediated){
      tx.update(requestRef,{state:'confirmed',confirmationSha256:envelope.payloadSha256,sequence:envelope.sequence})
      tx.delete(queueRef)
    }
    tx.create(commitRef,evidence)
    writeProjectionEvent(tx,shop,evidence,movement.kind,[{productId:movement.productId,before:movement.before,after:movement.after}])
    tx.update(authorityRef,{lastConfirmedSequence:envelope.sequence})
    return confirmation
  })
}


/** A signed catalog operation can open a new stock head, archive, delete or
 * restore a product. Reuse the existing trusted catalog validator and commit
 * builder; it cannot be invoked by an old live request to bypass the fence.
 * The same Firestore transaction publishes catalog, stock and authority cursor.
 */
function validatePrimaryCatalog(raw,envelope,member){
  const body=JSON.parse(raw),mediated=Object.hasOwn(body,'secondaryRequest')
  const keys=['schemaVersion','kind','actorUid','operationId','catalog']
  if(!exactShape(body,mediated?[...keys,'secondaryRequest']:keys)||
    body.schemaVersion!==1||body.kind!=='catalog-stock'||!userId(body.actorUid)||
    (!mediated&&body.actorUid!==envelope.actorUid)||body.operationId!==envelope.operationId)deny()
  if(mediated){
    const ref=body.secondaryRequest,redacted=Object.hasOwn(ref,'executionPayloadSha256')
    if(!exactShape(ref,redacted?['requestId','payloadSha256','executionPayloadSha256']:['requestId','payloadSha256'])||
      ref.requestId!==body.operationId||!hashHex(ref.payloadSha256)||redacted&&!hashHex(ref.executionPayloadSha256))deny()
  }
  if(member){
    if(mediated)requireCheckoutMember(member)
    else if(member.role!=='admin'&&!member.permissions.includes('editProducts'))deny()
  }
  const request=validateRequest(body.catalog),scope=envelope.scope
  if(request.actorUid!==body.actorUid||request.operationId!==envelope.operationId||
    request.datasetId!==scope.datasetId||request.epoch!==scope.liveEpoch||
    !['create-product','edit','delete','restore'].includes(request.kind))deny()
  const products=request.changes.filter(c=>c.recordKey.startsWith('products-'))
  if(products.length!==1||products[0].audience!=='public')deny()
  const product=products[0],productId=product.recordKey.slice('products-'.length),secondaryRequest=body.secondaryRequest
  if(request.kind==='create-product'){
    if(mediated&&productId!==request.operationId)deny()
    return {request,productId,kind:'opening',opening:product.fields.openingStock,secondaryRequest}
  }
  if(request.changes.length!==1||product.dependencies.length!==0||
    mediated&&Object.hasOwn(secondaryRequest,'executionPayloadSha256'))deny()
  if(request.kind==='edit'){
    if(!exactShape(product.fields,['archived'])||product.fields.archived!==true)deny()
    return {request,productId,kind:'archive',secondaryRequest}
  }
  if(!exactShape(product.fields,[])||(request.kind==='restore'&&!mediated&&member&&member.role!=='admin'))deny()
  return {request,productId,kind:request.kind,secondaryRequest}
}
function catalogLifecycleKind(kind){return ['archive','delete','restore'].includes(kind)}
function matchesCatalogIntent(catalog,row){
  if((!catalogLifecycleKind(catalog.kind)&&catalog.kind!=='opening')||!catalog.secondaryRequest||row.requesterUid!==catalog.request.actorUid||
    row.kind!==catalog.kind||row.requestId!==catalog.request.operationId||
    row.payloadSha256!==catalog.secondaryRequest.payloadSha256||typeof row.payload!=='string'||
    createHash('sha256').update(row.payload,'utf8').digest('hex')!==row.payloadSha256)deny()
  const intent=validateSecondaryStockIntent(row.payload,row.requestId)
  if(intent.kind!==catalog.kind||intent.productId!==catalog.productId)deny()
  if(catalog.kind==='opening'&&canonical(intent.catalog)!==canonical(catalog.request))deny()
  const execution=stockExecutionPayload(row)
  if(Object.hasOwn(catalog.secondaryRequest,'executionPayloadSha256')!==(execution.executionPayloadSha256!==undefined)||
    catalog.secondaryRequest.executionPayloadSha256!==execution.executionPayloadSha256)deny()
  return intent
}
function privateCatalogOpeningEvidence(catalog,row,scope,epoch,sequence,payloadSha256){
  return {schemaVersion:1,kind:'opening',operationId:catalog.request.operationId,datasetId:scope.datasetId,
    liveEpoch:scope.liveEpoch,checkoutFence:scope.checkoutFence,authorityEpoch:epoch,sequence,requesterUid:row.requesterUid,
    originalPayloadJson:row.payload,originalPayloadSha256:row.payloadSha256,
    executionPayloadSha256:catalog.secondaryRequest.executionPayloadSha256,movementPayloadSha256:payloadSha256}
}
export async function publishPrimaryCatalog(options,request){
  if(!exactShape(request,['envelope','payload','signature'])||typeof request.payload!=='string'||
    Buffer.byteLength(request.payload,'utf8')>120000)deny()
  const uid=await verifiedUid(options),envelope=request.envelope
  authorityProofBytes(envelope)
  const payloadBytes=Buffer.from(request.payload,'utf8')
  return options.db.runTransaction(async tx=>{
    const {authorityRef,authority,shop,member}=await readAuthorizedPrimaryPublication(tx,options.db,options.config,{
      authenticatedUid:uid,envelope,payloadBytes,signature:request.signature})
    let catalog
    try{catalog=validatePrimaryCatalog(request.payload,envelope,member)}catch{deny()}
    const scope=envelope.scope,id=envelope.operationId,operationRef=shop.collection('stockOperations').doc(id)
    const commitRef=shop.collection('primaryStockCommits').doc(id),generation=shop.collection('liveGenerations').doc(scope.liveEpoch)
    const catalogResultRef=generation.collection('results').doc(id)
    const confirmation={outcome:'confirmed',operationId:id,sequence:envelope.sequence,payloadSha256:envelope.payloadSha256}
    const evidence={schemaVersion:1,datasetId:scope.datasetId,liveEpoch:scope.liveEpoch,checkoutFence:scope.checkoutFence,
      authorityEpoch:envelope.authorityEpoch,installationId:envelope.installationId,actorUid:uid,...confirmation}
    const requestRef=shop.collection('primaryStockRequests').doc(id),privateRef=shop.collection('primaryStockPrivateCosts').doc(id)
    const [committed,prior,otherSale,priorCatalog,stockRequest,checkoutRequest,cartRequest,privateSnap]=await tx.getAll(commitRef,operationRef,
      shop.collection('sales').doc(id),catalogResultRef,requestRef,shop.collection('primaryCheckoutRequests').doc(id),
      shop.collection('primaryCheckoutCartRequests').doc(id),privateRef)
    if(otherSale.exists||checkoutRequest.exists||cartRequest.exists)changed()
    const mediated=Boolean(catalog.secondaryRequest),row=stockRequest.data()
    let intent=null,queueRef=null,privateEvidence=null
    if(mediated){
      if(!sameRequestScope(row,scope,envelope.authorityEpoch)||row.requestId!==id||
        row.claimedInstallationId!==authority.primaryInstallationId)deny()
      intent=matchesCatalogIntent(catalog,row)
      if(catalog.kind==='opening'&&Object.hasOwn(intent,'unitCostRupees'))privateEvidence=privateCatalogOpeningEvidence(catalog,row,scope,
        envelope.authorityEpoch,envelope.sequence,envelope.payloadSha256)
      queueRef=shop.collection('primaryStockQueue').doc(String(envelope.authorityEpoch)).collection('requests').doc(id)
    }else if(stockRequest.exists)changed()
    if(committed.exists){
      const original=committed.data(),receipt=prior.data(),result=priorCatalog.data()
      if(!exactShape(original,Object.keys(evidence))||Object.keys(evidence).some(key=>original[key]!==evidence[key])||
        envelope.sequence>authority.lastConfirmedSequence||receipt?.primaryPayloadJson!==request.payload||
        receipt?.payloadSha256!==envelope.payloadSha256||receipt?.actorUid!==catalog.request.actorUid||receipt?.kind!==catalog.kind||
        result?.status!=='applied'||result.actorUid!==catalog.request.actorUid||result.requestDigest!==digest(catalog.request)||
        receipt?.privateCostIncluded!==Boolean(privateEvidence)||privateSnap.exists!==Boolean(privateEvidence)||
        privateEvidence&&canonical(privateSnap.data())!==canonical(privateEvidence)||
        (mediated&&(receipt.executorUid!==uid||receipt.requestId!==id||row.state!=='confirmed'||
          row.confirmationSha256!==envelope.payloadSha256||row.sequence!==envelope.sequence)))changed()
      return confirmation
    }
    // A legacy terminal result cannot be used to manufacture a new ordered stock event.
    if(prior.exists||priorCatalog.exists||privateSnap.exists||envelope.sequence!==authority.lastConfirmedSequence+1)changed()
    if(mediated){
      if(row.state!=='claimed')changed()
      const requester=(await tx.get(shop.collection('members').doc(row.requesterUid))).data()
      if(!canStockIntent(requester,intent))deny()
    }
    const balanceRef=shop.collection('stockBalances').doc(catalog.productId)
    const headRef=generation.collection('publicHeads').doc('products-'+catalog.productId)
    const [balanceSnapshot,productSnapshot]=await tx.getAll(balanceRef,headRef)
    let before='0',after='0'
    if(catalog.kind==='opening'){
      if(balanceSnapshot.exists||productSnapshot.exists)changed()
      after=catalog.opening.quantity
    }else{
      const balance=balanceSnapshot.data(),product=productSnapshot.data()
      if(!exactShape(balance,['schemaVersion','datasetId','liveEpoch','authorityEpoch','onHand','revision','operationId'])||
        balance.schemaVersion!==1||balance.datasetId!==scope.datasetId||balance.liveEpoch!==scope.liveEpoch||
        (!positive(balance.authorityEpoch)||balance.authorityEpoch>envelope.authorityEpoch)||!uuid(balance.operationId)||
        !nonnegative(balance.revision)||balance.revision>authority.lastConfirmedSequence||
        !product||typeof product.deleted!=='boolean'||typeof product.fields?.archived!=='boolean'||
        product.fields.sku!=='BP-'+catalog.productId.toUpperCase())changed()
      try{decimal(balance.onHand)}catch{changed()}
      if(catalog.kind==='restore'?!product.deleted:product.deleted)changed()
      if(catalog.kind==='archive'&&(product.fields.archived||balance.onHand!=='0'))changed()
      before=after=balance.onHand
    }
    const result=await processAuthorizedPrimaryCatalog(tx,options.db,scope.shopId,catalog.request,
      privateEvidence?intent.unitCostRupees:undefined)
    // A dependency wait or superseded lifecycle must not consume the primary
    // sequence. Throwing rolls back even the catalog result written by its
    // processor, allowing the exact original signed operation to retry.
    if(result.status!=='applied')throw new Error(result.status?.startsWith('waiting-')?'authority-catalog-waiting':'authority-session-changed')
    if(catalog.kind==='opening'){
      tx.create(balanceRef,{schemaVersion:1,datasetId:scope.datasetId,liveEpoch:scope.liveEpoch,authorityEpoch:envelope.authorityEpoch,
        onHand:after,revision:envelope.sequence,operationId:id})
    }else tx.update(balanceRef,{authorityEpoch:envelope.authorityEpoch,revision:envelope.sequence,operationId:id})
    // Retain the existing public opening evidence shape for the separately
    // authorized immutable Admin opening-cost metadata. The exact signed
    // payload is separately retained for idempotency and audit.
    const payloadJson=catalog.kind==='opening'?canonical({kind:'opening',quantity:catalog.opening.quantity,
      recordedAtMillis:catalog.opening.recordedAtMillis}):request.payload
    tx.create(operationRef,{schemaVersion:1,actorUid:catalog.request.actorUid,...(mediated?{executorUid:uid,requestId:id}:{}),
      datasetId:scope.datasetId,liveEpoch:scope.liveEpoch,
      authorityEpoch:envelope.authorityEpoch,sequence:envelope.sequence,operationId:id,productId:catalog.productId,
      kind:catalog.kind,outcome:'confirmed',payloadSha256:envelope.payloadSha256,payloadJson,primaryPayloadJson:request.payload,
      privateCostIncluded:Boolean(privateEvidence),quantity:catalog.kind==='opening'?after:'0',
      beforeBalance:before,resultBalance:after,resultRevision:envelope.sequence})
    if(privateEvidence)tx.create(privateRef,privateEvidence)
    if(mediated){
      tx.update(requestRef,{state:'confirmed',confirmationSha256:envelope.payloadSha256,sequence:envelope.sequence})
      tx.delete(queueRef)
    }
    tx.create(commitRef,evidence)
    writeProjectionEvent(tx,shop,evidence,catalog.kind,[{productId:catalog.productId,before,after}])
    tx.update(authorityRef,{lastConfirmedSequence:envelope.sequence})
    return confirmation
  })
}

/** Separate domain from stock proof. A secondary may submit its own intent,
 * but only the selected primary can claim or reject it. No command here writes
 * stock or consumes a ledger sequence. */
export function secondaryRequestProofBytes(envelope){
  if(!exactShape(envelope,['action','scope','authorityEpoch','installationId','actorUid','requestId','payloadSha256'])||
    !['submit','status','claim','cancel','reject','list'].includes(envelope.action)||!validScope(envelope.scope)||
    !positive(envelope.authorityEpoch)||!hashHex(envelope.installationId)||!userId(envelope.actorUid)||
    !uuid(envelope.requestId)||!hashHex(envelope.payloadSha256))deny()
  const s=envelope.scope
  return Buffer.from(JSON.stringify(['bikepart-secondary-checkout-request-v1',envelope.action,s.projectId,s.shopId,
    s.datasetId,s.liveEpoch,s.checkoutFence,envelope.authorityEpoch,envelope.installationId,envelope.actorUid,
    envelope.requestId,envelope.payloadSha256]),'utf8')
}
const secondaryRequestRejectionReasons=new Set(['insufficient-stock','product-unavailable','cart-already-sold','cart-changed','permission-denied'])
const MAX_SECONDARY_REQUEST_BYTES=64000

function validateSecondaryCart(raw){
  let cart
  try{cart=JSON.parse(raw)}catch{deny()}
  if(!exactShape(cart,['schemaVersion','cartId','cartNumber','editVersion','originDeviceId','originLabel','customer',
    'customerPhone','customerAddress','cashRupees','lines',...(cart&&Object.hasOwn(cart,'draftDisplay')?['draftDisplay']:[])])||cart.schemaVersion!==1||!uuid(cart.cartId)||
    !uuid(cart.originDeviceId)||!Array.isArray(cart.lines)||!cart.lines.length||cart.lines.length>200)deny()
  const text=(v,max)=>typeof v==='string'&&Buffer.byteLength(v,'utf8')<=max&&!v.includes('\0')
  if(!text(cart.customer,512)||!text(cart.customerPhone,128)||!text(cart.customerAddress,512)||!text(cart.originLabel,512))deny()
  if(Object.hasOwn(cart,'draftDisplay')){
    const d=cart.draftDisplay
    if(!exactShape(d,['version','day','ordinal'])||d.version!==1||typeof d.day!=='string'||!/^\d{4}-\d{2}-\d{2}$/.test(d.day)||
      !Number.isFinite(Date.parse(d.day+'T00:00:00Z'))||new Date(d.day+'T00:00:00Z').toISOString().slice(0,10)!==d.day||
      decimal(d.ordinal)<1n||decimal(d.ordinal)>=9223372036854775807n)deny()
  }
  if(decimal(cart.cartNumber)<1n)deny()
  decimal(cart.editVersion)
  let total=0n,previous=''
  for(const line of cart.lines){
    if(!exactShape(line,['productId','quantity','quotedPriceRupees'])||!uuid(line.productId)||line.productId<=previous||
      decimal(line.quantity)<1n)deny()
    previous=line.productId
    total+=decimal(line.quantity)*decimal(line.quotedPriceRupees)
    if(total>9223372036854775807n)deny()
  }
  if(decimal(cart.cashRupees)<total)deny()
  return cart
}
function requestResult(row,includePayload=false){
  return {requestId:row.requestId,cartId:row.cartId,state:row.state,authorityEpoch:row.authorityEpoch,
    payloadSha256:row.payloadSha256,...(row.rejectionReason?{rejectionReason:row.rejectionReason}:{}),
    ...(row.receiptSha256?{receiptSha256:row.receiptSha256}:{}),
    ...(includePayload?{payload:row.payload,cashierUid:row.cashierUid,originInstallationId:row.originInstallationId}:{})}
}
// A bounded, append-only sequence index avoids listing or scanning the
// entire inventory on every follower sync. This projection carries no PII,
// buying price, cashier or raw signed payload.
function projectionRef(shop,sequence){
  return shop.collection('primaryStockProjectionFeed').doc(String(sequence).padStart(16,'0'))
}
function writeProjectionEvent(tx,shop,evidence,kind,stock){
  const {datasetId,liveEpoch,checkoutFence,authorityEpoch,sequence,operationId,payloadSha256}=evidence
  tx.create(projectionRef(shop,sequence),{schemaVersion:1,datasetId,liveEpoch,checkoutFence,
    authorityEpoch,sequence,operationId,payloadSha256,kind,stock})
  writeCheckoutWake(tx,shop,evidence,authorityEpoch)
}
/** Server-authenticated follower read. Events are historical; heads are the
 * current absolute balances, read in the same transaction. Never send private
 * sales/customer/stock-cost data in this shop-wide read model. */
export async function readPrimaryProjectionPage(options,request){
  if(!exactShape(request,['scope','authorityEpoch','afterSequence','limit'])||!validScope(request.scope)||
    !positive(request.authorityEpoch)||!nonnegative(request.afterSequence)||!positive(request.limit)||request.limit>20)deny()
  const uid=await verifiedUid(options),scope=request.scope,shop=shopFor(options,scope)
  return options.db.runTransaction(async tx=>{
    const [live,member,authoritySnap]=await tx.getAll(shop.collection('sync').doc('live'),
      shop.collection('members').doc(uid),shop.collection('checkoutAuthority').doc('current'))
    requireAuthorityScope(options.config,live.data(),scope)
    requireActiveMember(member.data())
    const authority=authoritySnap.data(),epoch=request.authorityEpoch,after=request.afterSequence
    if(authority?.schemaVersion!==1||!['active','draining','preparing'].includes(authority.state)||authority.datasetId!==scope.datasetId||
      authority.liveEpoch!==scope.liveEpoch||authority.authorityEpoch!==epoch||!nonnegative(authority.lastConfirmedSequence)||
      after>authority.lastConfirmedSequence)changed()
    if(authority.state==='preparing')await requireReplacementBaseline(tx,shop,scope,authority)
    const through=Math.min(authority.lastConfirmedSequence,after+request.limit)
    const refs=Array.from({length:through-after},(_,i)=>projectionRef(shop,after+i+1))
    const snapshots=refs.length?await tx.getAll(...refs):[]
    const entries=[],affected=new Map()
    let previousEpoch=0
    for(let i=0;i<snapshots.length;i++){
      const e=snapshots[i].data()
      if(!exactShape(e,['schemaVersion','datasetId','liveEpoch','checkoutFence','authorityEpoch','sequence','operationId',
        'payloadSha256','kind','stock'])||e.schemaVersion!==1||e.datasetId!==scope.datasetId||e.liveEpoch!==scope.liveEpoch||
        e.checkoutFence!==scope.checkoutFence||!positive(e.authorityEpoch)||e.authorityEpoch>epoch||e.authorityEpoch<previousEpoch||e.sequence!==after+i+1||
        !uuid(e.operationId)||!hashHex(e.payloadSha256)||!['sale','arrival','correction','opening','archive','delete','restore'].includes(e.kind)||
        !Array.isArray(e.stock)||e.stock.length<1||e.stock.length>200)changed()
      previousEpoch=e.authorityEpoch
      const ids=new Set()
      for(const line of e.stock){
        if(!exactShape(line,['productId','before','after'])||!uuid(line.productId)||ids.has(line.productId))changed()
        ids.add(line.productId);decimal(line.before);decimal(line.after)
      }
      const count=new Set([...affected.keys(),...ids]).size
      if(count>200)break
      entries.push(e)
      for(const line of e.stock)affected.set(line.productId,{sequence:e.sequence,authorityEpoch:e.authorityEpoch,operationId:e.operationId,onHand:line.after})
    }
    if(refs.length&&!entries.length)changed()
    const ids=[...affected.keys()].sort(),headRefs=ids.map(id=>shop.collection('stockBalances').doc(id))
    const heads=headRefs.length?await tx.getAll(...headRefs):[]
    const stockHeads=heads.map((snap,i)=>{
      const head=snap.data(),expected=affected.get(ids[i])
      if(!exactShape(head,['schemaVersion','datasetId','liveEpoch','authorityEpoch','onHand','revision','operationId'])||
        head.schemaVersion!==1||head.datasetId!==scope.datasetId||head.liveEpoch!==scope.liveEpoch||!positive(head.authorityEpoch)||head.authorityEpoch>epoch||head.authorityEpoch<expected.authorityEpoch||
        !positive(head.revision)||head.revision<expected.sequence||head.revision>authority.lastConfirmedSequence||!uuid(head.operationId)||
        (head.revision===expected.sequence&&(head.authorityEpoch!==expected.authorityEpoch||head.operationId!==expected.operationId||head.onHand!==expected.onHand)))changed()
      decimal(head.onHand)
      return {productId:ids[i],...head,authorityEpoch:epoch}
    })
    return {authorityEpoch:epoch,afterSequence:after,nextSequence:after+entries.length,lastConfirmedSequence:authority.lastConfirmedSequence,
      entries:entries.map(e=>({sequence:e.sequence,operationId:e.operationId,productIds:e.stock.map(line=>line.productId)})),stockHeads}
  })
}

/** Fresh follower bootstrap reads current heads by product ID, not 50k
 * individual historical events. Capture a starting authority sequence T and
 * retain it through every page. Products created after T that sort before the
 * cursor are caught by incremental feed after T, while lifecycle never deletes
 * a pre-T stock head. This is a read-only follower snapshot, not a grant. */
export async function readPrimaryStockSnapshotPage(options,request){
  if(!exactShape(request,['scope','authorityEpoch','snapshotSequence','afterProductId','limit'])||
    !validScope(request.scope)||!positive(request.authorityEpoch)||!positive(request.limit)||request.limit>200||
    (request.snapshotSequence===null?request.afterProductId!==null:
      !nonnegative(request.snapshotSequence)||!uuid(request.afterProductId)))deny()
  const uid=await verifiedUid(options),scope=request.scope,shop=shopFor(options,scope)
  return options.db.runTransaction(async tx=>{
    const [live,member,authoritySnap]=await tx.getAll(shop.collection('sync').doc('live'),
      shop.collection('members').doc(uid),shop.collection('checkoutAuthority').doc('current'))
    requireAuthorityScope(options.config,live.data(),scope);requireActiveMember(member.data())
    const authority=authoritySnap.data(),epoch=request.authorityEpoch
    if(authority?.schemaVersion!==1||!['active','draining','preparing'].includes(authority.state)||authority.datasetId!==scope.datasetId||
      authority.liveEpoch!==scope.liveEpoch||authority.authorityEpoch!==epoch||!nonnegative(authority.lastConfirmedSequence))changed()
    if(authority.state==='preparing')await requireReplacementBaseline(tx,shop,scope,authority)
    const start=request.snapshotSequence??authority.lastConfirmedSequence
    if(start>authority.lastConfirmedSequence)changed()
    let query=shop.collection('stockBalances').orderBy('__name__')
    if(request.afterProductId!==null)query=query.startAfter(request.afterProductId)
    const page=await tx.get(query.limit(request.limit+1)),docs=page.docs.slice(0,request.limit)
    if(request.afterProductId===null&&!docs.length&&start!==0)changed()
    let previous=request.afterProductId
    const stockHeads=docs.map(snap=>{
      const productId=snap.id??snap.ref.path.split('/').at(-1),head=snap.data()
      if(!uuid(productId)||(previous!==null&&productId<=previous)||
        !exactShape(head,['schemaVersion','datasetId','liveEpoch','authorityEpoch','onHand','revision','operationId'])||
        head.schemaVersion!==1||head.datasetId!==scope.datasetId||head.liveEpoch!==scope.liveEpoch||
        !positive(head.authorityEpoch)||head.authorityEpoch>epoch||!positive(head.revision)||head.revision>authority.lastConfirmedSequence||!uuid(head.operationId))changed()
      decimal(head.onHand);previous=productId
      return {productId,...head,authorityEpoch:epoch}
    })
    return {authorityEpoch:epoch,snapshotSequence:start,lastConfirmedSequence:authority.lastConfirmedSequence,
      afterProductId:request.afterProductId,nextProductId:previous,done:page.docs.length<=request.limit,stockHeads}
  })
}

/** Separate permission-scoped immutable history. The public stock feed
 * remains free of receipt/cashier/cost details. Changing accounts or role
 * invalidates the audience cursor; never reuse hidden-history progress. */
export async function readPrimaryHistoryPage(options,request){
  if(!exactShape(request,['scope','authorityEpoch','afterSequence','limit','audienceKey'])||!validScope(request.scope)||
    !positive(request.authorityEpoch)||!nonnegative(request.afterSequence)||!positive(request.limit)||request.limit>20||
    (request.audienceKey===null?request.afterSequence!==0:!hashHex(request.audienceKey)))deny()
  const uid=await verifiedUid(options),scope=request.scope,shop=shopFor(options,scope)
  return options.db.runTransaction(async tx=>{
    const [live,memberSnap,authoritySnap]=await tx.getAll(shop.collection('sync').doc('live'),
      shop.collection('members').doc(uid),shop.collection('checkoutAuthority').doc('current'))
    requireAuthorityScope(options.config,live.data(),scope)
    const member=memberSnap.data();requireActiveMember(member)
    const status=authoritySnap.data(),epoch=request.authorityEpoch,after=request.afterSequence
    if(status?.schemaVersion!==1||!['active','draining','preparing'].includes(status.state)||status.datasetId!==scope.datasetId||
      status.liveEpoch!==scope.liveEpoch||status.authorityEpoch!==epoch||!nonnegative(status.lastConfirmedSequence)||
      after>status.lastConfirmedSequence)changed()
    if(status.state==='preparing')await requireReplacementBaseline(tx,shop,scope,status)
    // Match the effective Android ShopPermission grants; unknown names
    // (including old empty placeholders) do not grant data access.
    const knownPermissions=new Set(['editProducts','receiveStock','correctStock','checkout','readSales'])
    const granted=[...new Set(member.permissions.filter(permission=>knownPermissions.has(permission)))].sort()
    const audienceKey=createHash('sha256').update(canonical({uid,role:member.role,permissions:granted})).digest('hex')
    if(request.audienceKey!==null&&request.audienceKey!==audienceKey)changed()
    const end=Math.min(status.lastConfirmedSequence,after+request.limit)
    const refs=Array.from({length:end-after},(_,i)=>projectionRef(shop,after+i+1))
    const events=refs.length?await tx.getAll(...refs):[]
    const entries=[]
    let encodedBytes=0,previousEpoch=0
    for(let i=0;i<events.length;i++){
      const e=events[i].data(),sequence=after+i+1
      if(!e||e.schemaVersion!==1||e.datasetId!==scope.datasetId||e.liveEpoch!==scope.liveEpoch||
        e.checkoutFence!==scope.checkoutFence||!positive(e.authorityEpoch)||e.authorityEpoch>epoch||e.authorityEpoch<previousEpoch||e.sequence!==sequence||
        !uuid(e.operationId)||!hashHex(e.payloadSha256)||!['sale','arrival','correction','opening','archive','delete','restore'].includes(e.kind))changed()
      previousEpoch=e.authorityEpoch
      let entry={sequence,authorityEpoch:e.authorityEpoch,kind:'catalog'}
      if(e.kind==='sale'||e.kind==='arrival'||e.kind==='correction'){
        const original=(await tx.get(shop.collection(e.kind==='sale'?'sales':'stockOperations').doc(e.operationId))).data()
        if(!original||original.schemaVersion!==1||original.datasetId!==scope.datasetId||original.liveEpoch!==scope.liveEpoch||
          original.authorityEpoch!==e.authorityEpoch||original.sequence!==sequence||original.operationId!==e.operationId||
          original.outcome!=='confirmed'||original.payloadSha256!==e.payloadSha256||typeof original.payloadJson!=='string'||
          createHash('sha256').update(original.payloadJson,'utf8').digest('hex')!==e.payloadSha256)changed()
        if(e.kind==='sale'){
          const canRead=member.role==='admin'||member.permissions.includes('readSales')
          const own=original.actorUid===uid&&(member.role==='admin'||member.role==='owner'||member.permissions.includes('checkout'))
          entry=canRead||own?{sequence,authorityEpoch:e.authorityEpoch,kind:'sale',operationId:e.operationId,payload:original.payloadJson,
            payloadSha256:e.payloadSha256}:{sequence,authorityEpoch:e.authorityEpoch,kind:'hidden'}
        }else{
          const raw=JSON.parse(original.payloadJson)
          if(raw.kind!==e.kind||raw.operationId!==e.operationId||raw.productId!==original.productId||
            !uuid(raw.productId)||!Array.isArray(e.stock)||e.stock.length!==1||
            e.stock[0].productId!==raw.productId||e.stock[0].before!==raw.before||e.stock[0].after!==raw.after)changed()
          // An Admin can read the exact separately retained original cost;
          // non-Admin history never even loads the private evidence document.
          let unitCost
          if(member.role==='admin'&&e.kind==='arrival'){
            if(original.privateCostSeparate===true){
              if(original.privateCostIncluded!==true||Object.hasOwn(raw,'unitCostRupees'))changed()
              const privateDoc=(await tx.get(shop.collection('primaryStockPrivateCosts').doc(e.operationId))).data()
              unitCost=verifiedPrivateArrivalCost(privateDoc,raw,scope,e.authorityEpoch,sequence,e.payloadSha256)
            }else if(Object.hasOwn(raw,'unitCostRupees')){
              if(original.privateCostIncluded!==true)changed()
              unitCost=raw.unitCostRupees
            }else if(original.privateCostIncluded===true)changed()
          }
          // Do not return the original actor or private cost to other users.
          const clean={schemaVersion:1,kind:e.kind,operationId:e.operationId,productId:raw.productId,
            quantity:raw.quantity,before:raw.before,after:raw.after,recordedAt:raw.recordedAt,
            ...(e.kind==='correction'?{correctionKind:raw.correctionKind,reason:raw.reason}:{}),
            ...(unitCost!==undefined?{unitCostRupees:unitCost}:{})}
          const payload=JSON.stringify(clean)
          entry={sequence,authorityEpoch:e.authorityEpoch,kind:e.kind,operationId:e.operationId,payload,
            payloadSha256:createHash('sha256').update(payload,'utf8').digest('hex')}
        }
      }
      const size=Buffer.byteLength(JSON.stringify(entry),'utf8')+1
      if(encodedBytes+size>1_000_000){
        if(!entries.length)changed()
        break
      }
      entries.push(entry);encodedBytes+=size
    }
    return {authorityEpoch:epoch,audienceKey,afterSequence:after,nextSequence:after+entries.length,
      lastConfirmedSequence:status.lastConfirmedSequence,entries}
  })
}

/** A rejection reason alone is not proof that the shared cart sold. Read
 * the immutable server terminal and receipt commit in the same transaction;
 * return only non-PII evidence, not another cashier's receipt. */
async function verifiedAlreadySoldTerminal(tx,shop,row,scope,authority){
  const [terminalSnap,saleSnap,commitSnap]=await tx.getAll(shop.collection('primaryCartTerminals').doc(row.cartId),
    shop.collection('sales').doc(row.cartId),shop.collection('primaryStockCommits').doc(row.cartId))
  const terminal=terminalSnap.data(),sale=saleSnap.data(),commit=commitSnap.data()
  if(!terminal||terminal.schemaVersion!==1||terminal.cartId!==row.cartId||terminal.saleId!==row.cartId||
    terminal.datasetId!==scope.datasetId||terminal.liveEpoch!==scope.liveEpoch||!positive(terminal.authorityEpoch)||terminal.authorityEpoch>row.authorityEpoch||
    !hashHex(terminal.payloadSha256)||!sale||sale.schemaVersion!==1||sale.operationId!==row.cartId||
    sale.outcome!=='confirmed'||sale.actorUid!==terminal.actorUid||sale.datasetId!==scope.datasetId||
    sale.liveEpoch!==scope.liveEpoch||sale.authorityEpoch!==terminal.authorityEpoch||sale.payloadSha256!==terminal.payloadSha256||
    !positive(sale.sequence)||sale.sequence>authority.lastConfirmedSequence||typeof sale.payloadJson!=='string'||
    createHash('sha256').update(sale.payloadJson,'utf8').digest('hex')!==sale.payloadSha256||
    !commit||commit.schemaVersion!==1||commit.operationId!==row.cartId||commit.outcome!=='confirmed'||
    commit.datasetId!==scope.datasetId||commit.liveEpoch!==scope.liveEpoch||commit.checkoutFence!==scope.checkoutFence||
    commit.authorityEpoch!==terminal.authorityEpoch||commit.sequence!==sale.sequence||commit.payloadSha256!==sale.payloadSha256)changed()
  return {saleId:row.cartId,sequence:sale.sequence,payloadSha256:sale.payloadSha256}
}
function sameRequestScope(row,scope,epoch){
  return row?.schemaVersion===1&&row.datasetId===scope.datasetId&&row.liveEpoch===scope.liveEpoch&&
    row.checkoutFence===scope.checkoutFence&&row.authorityEpoch===epoch
}

/** Historical request queries are origin-only. Old epochs cannot submit,
 * claim, cancel or publish. Even the new primary may not impersonate the
 * previous executor when reading an old cashier's request. */
function historicalRequestStatus(authority,scope,epoch,action){
  if(authority?.schemaVersion!==1||authority.datasetId!==scope.datasetId||authority.liveEpoch!==scope.liveEpoch||
    !positive(authority.authorityEpoch)||epoch>authority.authorityEpoch||!nonnegative(authority.lastConfirmedSequence)||
    !['preparing','active','draining','retired','recovery-required'].includes(authority.state))changed()
  const historical=epoch!==authority.authorityEpoch||!['active','draining'].includes(authority.state)
  if(historical&&action!=='status')changed()
  return historical
}
function requireHistoricalTerminal(row,authority,epoch){
  if((epoch<authority.authorityEpoch||authority.state==='retired')&&!['confirmed','cancelled','rejected'].includes(row.state))changed()
}

/** All transitions are transactional. A pending request has no stock effect;
 * a claim is never released by a timer or by the secondary, because Room may
 * already hold the only committed receipt. Terminal results remain immutable. */
export async function processSecondaryCheckoutRequest(options,request){
  if(!exactShape(request,['envelope','payload','signature'])||typeof request.payload!=='string'||
    Buffer.byteLength(request.payload,'utf8')>MAX_SECONDARY_REQUEST_BYTES)deny()
  const uid=await verifiedUid(options),envelope=request.envelope
  const proof=secondaryRequestProofBytes(envelope),scope=envelope.scope,action=envelope.action
  if(uid!==envelope.actorUid||createHash('sha256').update(request.payload,'utf8').digest('hex')!==envelope.payloadSha256)deny()
  const statusProof=action==='status'&&request.payload!==''
  const cart=action==='submit'||statusProof?validateSecondaryCart(request.payload):null
  if(action==='reject'?!secondaryRequestRejectionReasons.has(request.payload):action!=='submit'&&!statusProof&&request.payload!=='')deny()
  const shop=shopFor(options,scope),requestRef=shop.collection('primaryCheckoutRequests').doc(envelope.requestId)
  return options.db.runTransaction(async tx=>{
    const [live,member,authoritySnap,deviceSnap,stored]=await tx.getAll(shop.collection('sync').doc('live'),
      shop.collection('members').doc(uid),shop.collection('checkoutAuthority').doc('current'),
      shop.collection('checkoutInstallations').doc(envelope.installationId),requestRef)
    const authority=authoritySnap.data(),row=stored.data(),device=deviceSnap.data()
    requireAuthorityScope(options.config,live.data(),scope)
    requireCheckoutMember(member.data())
    const historical=historicalRequestStatus(authority,scope,envelope.authorityEpoch,action)
    const isPrimary=!historical&&envelope.installationId===authority.primaryInstallationId
    // Primary execution may use any current checkout-authorized user on the
    // selected phone. Other installations are bound to their enrolled actor.
    const encodedKey=isPrimary?authority.publicKeySpki:device?.publicKeySpki
    if(!isPrimary&&(device?.schemaVersion!==1||device.installationId!==envelope.installationId||
      device.enrolledUid!==uid||device.datasetId!==scope.datasetId||device.liveEpoch!==scope.liveEpoch))deny()
    const {installationId,publicKey}=readDeviceKey(encodedKey)
    if(installationId!==envelope.installationId||
      !verify('sha256',proof,{key:publicKey,dsaEncoding:'der'},decodeCanonical(request.signature,72)))deny()
    const queue=shop.collection('primaryCheckoutQueue').doc(String(envelope.authorityEpoch)).collection('requests')
    const queueRef=queue.doc(envelope.requestId)
    if(action==='list'){
      if(!isPrimary)deny()
      const pending=await tx.get(queue.limit(20))
      return {requests:pending.docs.map(doc=>{
        const entry=doc.data()
        if(!sameRequestScope(entry,scope,envelope.authorityEpoch)||!['pending','claimed'].includes(entry.state))changed()
        return requestResult(entry)
      })}
    }
    if(action==='submit'){
      if(authority.state==='draining'&&!row)changed()
      // A primary local checkout uses the signed Room ledger, not this queue.
      if(isPrimary)deny()
      // Both request IDs and cart IDs are reserved against the stock command
      // namespace. Transaction reads make concurrent reservations conflict.
      const stockReservations=await tx.getAll(...[...new Set([envelope.requestId,cart.cartId])]
        .map(id=>shop.collection('primaryStockRequests').doc(id)))
      if(stockReservations.some(snapshot=>snapshot.exists))changed()
      if(row){
        if(!sameRequestScope(row,scope,envelope.authorityEpoch)||row.cashierUid!==uid||
          row.originInstallationId!==installationId||row.payload!==request.payload||
          row.payloadSha256!==envelope.payloadSha256)changed()
        return requestResult(row)
      }
      const pointerRef=shop.collection('primaryCheckoutCartRequests').doc(cart.cartId)
      const [pointerSnap,sale,stockOp,terminal,head]=await tx.getAll(pointerRef,shop.collection('sales').doc(cart.cartId),
        shop.collection('stockOperations').doc(cart.cartId),shop.collection('primaryCartTerminals').doc(cart.cartId),
        shop.collection('liveGenerations').doc(scope.liveEpoch).collection('cartHeads').doc('carts-'+cart.cartId))
      if(sale.exists||stockOp.exists||terminal.exists){
        // The origin may have captured this exact intent before a direct or
        // earlier mediated sale won. Recover from immutable terminal evidence,
        // never manufacture another receipt or change the existing pointer.
        if(stockOp.exists||!sale.exists||!terminal.exists)changed()
        const candidate={schemaVersion:1,requestId:envelope.requestId,cartId:cart.cartId,cashierUid:uid,
          originInstallationId:installationId,datasetId:scope.datasetId,liveEpoch:scope.liveEpoch,
          checkoutFence:scope.checkoutFence,authorityEpoch:envelope.authorityEpoch,payload:request.payload,
          payloadSha256:envelope.payloadSha256,state:'rejected',rejectionReason:'cart-already-sold'}
        await verifiedAlreadySoldTerminal(tx,shop,candidate,scope,authority)
        const body=JSON.parse(sale.data().payloadJson)
        if(body.cartId!==cart.cartId||body.originDeviceId!==cart.originDeviceId||body.cartNumber!==cart.cartNumber)changed()
        tx.create(requestRef,candidate)
        writeCheckoutWake(tx,shop,scope,envelope.authorityEpoch)
        return requestResult(candidate)
      }
      if(head.exists){
        const accepted=head.data(),f=accepted.fields
        if(accepted.deleted!==false||f?.terminal!==false||f.cartId!==cart.cartId||f.number!==cart.cartNumber||
          f.customer!==cart.customer||f.editVersion!==cart.editVersion||f.originDeviceId!==cart.originDeviceId||
          f.originLabel!==cart.originLabel||canonical(f.lines)!==canonical(cart.lines))changed()
      }
      const pointer=pointerSnap.data()
      if(pointer){
        if(!positive(pointer.authorityEpoch)||pointer.authorityEpoch>envelope.authorityEpoch||
          !sameRequestScope(pointer,scope,pointer.authorityEpoch)||pointer.cartId!==cart.cartId||!uuid(pointer.requestId))changed()
        const previous=(await tx.get(shop.collection('primaryCheckoutRequests').doc(pointer.requestId))).data()
        if(!sameRequestScope(previous,scope,pointer.authorityEpoch)||previous.cartId!==cart.cartId||
          !['cancelled','rejected'].includes(previous.state)||previous.rejectionReason==='primary-lost-review'||previous.unknownOutcome===true)changed()
        if(pointer.authorityEpoch<envelope.authorityEpoch){
          const priorCart=validateSecondaryCart(previous.payload)
          if(priorCart.originDeviceId!==cart.originDeviceId||priorCart.cartNumber!==cart.cartNumber||priorCart.cartId!==cart.cartId)changed()
        }
      }
      const next={schemaVersion:1,requestId:envelope.requestId,cartId:cart.cartId,cashierUid:uid,
        originInstallationId:installationId,datasetId:scope.datasetId,liveEpoch:scope.liveEpoch,checkoutFence:scope.checkoutFence,
        authorityEpoch:envelope.authorityEpoch,payload:request.payload,payloadSha256:envelope.payloadSha256,state:'pending'}
      tx.create(requestRef,next)
      const {payload,...queueEntry}=next
      tx.create(queueRef,queueEntry)
      tx.set(pointerRef,{schemaVersion:1,cartId:cart.cartId,requestId:envelope.requestId,datasetId:scope.datasetId,
        liveEpoch:scope.liveEpoch,checkoutFence:scope.checkoutFence,authorityEpoch:envelope.authorityEpoch})
      writeCheckoutWake(tx,shop,scope,envelope.authorityEpoch)
      return requestResult(next)
    }
    if(statusProof){
      if((!historical&&authority.state!=='draining')||isPrimary)deny()
      if(!row){
        const generation=shop.collection('liveGenerations').doc(scope.liveEpoch)
        const collisions=await tx.getAll(shop.collection('primaryCheckoutCartRequests').doc(cart.cartId),
          shop.collection('sales').doc(cart.cartId),shop.collection('stockOperations').doc(cart.cartId),
          shop.collection('primaryCartTerminals').doc(cart.cartId),shop.collection('primaryStockCommits').doc(cart.cartId),
          shop.collection('primaryStockRequests').doc(envelope.requestId),generation.collection('results').doc(envelope.requestId))
        if(collisions.some(s=>s.exists))changed()
        return {requestId:envelope.requestId,cartId:cart.cartId,state:'rejected',authorityEpoch:envelope.authorityEpoch,
          payloadSha256:envelope.payloadSha256,rejectionReason:'never-admitted'}
      }
      if(row.payload!==request.payload||row.payloadSha256!==envelope.payloadSha256)changed()
    }
    if(!sameRequestScope(row,scope,envelope.authorityEpoch)||row.requestId!==envelope.requestId)changed()
    const isOrigin=row.cashierUid===uid&&row.originInstallationId===installationId
    if(action==='status'){
      if(!isOrigin&&!isPrimary||historical&&!isOrigin)deny()
      if(historical)requireHistoricalTerminal(row,authority,envelope.authorityEpoch)
      const result=requestResult(row,isPrimary)
      if(row.state==='confirmed'){
        const sale=(await tx.get(shop.collection('sales').doc(row.cartId))).data()
        if(!sale||sale.actorUid!==row.cashierUid||sale.requestId!==row.requestId||
          sale.authorityEpoch!==row.authorityEpoch||sale.datasetId!==row.datasetId||sale.liveEpoch!==row.liveEpoch||
          sale.payloadSha256!==row.receiptSha256||typeof sale.payloadJson!=='string'||
          createHash('sha256').update(sale.payloadJson,'utf8').digest('hex')!==row.receiptSha256)changed()
        if(!positive(sale.sequence)||sale.sequence>authority.lastConfirmedSequence)changed()
        const lines=JSON.parse(sale.payloadJson).lines
        if(!Array.isArray(lines)||lines.length<1||lines.length>200)changed()
        const refs=lines.map(line=>shop.collection('stockBalances').doc(line.productId))
        const stock=await tx.getAll(...refs)
        // Historical receipt balances are not today's on-hand. Return current
        // authoritative heads in the same verified status transaction.
        const heads=stock.map((snap,i)=>{
          const head=snap.data()
          if(!exactShape(head,['schemaVersion','datasetId','liveEpoch','authorityEpoch','onHand','revision','operationId'])||
            head.schemaVersion!==1||head.datasetId!==scope.datasetId||head.liveEpoch!==scope.liveEpoch||
            !positive(head.authorityEpoch)||head.authorityEpoch<sale.authorityEpoch||head.authorityEpoch>authority.authorityEpoch||!positive(head.revision)||
            head.revision<sale.sequence||head.revision>authority.lastConfirmedSequence||!uuid(head.operationId)||
            (head.revision===sale.sequence&&(head.authorityEpoch!==sale.authorityEpoch||head.operationId!==row.cartId||head.onHand!==lines[i].resultingBalance)))changed()
          decimal(head.onHand)
          // Receipt's original epoch remains unchanged; this is read-only
          // current head evidence normalized to the request's wire scope.
          return {productId:lines[i].productId,...head,authorityEpoch:row.authorityEpoch}
        })
        result.receipt={payload:sale.payloadJson,payloadSha256:sale.payloadSha256,sequence:sale.sequence,stockHeads:heads}
      }
      if(row.state==='rejected'&&row.rejectionReason==='cart-already-sold')
        result.terminal=await verifiedAlreadySoldTerminal(tx,shop,row,scope,authority)
      return result
    }
    if(action==='cancel'){
      if(!isOrigin)deny()
      if(row.state==='cancelled')return requestResult(row)
      if(row.state!=='pending')changed()
      tx.update(requestRef,{state:'cancelled'})
      tx.delete(queueRef)
      writeCheckoutWake(tx,shop,scope,envelope.authorityEpoch)
      return requestResult({...row,state:'cancelled'})
    }
    if(!isPrimary)deny()
    const pointer=(await tx.get(shop.collection('primaryCheckoutCartRequests').doc(row.cartId))).data()
    if(!sameRequestScope(pointer,scope,envelope.authorityEpoch)||pointer.requestId!==row.requestId)changed()
    if(action==='claim'){
      // Recheck original cashier permission at claim time as well as submit.
      const cashier=(await tx.get(shop.collection('members').doc(row.cashierUid))).data()
      if(row.state==='rejected'&&row.rejectionReason==='permission-denied'&&!row.claimedInstallationId)
        return requestResult(row)
      const allowed=cashier?.active===true&&['admin','owner','staff'].includes(cashier.role)&&
        Array.isArray(cashier.permissions)&&(cashier.role!=='staff'||cashier.permissions.includes('checkout'))
      if(!allowed){
        // An unclaimed request cannot have authorized local execution. It is
        // safe to terminally refuse it. Claimed evidence is never released.
        if(row.state!=='pending'||row.claimedInstallationId)deny()
        const rejected={...row,state:'rejected',rejectionReason:'permission-denied'}
        tx.update(requestRef,{state:'rejected',rejectionReason:'permission-denied'})
        tx.delete(queueRef)
        writeCheckoutWake(tx,shop,scope,envelope.authorityEpoch)
        return requestResult(rejected)
      }
      if(row.state==='claimed'&&row.claimedInstallationId===installationId)return requestResult(row,true)
      if(row.state!=='pending')changed()
      tx.update(requestRef,{state:'claimed',claimedInstallationId:installationId})
      tx.update(queueRef,{state:'claimed'})
      writeCheckoutWake(tx,shop,scope,envelope.authorityEpoch)
      return requestResult({...row,state:'claimed',claimedInstallationId:installationId},true)
    }
    if(action==='reject'){
      if(row.state==='rejected'&&row.rejectionReason===request.payload)return requestResult(row)
      if(row.state!=='claimed'||row.claimedInstallationId!==installationId)changed()
      if(request.payload==='cart-already-sold')await verifiedAlreadySoldTerminal(tx,shop,row,scope,authority)
      // The primary processor must persist a definitive local rejection before
      // calling this command. Never use it after a local commit/unknown outcome.
      tx.update(requestRef,{state:'rejected',rejectionReason:request.payload})
      tx.delete(queueRef)
      writeCheckoutWake(tx,shop,scope,envelope.authorityEpoch)
      return requestResult({...row,state:'rejected',rejectionReason:request.payload})
    }
    deny()
  })
}

/** Independent domain: a checkout signature cannot authorize an inventory
 * command even when the signed envelope fields happen to match. */
export function secondaryStockRequestProofBytes(envelope){
  secondaryRequestProofBytes(envelope) // strict shared field/identifier checks
  const s=envelope.scope
  return Buffer.from(JSON.stringify(['bikepart-secondary-stock-request-v1',envelope.action,s.projectId,s.shopId,
    s.datasetId,s.liveEpoch,s.checkoutFence,envelope.authorityEpoch,envelope.installationId,envelope.actorUid,
    envelope.requestId,envelope.payloadSha256]),'utf8')
}
const stockRequestRejectionReasons=new Set(['stock-changed','insufficient-stock','product-unavailable','permission-denied'])
function validateSecondaryStockIntent(raw,requestId){
  let body
  try{body=JSON.parse(raw)}catch{deny()}
  if(body?.kind==='opening'){
    const keys=['schemaVersion','kind','operationId','productId','catalog']
    if(!exactShape(body,Object.hasOwn(body,'unitCostRupees')?[...keys,'unitCostRupees']:keys)||
      body.schemaVersion!==1||body.operationId!==requestId||body.productId!==requestId)deny()
    const catalog=validateRequest(body.catalog),product=catalog.changes.find(c=>c.recordKey==='products-'+requestId)
    if(catalog.kind!=='create-product'||catalog.operationId!==requestId||!product||
      catalog.changes.some(c=>c.audience!=='public')||
      (product.fields.categoryAttributes.historicalAttributes??[]).length!==0)deny()
    // A product opening does not create or rewrite shared category/fitment
    // metadata. Its additional records are only this product's custom fields.
    const definitions=new Set(catalog.changes.filter(c=>c.recordKey.startsWith('attributes-')).map(c=>c.recordKey.slice('attributes-'.length)))
    for(const c of catalog.changes){
      if(c===product)continue
      if(c.recordKey.startsWith('attributes-')){
        if(c.fields.owner.productId!==requestId)deny()
      }else if(c.recordKey.startsWith('options-')){
        if(!definitions.has(c.fields.definitionId))deny()
      }else deny()
    }
    if(Object.hasOwn(body,'unitCostRupees')&&decimal(product.fields.openingStock.quantity)*decimal(body.unitCostRupees)>9223372036854775807n)deny()
    return body
  }
  if(!['arrival','correction'].includes(body?.kind)&&!catalogLifecycleKind(body?.kind))deny()
  if(catalogLifecycleKind(body.kind)){
    if(!exactShape(body,['schemaVersion','kind','operationId','productId'])||body.schemaVersion!==1||
      body.operationId!==requestId||!uuid(body.productId))deny()
    return body
  }
  const common=['schemaVersion','kind','operationId','productId','quantity']
  const fields=body.kind==='arrival'?[...common,...(Object.hasOwn(body,'unitCostRupees')?['unitCostRupees']:[]),
    ...(Object.hasOwn(body,'costStamp')?['costStamp']:[])]:[...common,'expectedBalance','correctionKind','reason']
  if(!exactShape(body,fields)||body.schemaVersion!==1||body.operationId!==requestId||!uuid(body.productId))deny()
  const q=decimal(body.quantity)
  if(body.kind==='arrival'){
    if(q===0n||Object.hasOwn(body,'unitCostRupees')&&q*decimal(body.unitCostRupees)>9223372036854775807n)deny()
    if(Object.hasOwn(body,'costStamp')){
      if(!Object.hasOwn(body,'unitCostRupees')||!exactShape(body.costStamp,['editedAtMillis','counter'])||
        decimal(body.costStamp.editedAtMillis)>BigInt(Date.now())+300000n)deny()
      decimal(body.costStamp.counter)
    }
  }else{
    const expected=decimal(body.expectedBalance)
    if(!['PhysicalCount','Damage','Loss'].includes(body.correctionKind)||typeof body.reason!=='string'||
      body.reason.trim()!==body.reason||!body.reason.length||Buffer.byteLength(body.reason,'utf8')>4096||body.reason.includes('\0')||
      (body.correctionKind!=='PhysicalCount'&&(q===0n||q>expected)))deny()
  }
  return body
}
function canExecuteStockIntent(member,body){
  if(member?.active!==true||!['admin','owner','staff'].includes(member.role)||!Array.isArray(member.permissions))return false
  if(body.kind==='restore')return member.role==='admin'
  const permission=catalogLifecycleKind(body.kind)||body.kind==='opening'?'editProducts':body.kind==='arrival'?'receiveStock':'correctStock'
  return member.role==='admin'||member.permissions.includes(permission)
}
function canStockIntent(member,body){
  return canExecuteStockIntent(member,body)&&(!Object.hasOwn(body,'unitCostRupees')||member.role==='admin')
}
/** All primary executors receive the same immutable public command, even if
 * an Admin signs in after a claim. The original Admin request stays private. */
function stockExecutionPayload(row){
  if(typeof row.payload!=='string'||createHash('sha256').update(row.payload,'utf8').digest('hex')!==row.payloadSha256)deny()
  const intent=validateSecondaryStockIntent(row.payload,row.requestId)
  if(!Object.hasOwn(intent,'unitCostRupees'))return {payload:row.payload}
  const {unitCostRupees,costStamp,...publicIntent}=intent,payload=JSON.stringify(publicIntent)
  return {payload,executionPayloadSha256:createHash('sha256').update(payload,'utf8').digest('hex')}
}
// Server-owned single-field queue class: filter before the bounded query,
// rather than letting denied requests occupy every slot on the first page.
// This is routing metadata, not authorization; claim still validates the
// original signed intent and current requester/executor permissions.
function stockQueueClass(intent){
  return intent.kind==='opening'?'catalog-opening':catalogLifecycleKind(intent.kind)?'catalog-lifecycle':intent.kind==='correction'?'correction':
    Object.hasOwn(intent,'unitCostRupees')?'arrival-admin-cost':'arrival-public'
}
// Every selected checkout-authorized seller can execute an exact delegated
// operation. The original requester still needs its operation-specific grant;
// this does not authorize an independent stock edit by the primary user.
function eligibleStockQueueClasses(member){
  requireCheckoutMember(member)
  return ['arrival-public','arrival-admin-cost','correction','catalog-lifecycle','catalog-opening']
}
/** The primary may calculate current resulting balances, but it cannot change
 * the claimed operator, item, requested quantity, cost or correction meaning. */
function matchesStockIntent(movement,row){
  if(row.requesterUid!==movement.actorUid||row.kind!==movement.kind||row.requestId!==movement.operationId||
    row.payloadSha256!==movement.secondaryRequest.payloadSha256||typeof row.payload!=='string'||
    createHash('sha256').update(row.payload,'utf8').digest('hex')!==row.payloadSha256)deny()
  const intent=validateSecondaryStockIntent(row.payload,row.requestId)
  if(intent.kind!==movement.kind||intent.productId!==movement.productId||intent.quantity!==movement.quantity)deny()
  const execution=stockExecutionPayload(row)
  if(Object.hasOwn(movement.secondaryRequest,'executionPayloadSha256')!==(execution.executionPayloadSha256!==undefined)||
    movement.secondaryRequest.executionPayloadSha256!==execution.executionPayloadSha256)deny()
  if(intent.kind==='arrival'){
    // No mediated executor may supply or replace the Admin's private value.
    if(Object.hasOwn(movement,'unitCostRupees'))deny()
  }else if(intent.expectedBalance!==movement.before||intent.correctionKind!==movement.correctionKind||intent.reason!==movement.reason)deny()
  return intent
}
// Narrow original-requester metadata; this is not signed by or attributed to
// the executing Owner. Its stamp was captured by the origin before submission.
function arrivalCostRequest(intent,row,scope){
  if(!intent.costStamp)return null
  if(intent.kind!=='arrival'||!Object.hasOwn(intent,'unitCostRupees')||!hashHex(row.originInstallationId))deny()
  return {schemaVersion:2,datasetId:scope.datasetId,epoch:scope.liveEpoch,operationId:row.requestId,
    actorUid:row.requesterUid,deviceId:row.originInstallationId,kind:'edit',...intent.costStamp,
    changes:[{audience:'private',recordKey:'productCosts-'+intent.productId,fields:{buyingPrice:intent.unitCostRupees},
      dependencies:['products-'+intent.productId]}]}
}
async function verifyArrivalCostResult(tx,shop,request){
  const result=(await tx.get(shop.collection('liveGenerations').doc(request.epoch).collection('results').doc(request.operationId))).data()
  if(!result||result.operationId!==request.operationId||result.actorUid!==request.actorUid||
    result.requestDigest!==digest(request)||!['applied','superseded'].includes(result.status))changed()
}

/** Immutable private evidence is independent of the request queue retention
 * and is bound to both the original request and signed public movement. */
function privateArrivalEvidence(movement,row,scope,epoch,sequence,movementPayloadSha256){
  return {schemaVersion:1,operationId:movement.operationId,datasetId:scope.datasetId,liveEpoch:scope.liveEpoch,
    checkoutFence:scope.checkoutFence,authorityEpoch:epoch,sequence,requesterUid:movement.actorUid,
    originalPayloadJson:row.payload,originalPayloadSha256:row.payloadSha256,
    executionPayloadSha256:movement.secondaryRequest.executionPayloadSha256,movementPayloadSha256}
}
function verifiedPrivateArrivalCost(record,movement,scope,epoch,sequence,movementPayloadSha256){
  if(!record||!movement.secondaryRequest||!hashHex(movement.secondaryRequest.executionPayloadSha256)||
    !exactShape(record,['schemaVersion','operationId','datasetId','liveEpoch','checkoutFence','authorityEpoch','sequence','requesterUid',
      'originalPayloadJson','originalPayloadSha256','executionPayloadSha256','movementPayloadSha256'])||
    record.schemaVersion!==1||record.operationId!==movement.operationId||record.datasetId!==scope.datasetId||
    record.liveEpoch!==scope.liveEpoch||record.checkoutFence!==scope.checkoutFence||record.authorityEpoch!==epoch||
    record.sequence!==sequence||record.requesterUid!==movement.actorUid||record.movementPayloadSha256!==movementPayloadSha256||
    record.originalPayloadSha256!==movement.secondaryRequest.payloadSha256||
    record.executionPayloadSha256!==movement.secondaryRequest.executionPayloadSha256)changed()
  const intent=matchesStockIntent(movement,{requestId:record.operationId,kind:'arrival',requesterUid:record.requesterUid,
    payload:record.originalPayloadJson,payloadSha256:record.originalPayloadSha256})
  if(!Object.hasOwn(intent,'unitCostRupees'))changed()
  return intent.unitCostRupees
}
async function verifiedStockRequestConfirmation(tx,shop,row,scope,authority){
  if(row.state!=='confirmed'||!positive(row.sequence)||row.sequence>authority.lastConfirmedSequence||
    !hashHex(row.confirmationSha256)||!hashHex(row.claimedInstallationId)||row.authorityEpoch>authority.authorityEpoch)changed()
  if(row.authorityEpoch===authority.authorityEpoch){
    if(row.claimedInstallationId!==authority.primaryInstallationId)changed()
  }else{
    const transition=(await tx.get(shop.collection('checkoutAuthorityTransitions').doc(String(row.authorityEpoch)))).data()
    if(!transition||!positive(transition.sealedSequence)||row.sequence>transition.sealedSequence||
      transition.sealedSequence>authority.lastConfirmedSequence)changed()
    requireDrainTransition(transition,{authorityEpoch:row.authorityEpoch,primaryInstallationId:row.claimedInstallationId,
      lastConfirmedSequence:transition.sealedSequence},scope,'retired')
  }
  const [opSnap,commitSnap]=await tx.getAll(shop.collection('stockOperations').doc(row.requestId),shop.collection('primaryStockCommits').doc(row.requestId))
  const op=opSnap.data(),commit=commitSnap.data()
  if(!op||!commit||op.schemaVersion!==1||commit.schemaVersion!==1||op.outcome!=='confirmed'||commit.outcome!=='confirmed'||
    op.operationId!==row.requestId||op.requestId!==row.requestId||commit.operationId!==row.requestId||
    op.actorUid!==row.requesterUid||op.executorUid!==commit.actorUid||commit.installationId!==row.claimedInstallationId||
    op.datasetId!==scope.datasetId||commit.datasetId!==scope.datasetId||op.liveEpoch!==scope.liveEpoch||commit.liveEpoch!==scope.liveEpoch||
    commit.checkoutFence!==scope.checkoutFence||op.authorityEpoch!==row.authorityEpoch||commit.authorityEpoch!==row.authorityEpoch||
    op.sequence!==row.sequence||commit.sequence!==row.sequence||op.payloadSha256!==row.confirmationSha256||
    commit.payloadSha256!==row.confirmationSha256||typeof op.payloadJson!=='string')changed()
  const signedPayload=row.kind==='opening'?op.primaryPayloadJson:op.payloadJson
  if(typeof signedPayload!=='string'||createHash('sha256').update(signedPayload,'utf8').digest('hex')!==row.confirmationSha256)changed()
  if(catalogLifecycleKind(row.kind)||row.kind==='opening'){
    const catalog=validatePrimaryCatalog(signedPayload,{scope,actorUid:commit.actorUid,operationId:row.requestId},null)
    const original=matchesCatalogIntent(catalog,row)
    if(op.kind!==catalog.kind||op.primaryPayloadJson!==signedPayload)changed()
    if(row.kind==='opening'){
      if(op.payloadJson!==canonical({kind:'opening',quantity:catalog.opening.quantity,recordedAtMillis:catalog.opening.recordedAtMillis}))changed()
      const expected=Object.hasOwn(original,'unitCostRupees')?privateCatalogOpeningEvidence(catalog,row,scope,row.authorityEpoch,row.sequence,row.confirmationSha256):null
      const evidence=await tx.get(shop.collection('primaryStockPrivateCosts').doc(row.requestId))
      if(op.privateCostIncluded!==Boolean(expected)||evidence.exists!==Boolean(expected)||
        expected&&canonical(evidence.data())!==canonical(expected))changed()
    }else if(op.privateCostIncluded!==false)changed()
    const result=(await tx.get(shop.collection('liveGenerations').doc(scope.liveEpoch).collection('results').doc(row.requestId))).data()
    if(result?.status!=='applied'||result.actorUid!==row.requesterUid||result.requestDigest!==digest(catalog.request))changed()
    return {operationId:row.requestId,sequence:row.sequence,payloadSha256:row.confirmationSha256}
  }
  const movement=JSON.parse(op.payloadJson),intent=matchesStockIntent(movement,row)
  const separate=Object.hasOwn(intent,'unitCostRupees')
  if((op.privateCostSeparate===true)!==separate)changed()
  if(separate){
    const privateDoc=(await tx.get(shop.collection('primaryStockPrivateCosts').doc(row.requestId))).data()
    if(op.privateCostIncluded!==true||!privateDoc||canonical(privateDoc)!==canonical(privateArrivalEvidence(movement,row,scope,
      row.authorityEpoch,row.sequence,row.confirmationSha256)))changed()
    verifiedPrivateArrivalCost(privateDoc,movement,scope,row.authorityEpoch,row.sequence,row.confirmationSha256)
  }
  const costRequest=arrivalCostRequest(intent,row,scope)
  if(costRequest)await verifyArrivalCostResult(tx,shop,costRequest)
  return {operationId:row.requestId,sequence:row.sequence,payloadSha256:row.confirmationSha256}
}
function stockRequestResult(row,includePayload=false){
  return {requestId:row.requestId,kind:row.kind,state:row.state,authorityEpoch:row.authorityEpoch,payloadSha256:row.payloadSha256,
    ...(row.rejectionReason?{rejectionReason:row.rejectionReason}:{}),
    ...(includePayload?{...stockExecutionPayload(row),requesterUid:row.requesterUid,originInstallationId:row.originInstallationId}:{})}
}
/** Server-owned request queue only; no stock writes or authority sequence
 * advances here. A primary must retain durable local claim/commit evidence
 * before the separate signed publication can confirm the request. */
export async function processSecondaryStockRequest(options,request){
  if(!exactShape(request,['envelope','payload','signature'])||typeof request.payload!=='string'||
    Buffer.byteLength(request.payload,'utf8')>120000)deny()
  const uid=await verifiedUid(options),envelope=request.envelope,proof=secondaryStockRequestProofBytes(envelope)
  const scope=envelope.scope,action=envelope.action,epoch=envelope.authorityEpoch,id=envelope.requestId
  if(uid!==envelope.actorUid||createHash('sha256').update(request.payload,'utf8').digest('hex')!==envelope.payloadSha256)deny()
  const statusProof=action==='status'&&request.payload!==''
  const submitted=action==='submit'||statusProof?validateSecondaryStockIntent(request.payload,id):null
  if(submitted?.kind!=='opening'&&Buffer.byteLength(request.payload,'utf8')>12000)deny()
  if(submitted?.kind==='opening'&&(submitted.catalog.actorUid!==uid||submitted.catalog.datasetId!==scope.datasetId||
    submitted.catalog.epoch!==scope.liveEpoch))deny()
  if(action==='reject'?!stockRequestRejectionReasons.has(request.payload):action!=='submit'&&!statusProof&&request.payload!=='')deny()
  const shop=shopFor(options,scope),requestRef=shop.collection('primaryStockRequests').doc(id)
  const queue=shop.collection('primaryStockQueue').doc(String(epoch)).collection('requests'),queueRef=queue.doc(id)
  return options.db.runTransaction(async tx=>{
    const [live,memberSnap,authoritySnap,deviceSnap,stored]=await tx.getAll(shop.collection('sync').doc('live'),
      shop.collection('members').doc(uid),shop.collection('checkoutAuthority').doc('current'),
      shop.collection('checkoutInstallations').doc(envelope.installationId),requestRef)
    const authority=authoritySnap.data(),member=memberSnap.data(),row=stored.data(),device=deviceSnap.data()
    requireAuthorityScope(options.config,live.data(),scope)
    requireActiveMember(member)
    const historical=historicalRequestStatus(authority,scope,epoch,action)
    const isPrimary=!historical&&envelope.installationId===authority.primaryInstallationId
    const encodedKey=isPrimary?authority.publicKeySpki:device?.publicKeySpki
    if(!isPrimary&&(device?.schemaVersion!==1||device.installationId!==envelope.installationId||device.enrolledUid!==uid||
      device.datasetId!==scope.datasetId||device.liveEpoch!==scope.liveEpoch))deny()
    const {installationId,publicKey}=readDeviceKey(encodedKey)
    if(installationId!==envelope.installationId||!verify('sha256',proof,{key:publicKey,dsaEncoding:'der'},decodeCanonical(request.signature,72)))deny()
    if(action==='list'){
      if(!isPrimary)deny()
      requireCheckoutMember(member)
      const eligible=eligibleStockQueueClasses(member)
      if(!eligible.length)return {requests:[]}
      const pending=await tx.get(queue.where('executorClass','in',eligible).limit(20))
      return {requests:pending.docs.map(doc=>{
        const entry=doc.data()
        if(!sameRequestScope(entry,scope,epoch)||!['pending','claimed'].includes(entry.state)||
          (!['arrival','correction','opening'].includes(entry.kind)&&!catalogLifecycleKind(entry.kind))||
          !eligible.includes(entry.executorClass)||(entry.kind==='correction')!==(entry.executorClass==='correction')||
          catalogLifecycleKind(entry.kind)!==(entry.executorClass==='catalog-lifecycle')||
          (entry.kind==='opening')!==(entry.executorClass==='catalog-opening'))changed()
        return stockRequestResult(entry)
      })}
    }
    if(action==='submit'){
      if(authority.state==='draining'&&!row)changed()
      if(isPrimary||!canStockIntent(member,submitted))deny()
      if((await tx.get(shop.collection('primaryCheckoutRequests').doc(id))).exists)changed()
      if(row){
        if(!sameRequestScope(row,scope,epoch)||row.requesterUid!==uid||row.originInstallationId!==installationId||
          row.payload!==request.payload||row.payloadSha256!==envelope.payloadSha256)changed()
        const result=stockRequestResult(row)
        if(row.state==='confirmed')result.confirmation=await verifiedStockRequestConfirmation(tx,shop,row,scope,authority)
        return result
      }
      const generation=shop.collection('liveGenerations').doc(scope.liveEpoch)
      const collision=await tx.getAll(shop.collection('stockOperations').doc(id),shop.collection('sales').doc(id),shop.collection('primaryStockCommits').doc(id),
        shop.collection('primaryCheckoutCartRequests').doc(id),generation.collection('cartHeads').doc('carts-'+id),generation.collection('results').doc(id))
      if(collision.some(s=>s.exists))changed()
      const next={schemaVersion:1,requestId:id,kind:submitted.kind,requesterUid:uid,originInstallationId:installationId,
        datasetId:scope.datasetId,liveEpoch:scope.liveEpoch,checkoutFence:scope.checkoutFence,authorityEpoch:epoch,
        payload:request.payload,payloadSha256:envelope.payloadSha256,state:'pending'}
      tx.create(requestRef,next)
      const {payload,...summary}=next
      tx.create(queueRef,{...summary,executorClass:stockQueueClass(submitted)})
      writeCheckoutWake(tx,shop,scope,epoch)
      return stockRequestResult(next)
    }
    if(statusProof){
      if((!historical&&authority.state!=='draining')||isPrimary||!canStockIntent(member,submitted))deny()
      if(!row){
        const generation=shop.collection('liveGenerations').doc(scope.liveEpoch)
        const collisions=await tx.getAll(shop.collection('stockOperations').doc(id),shop.collection('sales').doc(id),
          shop.collection('primaryStockCommits').doc(id),shop.collection('primaryCheckoutRequests').doc(id),
          shop.collection('primaryCheckoutCartRequests').doc(id),generation.collection('cartHeads').doc('carts-'+id),
          generation.collection('results').doc(id))
        if(collisions.some(s=>s.exists))changed()
        return {requestId:id,kind:submitted.kind,state:'rejected',authorityEpoch:epoch,
          payloadSha256:envelope.payloadSha256,rejectionReason:'never-admitted'}
      }
      if(row.payload!==request.payload||row.payloadSha256!==envelope.payloadSha256)changed()
    }
    if(!sameRequestScope(row,scope,epoch)||row.requestId!==id||typeof row.payload!=='string'||
      createHash('sha256').update(row.payload,'utf8').digest('hex')!==row.payloadSha256)changed()
    const intent=validateSecondaryStockIntent(row.payload,id)
    if(row.kind!==intent.kind||!userId(row.requesterUid))changed()
    const isOrigin=row.requesterUid===uid&&row.originInstallationId===installationId
    if(isOrigin){if(!canStockIntent(member,intent))deny()}
    else{if(!isPrimary)deny();requireCheckoutMember(member)}
    if(action==='status'){
      if(!isOrigin&&!isPrimary||historical&&!isOrigin)deny()
      if(historical)requireHistoricalTerminal(row,authority,epoch)
      const result=stockRequestResult(row,isPrimary&&row.state==='claimed'&&row.claimedInstallationId===installationId)
      if(row.state==='confirmed')result.confirmation=await verifiedStockRequestConfirmation(tx,shop,row,scope,authority)
      return result
    }
    if(action==='cancel'){
      if(!isOrigin)deny()
      if(row.state==='cancelled')return stockRequestResult(row)
      if(row.state!=='pending')changed()
      tx.update(requestRef,{state:'cancelled'});tx.delete(queueRef)
      writeCheckoutWake(tx,shop,scope,epoch)
      return stockRequestResult({...row,state:'cancelled'})
    }
    if(!isPrimary)deny()
    requireCheckoutMember(member)
    if(action==='claim'){
      if(row.state==='rejected'&&row.rejectionReason==='permission-denied'&&!row.claimedInstallationId)return stockRequestResult(row)
      const requester=(await tx.get(shop.collection('members').doc(row.requesterUid))).data()
      if(!canStockIntent(requester,intent)){
        if(row.state!=='pending'||row.claimedInstallationId)deny()
        tx.update(requestRef,{state:'rejected',rejectionReason:'permission-denied'});tx.delete(queueRef)
        writeCheckoutWake(tx,shop,scope,epoch)
        return stockRequestResult({...row,state:'rejected',rejectionReason:'permission-denied'})
      }
      if(row.state==='claimed'&&row.claimedInstallationId===installationId)return stockRequestResult(row,true)
      if(row.state!=='pending')changed()
      tx.update(requestRef,{state:'claimed',claimedInstallationId:installationId});tx.update(queueRef,{state:'claimed'})
      writeCheckoutWake(tx,shop,scope,epoch)
      return stockRequestResult({...row,state:'claimed',claimedInstallationId:installationId},true)
    }
    if(action==='reject'){
      if(row.state==='rejected'&&row.rejectionReason===request.payload)return stockRequestResult(row)
      if(row.state!=='claimed'||row.claimedInstallationId!==installationId)changed()
      const collision=await tx.getAll(shop.collection('stockOperations').doc(id),shop.collection('primaryStockCommits').doc(id))
      if(collision.some(s=>s.exists))changed()
      tx.update(requestRef,{state:'rejected',rejectionReason:request.payload});tx.delete(queueRef)
      writeCheckoutWake(tx,shop,scope,epoch)
      return stockRequestResult({...row,state:'rejected',rejectionReason:request.payload})
    }
    deny()
  })
}
