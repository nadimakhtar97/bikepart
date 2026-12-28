import { digest } from './commit.mjs'
import { compareStamp, decimal } from './lww.mjs'
import { uuid } from './validate.mjs'
import { authorizeManagedPhoto, verifyManagedPhotoToken } from './managed-photo-auth.mjs'
import { checkedReference, readVerifiedAsset } from './managed-photo-assets.mjs'
import { accountDestination, matchesAsset } from './managed-photo-registry.mjs'

const same=(a,b)=>digest(a)===digest(b)
function checkedPhotos(photos) {
  if (!Array.isArray(photos) || photos.length>20) throw new Error('invalid-photo')
  const refs=photos.map(checkedReference)
  if(new Set(refs.map(r=>r.sha256)).size!==refs.length) throw new Error('invalid-photo')
  return refs
}
function checkedHead(head, scope, productId) {
  if (head?.schemaVersion!==1 || head.datasetId!==scope.datasetId || head.epoch!==scope.epoch ||
      head.productId!==productId || !uuid(head.operationId) ||
      !Number.isSafeInteger(head.revision) || head.revision<1 ||
      head.stamp?.operationId!==head.operationId) throw new Error('verification-failed')
  compareStamp(head.stamp,head.stamp)
  return {productId,operationId:head.operationId,revision:head.revision,photos:checkedPhotos(head.photos)}
}
async function actor(options) {return verifyManagedPhotoToken(options.auth,options.config,options.idToken)}
async function gate(tx,options,scope,uid,productId,action) {
  return (await authorizeManagedPhoto(tx,options.db,options.config,{scope,uid,action,productId})).base
}
const headRef=(base,id)=>base.collection('managedPhotoHeads').doc(id)

/** Publish one coherent ordered group. Same recorded-edit-time LWW ordering as
 * the existing live sync, not provider upload time; cursor and immutable commit
 * advance together only on an applied head. No private cost/contact/stock data.
 */
export async function publishManagedPhotoHead(options,request) {
  const {productId,operationId,editedAtMillis,counter}=request
  const scope={...request.scope}, photos=checkedPhotos(request.photos)
  if (!uuid(operationId) || decimal(editedAtMillis)>BigInt(Date.now())+300000n) throw new Error('invalid-photo')
  decimal(counter)
  const uid=await actor(options)
  const stamp={editedAtMillis,counter,actorId:uid,operationId}
  const requestDigest=digest({scope,productId,operationId,stamp,photos})
  return options.db.runTransaction(async tx=>{
    const base=await gate(tx,options,scope,uid,productId,'write')
    const cursorRef=base.collection('managedPhotoCursor').doc('current')
    const operationRef=base.collection('managedPhotoOperations').doc(operationId)
    const target=headRef(base,productId)
    const [op,prior,cursor,...assets]=await tx.getAll(operationRef,target,cursorRef,
      ...photos.map(reference=>base.collection('managedPhotoAssets').doc(reference.sha256)))
    const old=op.data(), oldHead=prior.data(), point=cursor.data()
    if (op.exists) {
      if (old?.schemaVersion!==1 || old.kind!=='head' || old.actorUid!==uid ||
          old.datasetId!==scope.datasetId || old.requestDigest!==requestDigest ||
          !['applied','superseded'].includes(old.result?.status)) throw new Error('identity-reuse')
      return old.result
    }
    if (prior.exists) checkedHead(oldHead,scope,productId)
    if (cursor.exists && (point.schemaVersion!==1 || point.datasetId!==scope.datasetId ||
        point.epoch!==scope.epoch || !Number.isSafeInteger(point.revision) || point.revision<1)) throw new Error('verification-failed')
    if (prior.exists && (!cursor.exists || oldHead.revision>point.revision)) throw new Error('verification-failed')
    const result=(status,revision)=>({status,revision})
    const settle=value=>{
      tx.create(operationRef,{schemaVersion:1,kind:'head',actorUid:uid,datasetId:scope.datasetId,
        requestDigest,result:value})
      return value
    }
    if (prior.exists && compareStamp(stamp,oldHead.stamp)<=0) return settle(result('superseded',oldHead.revision))
    if (assets.some((asset,i)=>!matchesAsset(asset.data(),scope,photos[i]))) throw new Error('verification-failed')
    const revision=(point?.revision??0)+1
    if (!Number.isSafeInteger(revision)) throw new Error('revision-overflow')
    const next={schemaVersion:1,datasetId:scope.datasetId,epoch:scope.epoch,productId,operationId,stamp,revision,photos}
    tx.set(target,next)
    tx.create(base.collection('managedPhotoCommits').doc(String(revision).padStart(16,'0')),next)
    tx.set(cursorRef,{schemaVersion:1,datasetId:scope.datasetId,epoch:scope.epoch,revision})
    return settle(result('applied',revision))
  })
}

/** Missing head is distinct from an accepted empty list. Returned data has no
 * provider locator or private business fields. Catalog role gate applies.
 */
