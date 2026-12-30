// Inactive, testable device-proof primitives. Not a callable or a stock writer.
// A valid signature is necessary but never sufficient: the caller must also
// verify Firebase Auth, current authority record, membership and operation
// sequence in the same transaction before applying a mutation.
import { createHash, createPublicKey, randomBytes, randomUUID, verify } from 'node:crypto'
import { uuid } from './validate.mjs'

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
export function requireCheckoutMember(member){
  if(member?.active!==true||!['admin','owner','staff'].includes(member.role)||!Array.isArray(member.permissions)||
    (member.role==='staff'&&!member.permissions.includes('checkout')))deny()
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
export async function authorizePrimaryPublication(tx,db,config,{authenticatedUid,envelope,payloadBytes,signature}){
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
  requireCheckoutMember(member.data())
  if(authority?.state!=='active'||authority.schemaVersion!==1||
    authority.datasetId!==scope.datasetId||authority.liveEpoch!==scope.liveEpoch||
    authority.authorityEpoch!==envelope.authorityEpoch||
    authority.primaryInstallationId!==envelope.installationId||
    !nonnegative(authority.lastConfirmedSequence)||
    envelope.sequence!==authority.lastConfirmedSequence+1)changed()
  if(!verifyAuthorityProof(authority.publicKeySpki,envelope,signature))deny()
  return {authorityRef,authority}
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
    requireCheckoutMember(member.data())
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
    requireCheckoutMember(member.data())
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
  return options.db.runTransaction(async tx=>{
    const authorityRef=shop.collection('checkoutAuthority').doc('current')
    const [live,admin,deviceSnapshot,current]=await tx.getAll(shop.collection('sync').doc('live'),
      shop.collection('members').doc(uid),shop.collection('checkoutInstallations').doc(request.installationId),authorityRef)
    requireAuthorityScope(options.config,live.data(),request.scope)
    if(admin.data()?.active!==true||admin.data().role!=='admin')deny()
    const device=deviceSnapshot.data()
    if(device?.schemaVersion!==1||device.installationId!==request.installationId||
      device.datasetId!==request.scope.datasetId||device.liveEpoch!==request.scope.liveEpoch||
      !userId(device.enrolledUid)||readDeviceKey(device.publicKeySpki).installationId!==device.installationId)deny()
    requireCheckoutMember((await tx.get(shop.collection('members').doc(device.enrolledUid))).data())
    const next={schemaVersion:1,state:'preparing',datasetId:request.scope.datasetId,liveEpoch:request.scope.liveEpoch,
      authorityEpoch:1,primaryInstallationId:device.installationId,publicKeySpki:device.publicKeySpki,lastConfirmedSequence:0}
    const prior=current.data()
    if(prior){
      // Only the exact still-preparing first assignment can return idempotently.
      // Active, draining, retired, corrupt or lost records need separate recovery.
      if(!exactShape(prior,Object.keys(next))||Object.keys(next).some(key=>prior[key]!==next[key]))changed()
      return prior
    }
    await requireEmptyStockBaseline(tx,shop,request.scope)
    tx.create(authorityRef,next)
    return next
  })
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
  if(!exactShape(challenge,['challengeId','scope','actorUid','installationId','authorityEpoch','nonce','expiresAt'])||
    !uuid(challenge.challengeId)||!validScope(challenge.scope)||!userId(challenge.actorUid)||
    !hashHex(challenge.installationId)||challenge.authorityEpoch!==1||
    !hashHex(challenge.nonce)||!nonnegative(challenge.expiresAt))deny()
  const s=challenge.scope
  return Buffer.from(JSON.stringify(['bikepart-primary-activation-v1',challenge.challengeId,
    s.projectId,s.shopId,s.datasetId,s.liveEpoch,s.checkoutFence,challenge.actorUid,
    challenge.installationId,challenge.authorityEpoch,challenge.nonce,challenge.expiresAt]),'utf8')
}
function requireFirstAuthority(record,scope){
  if(record?.schemaVersion!==1||!['preparing','active'].includes(record.state)||
    record.datasetId!==scope.datasetId||record.liveEpoch!==scope.liveEpoch||
    record.authorityEpoch!==1||record.lastConfirmedSequence!==0||
    readDeviceKey(record.publicKeySpki).installationId!==record.primaryInstallationId)changed()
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
    requireFirstAuthority(record,request.scope)
    if(record.state!=='preparing')changed()
    await requireEmptyStockBaseline(tx,shop,request.scope)
    const challenge={challengeId:randomUUID(),scope:{...request.scope},actorUid:uid,
      installationId:record.primaryInstallationId,authorityEpoch:record.authorityEpoch,
      nonce:randomBytes(32).toString('hex'),expiresAt:time(options)+ENROLLMENT_TTL_MILLIS}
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
    requireFirstAuthority(record,request.scope)
    if(saved?.schemaVersion!==1||!['pending','consumed'].includes(saved.state)||
      challenge?.actorUid!==uid||challenge.challengeId!==request.challengeId||
      challenge.installationId!==record.primaryInstallationId||challenge.authorityEpoch!==record.authorityEpoch||
      challenge.expiresAt<=time(options))deny()
    const bytes=activationProofBytes(challenge)
    if(!bytes.equals(activationProofBytes({...challenge,scope:request.scope})))changed()
    const {publicKey}=readDeviceKey(record.publicKeySpki)
    if(!verify('sha256',bytes,{key:publicKey,dsaEncoding:'der'},decodeCanonical(request.signature,72)))deny()
    if(saved.state==='consumed'){
      if(record.state!=='active')changed()
      return primaryAuthorityStatus(record)
    }
    if(record.state!=='preparing')changed()
    await requireEmptyStockBaseline(tx,shop,request.scope)
    const active={...record,state:'active'}
    tx.update(authorityRef,{state:'active'})
    tx.update(challengeRef,{state:'consumed'})
    return primaryAuthorityStatus(active)
  })
}
