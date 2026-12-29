import test from 'node:test'
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { memoryStore } from './memory-store.mjs'
import { processRequest, processAuthorizedPrimaryCatalog } from '../src/process-request.mjs'

function fixture() {
  const db=memoryStore(), shopId='synthetic-shop', epoch=randomUUID(),datasetId=randomUUID(),productId=randomUUID(),categoryId=randomUUID()
  const base='shops/'+shopId+'/liveGenerations/'+epoch
  const marker=base+'/managedPhotoProtocol/current',cursor=base+'/managedPhotoCursor/current'
  db.rows.set('shops/'+shopId+'/sync/live',{schemaVersion:2,minimumClientProtocol:2,datasetId,epoch,state:'active'})
  db.rows.set('shops/'+shopId+'/members/admin',{active:true,role:'admin',permissions:[]})
  db.rows.set(base+'/publicHeads/categories-'+categoryId,{recordKey:'categories-'+categoryId,fields:{name:'Synthetic'},stamps:{name:{editedAtMillis:'1000',counter:'0',actorId:'admin',operationId:randomUUID()}},deleted:false,dependencies:[]})
  const request=(key,fields,audience='public',kind='edit',dependencies=[])=>({schemaVersion:2,datasetId,epoch,operationId:randomUUID(),actorUid:'admin',deviceId:'phone',kind,editedAtMillis:String(Date.now()-10000),counter:'0',changes:[{audience,recordKey:key,fields,dependencies}]})
  const product=request('products-'+productId,{title:'Synthetic',sku:'BP-'+productId.toUpperCase(),description:'Synthetic part',priceRupees:'25',threshold:null,archived:false,categoryAttributes:{categoryId,attributes:{}}},'public','create')
  const photo=()=>request('productPhotos-'+productId,{productId,operationId:randomUUID(),version:'1',photos:[{fileId:'legacy',sha256:'a'.repeat(64),sizeBytes:'50'}]},'private','edit',['products-'+productId])
  const cost=()=>request('productCosts-'+productId,{buyingPrice:'180'},'private','edit')
  return {db,shopId,base,marker,cursor,product,photo,cost}
}

test('legacy photo behavior unchanged without managed protocol, terminal replay preserved when marker active',async()=>{
  const f=fixture()
  assert.equal((await f.db.runTransaction(tx=>processAuthorizedPrimaryCatalog(tx,f.db,f.shopId,f.product))).status,'applied')
  const photo=f.photo(), result=await processRequest(f.db,f.shopId,photo)
  assert.equal(result.status,'applied')
  f.db.rows.set(f.marker,{state:'active'})
  assert.deepEqual(await processRequest(f.db,f.shopId,photo),result)
  assert.equal((await processRequest(f.db,f.shopId,f.photo())).code,'managed-photo-active')
  assert.equal((await processRequest(f.db,f.shopId,f.cost())).status,'applied')
})

test('managed cursor fences legacy writes even if marker disappears',async()=>{
  const f=fixture()
  assert.equal((await f.db.runTransaction(tx=>processAuthorizedPrimaryCatalog(tx,f.db,f.shopId,f.product))).status,'applied')
  f.db.rows.set(f.cursor,{revision:1})
  assert.equal((await processRequest(f.db,f.shopId,f.photo())).code,'managed-photo-active')
  assert.equal(f.db.rows.has(f.base+'/privateHeads/productPhotos-'+f.product.changes[0].recordKey.slice(9)),false)
})
