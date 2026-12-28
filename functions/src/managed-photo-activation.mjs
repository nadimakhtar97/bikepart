import { FieldPath } from 'firebase-admin/firestore'
import { uuid } from './validate.mjs'

/** Staging-first trusted operator-only cutover. No callable or CLI apply is
 * exported. Presence of any legacy photo evidence blocks cutover: never erase,
 * relabel, migrate, or infer that a remote folder is unused. New legacy photo
 * writes check these same managed marker/cursor docs transactionally. */
function validate(scope,config) {
  if(!scope||scope.projectId!==config?.projectId||scope.shopId!==config?.shopId||
      !/^[A-Za-z0-9_-]{1,128}$/.test(config?.shopId??'')||!uuid(scope.datasetId)||!uuid(scope.epoch))
    throw new Error('session-changed')
}
function legacyQuery(base,collection) {
  return base.collection(collection).orderBy(FieldPath.documentId()).startAt('productPhotos-').endAt('productPhotos-\uf8ff').limit(1)
}
export async function inspectManagedPhotoActivation({db,config},scope,{confirm=false}={}) {
  validate(scope,config)
  if(typeof confirm!=='boolean')throw new Error('session-changed')
  const shop=db.doc('shops/'+config.shopId),base=shop.collection('liveGenerations').doc(scope.epoch)
  return db.runTransaction(async tx=>{
    const markerRef=base.collection('managedPhotoProtocol').doc('current')
    const [live,managed,cursor,legacyFolder,settings]=await tx.getAll(shop.collection('sync').doc('live'),markerRef,
      base.collection('managedPhotoCursor').doc('current'),shop.collection('photoSync').doc(scope.datasetId),
      base.collection('managedPhotoSettings').doc('current'))
    const state=live.data()
    if(state?.state!=='active'||state.schemaVersion!==2||state.minimumClientProtocol!==2||state.datasetId!==scope.datasetId||state.epoch!==scope.epoch)
      return {status:'blocked',reason:'generation-mismatch'}
    if(managed.exists||cursor.exists||settings.exists)return {status:'blocked',reason:'managed-evidence-exists'}
    if(legacyFolder.exists)return {status:'blocked',reason:'legacy-photo-evidence'}
    const heads=await tx.get(legacyQuery(base,'privateHeads')),records=await tx.get(legacyQuery(base,'privateRecords'))
    if(!heads.empty||!records.empty)return {status:'blocked',reason:'legacy-photo-evidence'}
    if(confirm!==true)return {status:'ready'}
    // Deliberate exact transaction; no data or provider object is deleted.
    tx.create(markerRef,{schemaVersion:1,state:'active',datasetId:scope.datasetId,epoch:scope.epoch})
    return {status:'activated'}
  })
}
