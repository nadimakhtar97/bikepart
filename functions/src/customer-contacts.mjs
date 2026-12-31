import { createHash } from 'node:crypto'
import { legacyKnownRoleAllowsPermission } from './permission-registry.mjs'

// Match Kotlin's Char.isWhitespace trim, including Unicode space separators.
const trimContact=value=>value.replace(/^[\x09-\x0d\x1c-\x20\u00a0\u1680\u2000-\u200a\u2028\u2029\u202f\u205f\u3000]+|[\x09-\x0d\x1c-\x20\u00a0\u1680\u2000-\u200a\u2028\u2029\u202f\u205f\u3000]+$/g,'')
// Match Android's explicitly international or Indian ten-digit mobile input.
export function normalizeContactPhone(raw) {
  if (typeof raw !== 'string') return null
  const input=trimContact(raw)
  if(input.length<8 || input.length>40 || !/^\+?[0-9 ()-]+$/.test(input))return null
  const digits=input.replace(/[^0-9]/g,'')
  if(input.startsWith('+')) {
    if(!/^[1-9][0-9]{7,14}$/.test(digits))return null
    if(digits.startsWith('91') && !/^91[6-9][0-9]{9}$/.test(digits))return null
    return digits
  }
  return /^[6-9][0-9]{9}$/.test(digits)?'91'+digits:null
}
const canonicalPhone=value=>typeof value==='string' && normalizeContactPhone('+'+value)===value
const uuid=value=>typeof value==='string' && /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(value)
const safeLine=(value,limit)=>typeof value==='string' && value.length<=limit && value.isWellFormed() && !/[\x00-\x1f\x7f-\x9f\u2028\u2029]/.test(value)
const exactKeys=(value,keys)=>value && typeof value==='object' && !Array.isArray(value) &&
  Object.keys(value).length===keys.length && keys.every(k=>Object.hasOwn(value,k))
// Contact authorization retains its strict boolean active-membership and receipt evidence checks.
const canCheckout=member=>member?.active===true &&
  legacyKnownRoleAllowsPermission(member.role, member.permissions, 'checkout')
const CONTACT_KEYS=['datasetId','phone','name','address','nameAt','nameSaleId','addressAt','addressSaleId']
const REQUEST_KEYS=['datasetId','epoch','actorUid','saleId','phone','address']
export const customerContactId=phone=>createHash('sha256').update(phone).digest('hex')

// Each optional field has its own monotonic evidence. Empty values never erase remembered details.
export function mergeCustomerContact(prior,event) {
  const value=prior?{...prior}:{datasetId:event.datasetId,phone:event.phone,name:'',address:'',
    nameAt:-1,nameSaleId:'',addressAt:-1,addressSaleId:''}
  for(const field of ['name','address']) {
    const at=field+'At', id=field+'SaleId'
    if(event[field] && (event.recordedAt>value[at] ||
      (event.recordedAt===value[at] && event.saleId>value[id]))) {
      value[field]=event[field];value[at]=event.recordedAt;value[id]=event.saleId
    }
  }
  return value
}
function validProjection(value,datasetId,phone) {
  if(!exactKeys(value,CONTACT_KEYS)||value.datasetId!==datasetId||value.phone!==phone)return false
  return ['name','address'].every(field=>{
    const at=value[field+'At'], id=value[field+'SaleId']
    return safeLine(value[field],field==='name'?80:160) &&
      (value[field] ? Number.isSafeInteger(at)&&at>=0&&uuid(id) : at===-1&&id==='')
  })
}

/** Process one immutable request under current membership and generation checks.
 * Result and projection commit together: trigger retries never edit sales or stock.
 */
export async function processCustomerContactRequest(db,shopId,epoch,saleId) {
  if(!uuid(epoch)||!uuid(saleId))return
  const shop=db.doc('shops/'+shopId)
  const base=shop.collection('liveGenerations').doc(epoch)
  const requestRef=base.collection('customerContactRequests').doc(saleId)
  const resultRef=base.collection('customerContactResults').doc(saleId)
  return db.runTransaction(async tx=>{
    const [requestSnapshot,resultSnapshot,markerSnapshot,saleSnapshot]=await tx.getAll(
      requestRef,resultRef,shop.collection('sync').doc('live'),shop.collection('sales').doc(saleId))
    if(resultSnapshot.exists)return resultSnapshot.data()
    if(!requestSnapshot.exists)return
    const request=requestSnapshot.data()
    const receipt={datasetId:typeof request?.datasetId==='string'?request.datasetId:'',
      epoch,saleId,actorUid:typeof request?.actorUid==='string'?request.actorUid:''}
    const reject=code=>{ const result={...receipt,status:'rejected',code};tx.create(resultRef,result);return result }
    if(!exactKeys(request,REQUEST_KEYS)||!uuid(request.datasetId)||request.epoch!==epoch||
      request.saleId!==saleId||typeof request.actorUid!=='string'||request.actorUid.length<1||
      request.actorUid.length>128||request.actorUid.includes('/')||!canonicalPhone(request.phone)||
      !safeLine(request.address,160))return reject('invalid-request')
    const marker=markerSnapshot.data()
    if(marker?.state!=='active'||marker.schemaVersion!==2||marker.minimumClientProtocol!==2||
      marker.epoch!==epoch||marker.datasetId!==request.datasetId)return reject('inactive-generation')
    const member=(await tx.get(shop.collection('members').doc(request.actorUid))).data()
    if(!canCheckout(member))return reject('checkout-denied')
    const sale=saleSnapshot.data(), proof=sale?.receipt
    if(sale?.outcome!=='confirmed'||sale.actorUid!==request.actorUid||sale.datasetId!==request.datasetId||
      !proof||!Number.isSafeInteger(proof.recordedAt)||proof.recordedAt<0||
      normalizeContactPhone(proof.customerPhone)!==request.phone)return reject('invalid-sale-evidence')
    const contactRef=base.collection('customerContacts').doc(customerContactId(request.phone))
    const previous=await tx.get(contactRef)
    if(previous.exists&&!validProjection(previous.data(),request.datasetId,request.phone))
      return reject('invalid-contact-evidence')
    // A legacy invalid receipt name is absent, so a previously valid name is not replaced.
    const name=typeof proof.customer==='string'?trimContact(proof.customer):''
    const event={datasetId:request.datasetId,phone:request.phone,
      name:safeLine(name,80)?name:'',
      address:trimContact(request.address),recordedAt:proof.recordedAt,saleId}
    const next=mergeCustomerContact(previous.data(),event)
    const result={...receipt,status:'applied'}
    tx.set(contactRef,next)
    tx.create(resultRef,result)
    return result
  })
}
