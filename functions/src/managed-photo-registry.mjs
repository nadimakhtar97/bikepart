import { FieldValue } from 'firebase-admin/firestore'
import { digest } from './commit.mjs'
import { uuid } from './validate.mjs'
import { authorizeManagedPhoto, verifyManagedPhotoToken } from './managed-photo-auth.mjs'
import { readVerifiedAsset, stageVerifiedAsset, verifyAssetBytes } from './managed-photo-assets.mjs'

const token=value=>typeof value==='string' && /^[A-Za-z0-9_-]{1,128}$/.test(value)
export function accountDestination(data, scope, accountKey, provider) {
  if (data?.schemaVersion!==1 || data.datasetId!==scope.datasetId || data.epoch!==scope.epoch ||
      data.purpose!=='live' || data.enabled!==true || data.provider!==provider ||
      !token(provider) || !token(accountKey) || !token(data.folderKey)) throw new Error('denied')
  return {provider,accountKey,folderKey:data.folderKey}
}
function same(a,b) {return digest(a)===digest(b)}
export function matchesAsset(asset, scope, reference) {
  return asset?.schemaVersion===1 && asset.datasetId===scope.datasetId && asset.epoch===scope.epoch &&
    same(asset.reference,reference) && Number.isSafeInteger(asset.locationRevision) &&
    asset.locationRevision>=1 && !!asset.location
}

/** Internal upload registry only. The adapter/account are selected by trusted
 * server code; never allow Android to supply either. Callers must validate
 * canonical image format before invoking. No callable is exported or activated.
 *
 * Reservation and final publication both authorize within a Firestore transaction.
 * Provider I/O happens outside retried transaction callbacks. Same operation ID is
 * stable on retries; concurrent distinct operation uploads may leave a retained
 * candidate, but can never replace an already committed hash location.
 */
export async function uploadManagedAsset({db,auth,config,adapter,accountKey,idToken,assertReservation}, request) {
  const {scope,productId,operationId,reference,bytes}=request
  if (!uuid(operationId) || !token(accountKey)) throw new Error('invalid-photo')
  verifyAssetBytes(reference,bytes)
  const immutableReference={...reference}, immutableBytes=Buffer.from(bytes), immutableScope={...scope}
  const uid=await verifyManagedPhotoToken(auth,config,idToken)
  const bodyDigest=digest({scope:immutableScope,uid,productId,operationId,reference:immutableReference})
  async function readState(tx) {
    const {base}=await authorizeManagedPhoto(tx,db,config,{scope:immutableScope,uid,action:'write',productId})
    const account=base.collection('managedPhotoAccounts').doc(accountKey)
    const opRef=base.collection('managedPhotoOperations').doc(operationId)
    const assetRef=base.collection('managedPhotoAssets').doc(immutableReference.sha256)
    const [accountSnap,opSnap,assetSnap]=await tx.getAll(account,opRef,assetRef)
    const destination=accountDestination(accountSnap.data(),immutableScope,accountKey,adapter?.provider)
    // Trusted service-level reservation fence, never supplied by callable data.
    if(assertReservation)await assertReservation(tx,destination)
    const op=opSnap.data(), asset=assetSnap.data()
    if (opSnap.exists && (op.schemaVersion!==1 || op.requestDigest!==bodyDigest ||
        op.datasetId!==immutableScope.datasetId || op.actorUid!==uid ||
        !['reserved','verified'].includes(op.state))) throw new Error('identity-reuse')
    if (assetSnap.exists && !matchesAsset(asset,immutableScope,immutableReference)) throw new Error('verification-failed')
    if (op?.state==='verified' && !assetSnap.exists) throw new Error('verification-failed')
    return {destination,op,asset,opRef,assetRef}
  }
  const reserved=await db.runTransaction(async tx=>{
    const state=await readState(tx)
    // Until account-fallback/move phase, a previously reserved operation uses its
    // original destination. A new trusted account requires a reviewed resume policy.
    if (state.op && !same(state.op.destination,state.destination)) throw new Error('session-changed')
    if (!state.op) tx.create(state.opRef,{schemaVersion:1,datasetId:immutableScope.datasetId,
      actorUid:uid,requestDigest:bodyDigest,destination:state.destination,state:'reserved'})
    return {destination:state.destination,asset:state.asset??null,providerObjectKey:state.op?.providerObjectKey??null}
  })
  let candidate
  if (reserved.asset) {
    const location=reserved.asset.location
    if (location.provider!==reserved.destination.provider ||
        location.accountKey!==reserved.destination.accountKey ||
        location.folderKey!==reserved.destination.folderKey) throw new Error('session-changed')
    await readVerifiedAsset(adapter,immutableScope,location,immutableReference)
    candidate={reference:immutableReference,location}
  } else {
    let objectKey=reserved.providerObjectKey??undefined
    if (typeof adapter.allocateObjectKey==='function' && objectKey===undefined) {
      // Provider generates a key without creating a file. Persist the winner
      // before upload; a concurrent unused generated key is never uploaded.
      const proposed=await adapter.allocateObjectKey(immutableScope,reserved.destination)
      if (!token(proposed)) throw new Error('verification-failed')
      if (await verifyManagedPhotoToken(auth,config,idToken)!==uid) throw new Error('denied')
      objectKey=await db.runTransaction(async tx=>{
        const state=await readState(tx)
        if (!state.op || state.asset || !same(state.destination,reserved.destination) ||
            !same(state.op.destination,reserved.destination)) throw new Error('session-changed')
        if (state.op.providerObjectKey!==undefined) {
          if (!token(state.op.providerObjectKey)) throw new Error('verification-failed')
          return state.op.providerObjectKey
        }
        tx.update(state.opRef,{providerObjectKey:proposed})
        return proposed
      })
    }
    candidate=await stageVerifiedAsset(adapter,{scope:immutableScope,destination:reserved.destination,
      reference:immutableReference,operationId,bytes:immutableBytes,objectKey})
  }
  if (await verifyManagedPhotoToken(auth,config,idToken)!==uid) throw new Error('denied')
  await db.runTransaction(async tx=>{
    const state=await readState(tx)
    if (!state.op || !same(state.op.destination,reserved.destination) ||
        !same(state.destination,reserved.destination)) throw new Error('session-changed')
    if (!reserved.asset && state.op.providerObjectKey!==undefined &&
        state.op.providerObjectKey!==candidate.location.objectKey) throw new Error('verification-failed')
    if (reserved.asset) {
      // An in-flight read must not bless a new revision it has not verified.
      if (!state.asset || !same(state.asset,reserved.asset)) throw new Error('session-changed')
    } else if (state.asset) {
      // Same operation may have completed concurrently; another location needs
      // another verified read on retry. Never overwrite the concurrent winner.
      if (!same(state.asset.location,candidate.location)) throw new Error('session-changed')
    } else {
      tx.create(state.assetRef,{schemaVersion:1,datasetId:immutableScope.datasetId,
        epoch:immutableScope.epoch,reference:immutableReference,location:candidate.location,locationRevision:1,
        verifiedAt:FieldValue.serverTimestamp()})
    }
    if (state.op.state!=='verified') tx.update(state.opRef,{state:'verified'})
  })
  return {reference:immutableReference}
}