export async function readManagedPhotoHead(options,request) {
  const scope={...request.scope}, {productId}=request, uid=await actor(options)
  return options.db.runTransaction(async tx=>{
    const base=await gate(tx,options,scope,uid,productId,'read')
    const head=await tx.get(headRef(base,productId))
    return head.exists?checkedHead(head.data(),scope,productId):null
  })
}

/** A known hash is not authorization: recheck the accepted current product
 * reference, current membership, account and same registry revision after read.
 * Adapter is selected by trusted server code. Move/pins not implemented yet.
 */
export async function readManagedPhotoBlob(options,request) {
  const scope={...request.scope}, {productId}=request, reference=checkedReference(request.reference)
  const uid=await actor(options)
  async function state(tx) {
    const base=await gate(tx,options,scope,uid,productId,'read')
    const [head,asset]=await tx.getAll(headRef(base,productId),base.collection('managedPhotoAssets').doc(reference.sha256))
    if (!head.exists || !checkedHead(head.data(),scope,productId).photos.some(r=>same(r,reference))) throw new Error('denied')
    const registry=asset.data()
    if (!matchesAsset(registry,scope,reference)) throw new Error('verification-failed')
    const {location}=registry
    if (typeof location.accountKey!=='string' || !/^[A-Za-z0-9_-]{1,128}$/.test(location.accountKey)) throw new Error('verification-failed')
    const account=(await tx.get(base.collection('managedPhotoAccounts').doc(location.accountKey))).data()
    const destination=accountDestination(account,scope,location.accountKey,location.provider)
    if (location.provider!==destination.provider || location.accountKey!==destination.accountKey ||
        location.folderKey!==destination.folderKey) throw new Error('verification-failed')
    return {registry,account}
  }
  const current=await options.db.runTransaction(state)
  const adapter=options.adapter??await options.resolveAdapter?.(scope,current.registry.location.accountKey,current.account)
  const bytes=await readVerifiedAsset(adapter,scope,current.registry.location,reference)
  if(await actor(options)!==uid) throw new Error('denied')
  const after=await options.db.runTransaction(state)
  if(!same(current.registry,after.registry)||current.account.subject!==after.account.subject) throw new Error('session-changed')
  return bytes
}

/** Bounded contiguous read page. Each commit identifies its product, but only
 * its current authorized head is returned (possibly a newer revision). Android
 * may apply that head monotonically while advancing its cursor only through the
 * contiguous verified commits. Deleted products expose no photo references.
 * Missing/error is never an empty successful page.
 */
export async function readManagedPhotoChanges(options,request) {
  const scope={...request.scope}, {afterRevision,limit}=request
  if (!Number.isSafeInteger(afterRevision) || afterRevision<0 ||
      !Number.isSafeInteger(limit) || limit<1 || limit>50) throw new Error('invalid-photo')
  const uid=await actor(options)
  return options.db.runTransaction(async tx=>{
    const base=await gate(tx,options,scope,uid,null,'list')
    const cursor=(await tx.get(base.collection('managedPhotoCursor').doc('current'))).data()
    const target=cursor?.revision??0
    if ((cursor && (cursor.schemaVersion!==1 || cursor.datasetId!==scope.datasetId ||
        cursor.epoch!==scope.epoch || !Number.isSafeInteger(target) || target<1)) ||
        afterRevision>target) throw new Error('verification-failed')
    const through=Math.min(target,afterRevision+limit)
    if (through===afterRevision) return {targetRevision:target,throughRevision:through,changes:[]}
    const revisions=Array.from({length:through-afterRevision},(_,i)=>afterRevision+i+1)
    const commits=await tx.getAll(...revisions.map(revision=>base.collection('managedPhotoCommits').doc(String(revision).padStart(16,'0'))))
    const products=commits.map((snapshot,i)=>{
      const entry=snapshot.data()
      if (!uuid(entry?.productId) || entry.revision!==revisions[i]) throw new Error('verification-failed')
      checkedHead(entry,scope,entry.productId)
      return entry.productId
    })
    const unique=[...new Set(products)]
    const productDocs=await tx.getAll(...unique.map(id=>base.collection('publicHeads').doc('products-'+id)))
    const heads=await tx.getAll(...unique.map(id=>headRef(base,id)))
    const resolve=new Map()
    for (const [i,id] of unique.entries()) {
      const product=productDocs[i].data()
      if (product?.recordKey!=='products-'+id || typeof product.deleted!=='boolean') throw new Error('verification-failed')
      const head=checkedHead(heads[i].data(),scope,id)
      if(head.revision>target) throw new Error('verification-failed')
      resolve.set(id,{deleted:product.deleted,head})
    }
    const changes=products.map((productId,i)=>{
      const {deleted,head}=resolve.get(productId)
      const revision=revisions[i]
      if(head.revision<revision) throw new Error('verification-failed')
      return {revision,productId,head:deleted?null:head}
    })
    return {targetRevision:target,throughRevision:through,changes}
  })
}
