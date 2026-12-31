import { nfkc } from './nfkc.mjs'
import { legacyKnownRoleAllowsPermission } from './permission-registry.mjs'
import { createHash } from 'node:crypto'
import { decimal } from './lww.mjs'
import unicode from './unicode16-fold.json' with {type:'json'}
export class Rejection extends Error { constructor(code) { super(code); this.code = code } }
export const fail = code => { throw new Rejection(code) }
export const uuid = value => typeof value === 'string' && /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(value)
export function liveAliasId(namespace, code) {
  const bytes = createHash('sha256').update(JSON.stringify([namespace, code])).digest()
  bytes[6] = bytes[6] & 0x0f | 0x50
  bytes[8] = bytes[8] & 0x3f | 0x80
  const hex = bytes.toString('hex')
  return `${hex.slice(0,8)}-${hex.slice(8,12)}-${hex.slice(12,16)}-${hex.slice(16,20)}-${hex.slice(20,32)}`
}
export const object = value => value !== null && typeof value === 'object' && !Array.isArray(value) && Object.getPrototypeOf(value) === Object.prototype
export function shape(value, required, optional = []) {
  if (!object(value) || required.some(k => !Object.hasOwn(value, k)) || Object.keys(value).some(k => ![...required,...optional].includes(k))) fail('invalid-shape')
}
export function recordType(key) {
  if (typeof key !== 'string') fail('invalid-key')
  const match = /^(products|categories|attributes|options|makes|models|locations|templates|aliases|productCosts|openingCosts|productPhotos|carts)-(.+)$/.exec(key)
  if (!match || !uuid(match[2])) fail('invalid-key')
  return match[1]
}
export const CART_FIELDS = ['cartId','number','customer','lines','originDeviceId','originLabel','editVersion','terminal']
export const CART_IDENTITY_FIELDS = ['cartId','number','originDeviceId','originLabel']
export const CART_GROUP_FIELDS = {
  header: ['customer','editVersion'],
  lines: ['lines','editVersion'],
  terminal: ['terminal','$deleted'],
}
export function cartGroups(change) {
  if (change.groups === undefined) return null
  if (!Array.isArray(change.groups) || new Set(change.groups).size !== change.groups.length ||
      change.groups.some(group => !Object.hasOwn(CART_GROUP_FIELDS, group))) fail('invalid-cart-group')
  return new Set(change.groups)
}
const text = (v, nullable = false) => { if (!(nullable && v === null) && (typeof v !== 'string' || v.length > 4096)) fail('invalid-text') }
export function categoryNameKey(value) {
  text(value)
  if(!value.isWellFormed() || /[\x00-\x08\x0e-\x1f\x7f]/.test(value))fail('unsupported-category-name')
  const display=nfkc(value).replace(/[\u0009-\u000d\u0020\u0085\u00a0\u1680\u2000-\u200a\u2028\u2029\u202f\u205f\u3000]+/g,' ').replace(/^ | $/g,'')
  if(!display)fail('empty-name')
  return [...display].map(c=>unicode.fold[c]??c).join('')
}
export function validateFields(key, audience, fields) {
  const type = recordType(key)
  if (audience !== (type === 'productCosts' || type === 'openingCosts' || type === 'productPhotos' ? 'private' : type === 'carts' ? 'cart' : 'public')) fail('wrong-audience')
  if (type === 'carts') {
    shape(fields, CART_FIELDS)
    if (fields.cartId !== key.slice('carts-'.length)) fail('invalid-cart-identity')
    decimal(fields.number)
    text(fields.customer)
    if (!Array.isArray(fields.lines) || fields.lines.length > 200) fail('invalid-cart-lines')
    let previousProduct = null
    for (const line of fields.lines) {
      shape(line, ['productId','quantity','quotedPriceRupees'])
      if (!uuid(line.productId)) fail('invalid-cart-lines')
      if (previousProduct !== null && previousProduct >= line.productId) fail('invalid-cart-lines')
      previousProduct = line.productId
      if (decimal(line.quantity) < 1n) fail('invalid-cart-lines')
      decimal(line.quotedPriceRupees)
    }
    if (!uuid(fields.originDeviceId)) fail('invalid-cart-identity')
    text(fields.originLabel)
    decimal(fields.editVersion)
    if (typeof fields.terminal !== 'boolean') fail('invalid-boolean')
    return
  }
  if (type === 'productPhotos') {
    const allowed = ['productId','operationId','version','photos']
    shape(fields, [], allowed)
    // A delete carries no fields; every other presentation is the complete manifest.
    if (Object.keys(fields).length === 0) return
    shape(fields, allowed)
    text(fields.productId)
    if (fields.productId !== key.slice('productPhotos-'.length)) fail('invalid-product-id')
    if (!uuid(fields.operationId)) fail('invalid-operation-id')
    const version = decimal(fields.version)
    if (version > 9007199254740991n) fail('invalid-version')
    if (!Array.isArray(fields.photos) || fields.photos.length > 20) fail('invalid-photos')
    const fileIds = new Set(), hashes = new Set()
    for (const photo of fields.photos) {
      shape(photo, ['fileId','sha256','sizeBytes'])
      if (typeof photo.fileId !== 'string' || !/^[A-Za-z0-9_-]{1,128}$/.test(photo.fileId)) fail('invalid-photo-file-id')
      if (typeof photo.sha256 !== 'string' || !/^[0-9a-f]{64}$/.test(photo.sha256)) fail('invalid-photo-sha256')
      if (typeof photo.sizeBytes !== 'string') fail('invalid-photo-size')
      const size = decimal(photo.sizeBytes)
      if (size < 1n || size > 20971520n) fail('invalid-photo-size')
      if (fileIds.has(photo.fileId)) fail('duplicate-photo-file-id')
      if (hashes.has(photo.sha256)) fail('duplicate-photo-sha256')
      fileIds.add(photo.fileId); hashes.add(photo.sha256)
    }
    return
  }
  if (type === 'openingCosts') {
    shape(fields, ['openingOperationId','buyingPrice'])
    if (!uuid(fields.openingOperationId)) fail('invalid-opening-cost-operation')
    decimal(fields.buyingPrice)
    return
  }
  const allowed = type === 'products' ? ['title','description','sku','priceRupees','threshold','archived','categoryAttributes','fitments','locations'] : type === 'categories' ? ['name','position'] : type === 'attributes' ? ['owner','name','type','required','unit','retired'] : type === 'options' ? ['definitionId','name','retired'] : type === 'models' ? ['makeId','name','retired'] : ['makes','locations'].includes(type) ? ['name','retired'] : type === 'templates' ? ['catalog','retired'] : type === 'aliases' ? ['namespace','code','targetKind','targetId'] : ['buyingPrice']
  shape(fields, [], allowed)
  for (const [key, value] of Object.entries(fields)) {
    if (['priceRupees','buyingPrice','position','threshold'].includes(key)) {
      if (!(key === 'threshold' && value === null)) decimal(value)
    } else if (['archived','required','retired'].includes(key)) { if (typeof value !== 'boolean') fail('invalid-boolean') }
    else if(key === 'owner') { shape(value,['categoryId','productId']); if(!uuid(value.categoryId) || !(value.productId===null || uuid(value.productId)))fail('invalid-owner') }
    else if(['definitionId','makeId'].includes(key)) {if(!uuid(value))fail('invalid-reference')}
    else if(key === 'namespace') {if(typeof value!=='string' || !value.trim() || value.length>4096 || value.toLowerCase()==='bikepart')fail('invalid-namespace')}
    else if(key === 'code') {if(typeof value!=='string' || value.length===0 || value.length>4096 || value.toLowerCase().startsWith('bikepart:'))fail('invalid-code')}
    else if(key === 'targetKind') {if(!['Product','Template'].includes(value))fail('invalid-target-kind')}
    else if(key === 'targetId') {if(!uuid(value))fail('invalid-reference')}
    else if(key === 'type') {if(!['Text','Decimal','SingleChoice','MultipleChoice'].includes(value))fail('invalid-attribute-type')}
    else if(['fitments','locations'].includes(key)) {
      if(!Array.isArray(value) || value.length>100 || value.some((v,i)=>!uuid(v) || i>0 && value[i-1]>=v))fail('invalid-reference-set')
    }
    else if (key === 'catalog') {
      validateTemplate(value)
    }
    else if (key === 'categoryAttributes') {
      shape(value, ['categoryId','attributes'],['historicalAttributes'])
      if (!uuid(value.categoryId)) fail('invalid-reference')
      if (!object(value.attributes) || Object.keys(value.attributes).length>100) fail('invalid-attributes')
      for(const [id,v] of Object.entries(value.attributes)){if(!uuid(id))fail('invalid-reference');validateValue(v)}
      if(value.historicalAttributes!==undefined){
        if(!Array.isArray(value.historicalAttributes) || value.historicalAttributes.length>100)fail('history-budget')
        const ids=new Set()
        for(const h of value.historicalAttributes){shape(h,['id','definitionId','value']);if(!uuid(h.id)||!uuid(h.definitionId)||ids.has(h.id))fail('invalid-history');ids.add(h.id);validateValue(h.value)}
      }
    }
    else { text(value); if (key==='name') categoryNameKey(value); else if (key==='title' && !value.trim()) fail('empty-name') }
  }
  if(type === 'aliases' && Object.hasOwn(fields,'namespace') && Object.hasOwn(fields,'code') &&
    key.slice('aliases-'.length) !== liveAliasId(fields.namespace, fields.code)) fail('alias-identity-mismatch')
}
function validateTemplate(value) {
  shape(value,['version','title','category','description','models','history','fields','values'])
  if(value.version!==1 || !uuid(value.category)) fail('invalid-template')
  text(value.title); text(value.description)
  if(!Array.isArray(value.models) || value.models.some(uuidCheckFalse)) fail('invalid-template')
  if(!Array.isArray(value.history) || !object(value.values) || !Array.isArray(value.fields)) fail('invalid-template')
  for(const [id,v] of Object.entries(value.values)){if(!uuid(id))fail('invalid-template');validateValue(v)}
  const definitions=new Set()
  for(const field of value.fields){
    shape(field,['id','name','type','required','unit','options'])
    if(!uuid(field.id) || definitions.has(field.id) || typeof field.name!=='string' || typeof field.required!=='boolean' || !['Text','Decimal','SingleChoice','MultipleChoice'].includes(field.type) || !Array.isArray(field.options)) fail('invalid-template')
    definitions.add(field.id); text(field.name); text(field.unit)
    const options=new Set()
    for(const option of field.options){shape(option,['id','name']);if(!uuid(option.id)||options.has(option.id))fail('invalid-template');options.add(option.id);text(option.name)}
  }
  const history=new Set()
  for(const item of value.history){shape(item,['id','definition','value']);if(!uuid(item.id)||!uuid(item.definition)||history.has(item.id))fail('invalid-template');history.add(item.id);validateValue(item.value)}
}
const uuidCheckFalse = value => !uuid(value)
export function validateValue(v) {
  if(!object(v) || Object.keys(v).length!==1)fail('invalid-attribute-value')
  if(Object.hasOwn(v,'text'))text(v.text)
  else if(Object.hasOwn(v,'decimal')){if(typeof v.decimal!=='string'||! /^[+-]?[0-9]{1,18}(\.[0-9]{1,12})?$/.test(v.decimal))fail('invalid-exact-decimal')}
  else if(Object.hasOwn(v,'choices')){if(!Array.isArray(v.choices)||v.choices.length>100||v.choices.some(x=>!uuid(x))||new Set(v.choices).size!==v.choices.length)fail('invalid-choices')}
  else fail('invalid-attribute-value')
}
export function dependencies(change, fields = change.fields) {
  const refs = [...change.dependencies]
  if (fields.catalog) {
    refs.push(`categories-${fields.catalog.category}`)
    for(const id of fields.catalog.models)refs.push(`models-${id}`)
    for(const id of Object.keys(fields.catalog.values))refs.push(`attributes-${id}`)
    for(const item of fields.catalog.history)refs.push(`attributes-${item.definition}`)
  }
  if (fields.categoryAttributes) {
    refs.push(`categories-${fields.categoryAttributes.categoryId}`)
    for(const [id,v] of [...Object.entries(fields.categoryAttributes.attributes),...(fields.categoryAttributes.historicalAttributes??[]).map(h=>[h.definitionId,h.value])]) {
      refs.push(`attributes-${id}`)
      for(const option of v.choices??[])refs.push(`options-${option}`)
    }
  }
  if(fields.owner) {refs.push(`categories-${fields.owner.categoryId}`);if(fields.owner.productId)refs.push(`products-${fields.owner.productId}`)}
  if(fields.definitionId)refs.push(`attributes-${fields.definitionId}`)
  if(fields.makeId)refs.push(`makes-${fields.makeId}`)
  if(recordType(change.recordKey) === 'aliases' && fields.targetKind && fields.targetId)
    refs.push(`${fields.targetKind === 'Product' ? 'products' : 'templates'}-${fields.targetId}`)
  for(const id of fields.fitments??[])refs.push(`models-${id}`)
  for(const id of fields.locations??[])refs.push(`locations-${id}`)
  if (recordType(change.recordKey) === 'productCosts' || recordType(change.recordKey) === 'openingCosts') refs.push(`products-${change.recordKey.split('-').slice(1).join('-')}`)
  if (recordType(change.recordKey) === 'productPhotos') refs.push(`products-${change.recordKey.slice('productPhotos-'.length)}`)
  return [...new Set(refs)].sort()
}
export function validateRequest(r, now = Date.now()) {
  shape(r, ['schemaVersion','datasetId','epoch','operationId','actorUid','deviceId','kind','editedAtMillis','counter','changes'])
  if (r.schemaVersion !== 2 || !uuid(r.datasetId) || !uuid(r.epoch) || !uuid(r.operationId)) fail('invalid-envelope')
  for (const id of [r.actorUid,r.deviceId]) if (typeof id !== 'string' || !/^[A-Za-z0-9_:.@-]{1,128}$/.test(id)) fail('invalid-identity')
  if (!['create','edit','delete','restore','create-product'].includes(r.kind)) fail('unsupported-kind')
  if (decimal(r.editedAtMillis) > BigInt(now) + 300000n) fail('clock-skew')
  decimal(r.counter)
  if (!Array.isArray(r.changes) || !r.changes.length || r.changes.length > 16) fail('change-budget')
  const seen = new Set()
  for (const c of r.changes) {
    shape(c, ['audience','recordKey','fields','dependencies'], ['groups'])
    if(['delete','restore'].includes(r.kind) && recordType(c.recordKey) === 'aliases') fail('unsupported-alias-lifecycle')
    if (c.groups !== undefined && recordType(c.recordKey) !== 'carts') fail('invalid-cart-group')
    if (recordType(c.recordKey) === 'carts') cartGroups(c)
    if (r.kind==='create-product' && recordType(c.recordKey)==='products') {
      const {openingStock,...fields}=c.fields
      shape(openingStock,['quantity','recordedAtMillis'])
      decimal(openingStock.quantity);decimal(openingStock.recordedAtMillis)
      validateHead(c.recordKey,c.audience,fields)
      if(fields.archived!==false)fail('unsupported-created-lifecycle')
    } else validateFields(c.recordKey,c.audience,c.fields)
    if (seen.has(c.recordKey)) fail('duplicate-record'); seen.add(c.recordKey)
    if (!Array.isArray(c.dependencies) || c.dependencies.length > 16) fail('dependency-budget')
    for (const key of c.dependencies) if (['productCosts','openingCosts'].includes(recordType(key))) fail('private-dependency')
    if (recordType(c.recordKey) === 'openingCosts') {
      if (r.kind !== 'edit' || c.dependencies.length !== 1 || c.dependencies[0] !== `products-${c.recordKey.slice('openingCosts-'.length)}`) fail('invalid-opening-cost-request')
    }
    if (recordType(c.recordKey) === 'aliases' && ['namespace','code','targetKind','targetId'].every(k => Object.hasOwn(c.fields,k))) {
      const expected = `${c.fields.targetKind === 'Product' ? 'products' : 'templates'}-${c.fields.targetId}`
      if (c.dependencies.length !== 1 || c.dependencies[0] !== expected) fail('invalid-alias-dependency')
    }
    if (r.kind === 'delete' && Object.keys(c.fields).length && recordType(c.recordKey) !== 'carts') fail('delete-with-fields')
  }
  if(r.kind==='create-product') {
    const products=r.changes.filter(c=>recordType(c.recordKey)==='products')
    const categories=r.changes.filter(c=>recordType(c.recordKey)==='categories')
    if(products.length!==1 || categories.length>1 || r.changes.some(c=>!['products','categories','attributes','options','makes','models','locations'].includes(recordType(c.recordKey))) ||
      categories.some(c=>c.recordKey!==`categories-${products[0].fields.categoryAttributes.categoryId}`)) fail('invalid-create-product')
    for(const c of r.changes.filter(c=>recordType(c.recordKey)!=='products'))validateHead(c.recordKey,c.audience,c.fields)
    const product=products[0],categoryId=product.fields.categoryAttributes.categoryId,productId=product.recordKey.slice('products-'.length)
    const definitions=new Set([...Object.keys(product.fields.categoryAttributes.attributes),...(product.fields.categoryAttributes.historicalAttributes??[]).map(h=>h.definitionId)])
    for(const c of r.changes) {
      if(recordType(c.recordKey)==='attributes' && (c.fields.owner.categoryId!==categoryId || c.fields.owner.productId!==null && c.fields.owner.productId!==productId))fail('invalid-create-product')
      if(recordType(c.recordKey)==='attributes')definitions.add(c.recordKey.slice('attributes-'.length))
    }
    for(const c of r.changes)if(recordType(c.recordKey)==='options' && !definitions.has(c.fields.definitionId))fail('invalid-create-product')
    const models=new Set(product.fields.fitments??[]),locations=new Set(product.fields.locations??[])
    const makes=new Set(r.changes.filter(c=>recordType(c.recordKey)==='models' && models.has(c.recordKey.slice('models-'.length))).map(c=>c.fields.makeId))
    for(const c of r.changes) {
      const type=recordType(c.recordKey),id=c.recordKey.slice(type.length+1)
      if(type==='models' && !models.has(id) || type==='locations' && !locations.has(id) || type==='makes' && !makes.has(id))fail('invalid-create-product')
    }
  }
  if (Buffer.byteLength(JSON.stringify(r)) > 100 * 1024) fail('byte-budget')
  return r
}
export function canWrite(member, audience) {
  // Keep the historical active-field test and Admin-only private audience boundary.
  // Strict membership shape/revision migration is a distinct reviewed change.
  return !!member?.active && legacyKnownRoleAllowsPermission(member.role, member.permissions, 'editProducts') &&
    (member.role === 'admin' || audience === 'public')
}
export function validateHead(key, audience, fields) {
  validateFields(key, audience, fields)
  const required = recordType(key) === 'carts' ? CART_FIELDS : recordType(key) === 'products' ? ['title','description','sku','priceRupees','threshold','archived','categoryAttributes'] : recordType(key) === 'categories' ? ['name'] : recordType(key) === 'attributes' ? ['owner','name','type','required','unit','retired'] : recordType(key) === 'options' ? ['definitionId','name','retired'] : recordType(key) === 'models' ? ['makeId','name','retired'] : recordType(key) === 'templates' ? ['catalog','retired'] : recordType(key) === 'aliases' ? ['namespace','code','targetKind','targetId'] : recordType(key) === 'openingCosts' ? ['openingOperationId','buyingPrice'] : recordType(key) === 'productPhotos' ? ['productId','operationId','version','photos'] : ['makes','locations'].includes(recordType(key)) ? ['name','retired'] : ['buyingPrice']
  if (required.some(k => !Object.hasOwn(fields,k))) fail('incomplete-record')
  if(recordType(key)==='products' && fields.sku!==`BP-${key.slice('products-'.length).toUpperCase()}`) fail('immutable-sku')
}
