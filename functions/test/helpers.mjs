import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { initializeApp } from 'firebase-admin/app'
import { getFirestore } from 'firebase-admin/firestore'
export const project = 'demo-bikepart-permissions'
assert.match(process.env.FIRESTORE_EMULATOR_HOST ?? '', /^(127\.0\.0\.1|localhost):\d+$/, 'local emulator required, no production fallback')
assert.match(process.env.FIREBASE_AUTH_EMULATOR_HOST ?? '', /^(127\.0\.0\.1|localhost):\d+$/, 'Auth emulator required')
export const db = getFirestore(initializeApp({projectId:project}, randomUUID()))
export async function fixture() {
  const shopId = `live-${randomUUID()}`, epoch = randomUUID(), datasetId = randomUUID()
  const base = db.doc(`shops/${shopId}/liveGenerations/${epoch}`)
  await db.doc(`shops/${shopId}/sync/live`).set({schemaVersion:2, minimumClientProtocol:2, datasetId, epoch, state:'active'})
  await db.doc(`shops/${shopId}/members/admin`).set({active:true,role:'admin',permissions:[]})
  const categoryId=randomUUID()
  await base.collection('publicHeads').doc(`categories-${categoryId}`).set({recordKey:`categories-${categoryId}`,fields:{name:'Synthetic category'},stamps:{name:{editedAtMillis:'1000',counter:'0',actorId:'admin',operationId:randomUUID()}},deleted:false,dependencies:[]})
  const req = (key = `products-${randomUUID()}`, fields = {title:'Pads'}, extras = {}) => ({schemaVersion:2,datasetId,epoch,operationId:randomUUID(),actorUid:'admin',deviceId:'phone',kind:'create',editedAtMillis:String(Date.now()-10000),counter:'0',changes:[{audience:key.startsWith('productCosts-')?'private':'public',recordKey:key,fields:key.startsWith('products-') && (!extras.kind || extras.kind==='create')?{...productFields(key,categoryId),...fields}:fields,dependencies:[]}],...extras})
  return {shopId,epoch,datasetId,base,req,categoryId}
}
export function productFields(key,categoryId) {
  return {title:'Pads',sku:`BP-${key.slice('products-'.length).toUpperCase()}`,description:'Synthetic part',priceRupees:'25',threshold:null,archived:false,categoryAttributes:{categoryId,attributes:{}}}
}
export async function until(fn, label, timeout = 40000) {
  const start = Date.now()
  while (Date.now() - start < timeout) {
    const result = await fn(); if (result) return result
    await new Promise(resolve => setTimeout(resolve,100))
  }
  assert.fail(`Timed out: ${label}`)
}


// Test-only composition for catalog semantic tests. The real signed primary
// callable suite verifies authority, ledger/sequence and stock publication.
// This helper never writes stock itself; ordinary metadata still uses the
// production request processor. Do not use for tests of the direct API fence.
import { processRequest, processAuthorizedPrimaryCatalog } from '../src/process-request.mjs'
export const isPrimaryCatalogFixture = request => request.changes.some(c =>
  c.recordKey.startsWith('products-') && (['create','create-product','delete','restore'].includes(request.kind) || Object.hasOwn(c.fields,'archived')))
export async function catalogTestTransaction(store,shopId,request,privateOpeningCost) {
  return isPrimaryCatalogFixture(request)
    ? store.runTransaction(tx=>processAuthorizedPrimaryCatalog(tx,store,shopId,request,privateOpeningCost))
    : processRequest(store,shopId,request)
}
