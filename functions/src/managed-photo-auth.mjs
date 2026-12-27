import { uuid } from './validate.mjs'

function deny() { throw new Error('denied') }
function changed() { throw new Error('session-changed') }

/** Verify the real Firebase token, including revocation. Caller never supplies UID/role.
 * The configured project/shop are trusted server environment settings, not request fields.
 */
export async function verifyManagedPhotoToken(auth, config, idToken) {
  if (typeof idToken!=='string' || idToken.length<1 || idToken.length>8192 ||
      !config?.projectId || auth.app.options.projectId!==config.projectId) deny()
  let decoded
  try { decoded=await auth.verifyIdToken(idToken,true) } catch { deny() }
  if (decoded.aud!==config.projectId || typeof decoded.uid!=='string' ||
      !decoded.uid || decoded.uid.length>128 || decoded.uid.includes('/')) deny()
  return decoded.uid
}

/** Call inside each Firestore transaction, before reserving an operation, before
 * finalizing it or serving bytes. No provider I/O inside this function.
 * UID is from verifyManagedPhotoToken (or a verified callable context), never JSON.
 */
export async function authorizeManagedPhoto(tx, db, config, {scope,uid,action,productId}) {
  if (!scope || Object.keys(scope).length!==4 ||
      scope.projectId!==config?.projectId || scope.shopId!==config?.shopId ||
      typeof config.shopId!=='string' || !/^[A-Za-z0-9_-]{1,128}$/.test(config.shopId) ||
      !uuid(scope.datasetId) || !uuid(scope.epoch) ||
      typeof uid!=='string' || !uid || uid.length>128 || uid.includes('/') ||
      !['read','list','write','manage','probe'].includes(action) ||
      (['manage','list','probe'].includes(action)?productId!==null:!uuid(productId))) deny()
  const shop=db.doc('shops/'+config.shopId)
  const base=shop.collection('liveGenerations').doc(scope.epoch)
  const refs=[shop.collection('sync').doc('live'),shop.collection('members').doc(uid),
    base.collection('managedPhotoProtocol').doc('current')]
  if (['read','write'].includes(action)) refs.push(base.collection('publicHeads').doc('products-'+productId))
  const [live,member,managed,product]=await tx.getAll(...refs)
  const m=member.data(), liveData=live.data(), managedData=managed.data()
  if (m?.active!==true || !['admin','owner','staff'].includes(m.role) ||
      (['write','manage'].includes(action) && m.role!=='admin')) deny()
  if (liveData?.state!=='active' || liveData.schemaVersion!==2 || liveData.minimumClientProtocol!==2 ||
      liveData.datasetId!==scope.datasetId || liveData.epoch!==scope.epoch) changed()
  const activeManaged=managedData?.state==='active' && managedData.schemaVersion===1 &&
    managedData.datasetId===scope.datasetId && managedData.epoch===scope.epoch
  if (action==='probe') {
    const cursor=await tx.get(base.collection('managedPhotoCursor').doc('current'))
    return {base,role:m.role,mode:activeManaged?'managed':!managed.exists&&!cursor.exists?'legacy':'blocked'}
  }
  if (!activeManaged) changed()
  if (['read','write'].includes(action) && (product.data()?.deleted!==false ||
      product.data()?.recordKey!=='products-'+productId)) deny()
  return {base,role:m.role}
}
