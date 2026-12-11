import assert from 'node:assert/strict'
import { test } from 'node:test'
import { randomUUID } from 'node:crypto'
import { buildCommit, canonical, digest } from '../src/commit.mjs'

function fixture() {
  const request = {datasetId:randomUUID(),epoch:randomUUID(),operationId:randomUUID(),kind:'create'}
  const stamp = {editedAtMillis:'1000',counter:'0',actorId:'admin',operationId:request.operationId}
  const head = {recordKey:`categories-${randomUUID()}`,fields:{name:'Synthetic parts'},stamps:{name:stamp},deleted:false,dependencies:[]}
  return {request,head,stamp}
}

test('incomplete accepted evidence cannot be announced as a complete commit', () => {
  const {request,head} = fixture()
  assert.throws(() => buildCommit(request,'public',1,[{...head,stamps:{}}]), /incomplete-commit/)
  const commit = buildCommit(request,'public',1,[head])
  assert.equal(commit.complete,true)
  const {digest:hash,...body} = commit
  assert.equal(hash,digest(body))
  assert.deepEqual(commit.chunks,[{id:'0',changes:[head]}])
})

test('aggregate dependency manifest cannot exceed the reader budget', () => {
  const {request,head} = fixture()
  const keys = Array.from({length:17},()=>`categories-${randomUUID()}`)
  const heads = [
    {...head,dependencies:keys.slice(0,16)},
    {...head,recordKey:`categories-${randomUUID()}`,dependencies:keys.slice(16)},
  ]
  assert.throws(() => buildCommit(request,'public',1,heads), /commit-dependency-budget/)
  heads[1].dependencies = [keys[0]]
  const commit = buildCommit(request,'public',1,heads)
  assert.deepEqual(commit.dependencies,keys.slice(0,16).sort())
  assert.deepEqual(commit.chunks[0].changes,heads)
})

test('complete manifests require one to sixteen distinct records', () => {
  const {request,head}=fixture()
  assert.throws(()=>buildCommit(request,'public',1,[]),/commit-change-budget/)
  assert.throws(()=>buildCommit(request,'public',1,[head,head]),/duplicate-record/)
  const heads=Array.from({length:17},()=>({...head,recordKey:`categories-${randomUUID()}`}))
  assert.throws(()=>buildCommit(request,'public',1,heads),/commit-change-budget/)
  assert.equal(buildCommit(request,'public',1,heads.slice(0,16)).chunks[0].changes.length,16)
})

test('UTF-8 byte budget includes the digest and rejects one byte over without truncation', () => {
  const {request,stamp} = fixture(), id=randomUUID(), categoryId=randomUUID(), definitionId=randomUUID()
  const fields={title:'Synthetic 😀',description:'',sku:`BP-${id.toUpperCase()}`,priceRupees:'1',threshold:null,archived:false,
    categoryAttributes:{categoryId,attributes:{},historicalAttributes:Array.from({length:100},()=>({id:randomUUID(),definitionId,value:{text:''}}))}}
  const head={recordKey:`products-${id}`,fields,stamps:Object.fromEntries(Object.keys(fields).map(k=>[k,stamp])),deleted:false,
    dependencies:[`categories-${categoryId}`,`attributes-${definitionId}`].sort()}
  const initial=buildCommit(request,'public',1,[head])
  const budget=400*1024
  let remaining=budget-Buffer.byteLength(canonical(initial))
  for(const entry of fields.categoryAttributes.historicalAttributes) {
    const length=Math.min(4096,remaining)
    entry.value.text='x'.repeat(length)
    remaining-=length
  }
  assert.equal(remaining,0,'fixture must reach the exact wire boundary')
  const full=buildCommit(request,'public',1,[head])
  assert.equal(Buffer.byteLength(canonical(full)),budget)
  assert.equal(full.chunks[0].changes[0].fields.categoryAttributes.historicalAttributes.length,100)
  fields.description='x'
  assert.throws(()=>buildCommit(request,'public',1,[head]),/commit-byte-budget/)
})
