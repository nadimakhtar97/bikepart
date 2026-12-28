import test from 'node:test'
import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { assetReference, verifyAssetBytes, stageVerifiedAsset, readVerifiedAsset, MAX_MANAGED_PHOTO_BYTES } from '../src/managed-photo-assets.mjs'

const scope = {projectId:'demo-bikepart-permissions',shopId:'bikepart-shop',datasetId:'dataset-a',epoch:'epoch-a'}
const destination = {provider:'fake',accountKey:'account-a',folderKey:'folder-a'}
const bytes = Buffer.from('synthetic opaque photo bytes')
const operationId = 'op-a'
const request = {scope,destination,reference:{sha256:createHash('sha256').update(bytes).digest('hex'),sizeBytes:bytes.length},operationId,bytes}

function fakeProvider(provider='fake') {
  const objects=new Map()
  const key=(scope,location)=>JSON.stringify([scope.projectId,scope.shopId,scope.datasetId,scope.epoch,location.accountKey,location.folderKey,location.objectKey])
  return { provider, objects, writes:0, reads:0,
    async putIfAbsent(scope, destination, reference, operationId, input) {
      this.writes++
      const location={...destination,objectKey:operationId}
      const id=key(scope,location)
      if (!objects.has(id)) objects.set(id,Buffer.from(input))
      return location
    },
    async read(scope,location,maxBytes) {
      this.reads++
      const value=objects.get(key(scope,location))
      if (!value || value.length>maxBytes) throw new Error('missing-or-oversize')
      return Buffer.from(value)
    },
  }
}

test('bounded immutable reference, rejects empty, oversize, wrong digest/size and noncanonical input',()=>{
  assert.deepEqual(assetReference(bytes),request.reference)
  assert.equal(assetReference(Buffer.alloc(MAX_MANAGED_PHOTO_BYTES)).sizeBytes,500000)
  for(const value of [Buffer.alloc(0),Buffer.alloc(500001),new Uint8Array(4),'abc']) assert.throws(()=>assetReference(value))
  for(const value of [{...request.reference,sha256:request.reference.sha256.toUpperCase()},{...request.reference,sizeBytes:String(bytes.length)},{...request.reference,sizeBytes:bytes.length-1},{...request.reference,fileId:'not-identity'}]) assert.throws(()=>verifyAssetBytes(value,bytes))
  assert.throws(()=>verifyAssetBytes(request.reference,Buffer.alloc(bytes.length)))
  assert.doesNotThrow(()=>verifyAssetBytes(request.reference,bytes))
})

test('verified candidate only after readback; stable operation retry, no duplicated object',async()=>{
  const adapter=fakeProvider()
  const first=await stageVerifiedAsset(adapter,request)
  const second=await stageVerifiedAsset(adapter,request)
  assert.deepEqual(first,second)
  assert.equal(adapter.objects.size,1)
  assert.equal(adapter.reads,2)
  assert.deepEqual(await readVerifiedAsset(adapter,scope,first.location,request.reference),bytes)
  assert.equal(first.reference.sha256,request.reference.sha256)
  assert.equal('revision' in first,false,'registry CAS is separate')
})

test('corrupt readback and wrong destination fail closed',async()=>{
  const adapter=fakeProvider()
  adapter.read=async()=>Buffer.alloc(bytes.length)
  await assert.rejects(stageVerifiedAsset(adapter,request))
  adapter.putIfAbsent=async()=>({...destination,accountKey:'foreign',objectKey:'object'})
  await assert.rejects(stageVerifiedAsset(adapter,request))
  await assert.rejects(stageVerifiedAsset(fakeProvider('another'),request))
})

test('reject invalid scope and bytes before provider I/O',async()=>{
  const adapter=fakeProvider()
  await assert.rejects(stageVerifiedAsset(adapter,{...request,scope:{...scope,datasetId:'../other'}}))
  await assert.rejects(stageVerifiedAsset(adapter,{...request,bytes:Buffer.alloc(bytes.length)}))
  assert.equal(adapter.writes,0)
  assert.equal(adapter.reads,0)
})

test('scope is passed to provider; fake object cannot be read in another dataset',async()=>{
  const adapter=fakeProvider()
  const result=await stageVerifiedAsset(adapter,request)
  await assert.rejects(readVerifiedAsset(adapter,{...scope,datasetId:'dataset-b'},result.location,request.reference))
})

test('copy between adapters stages same bytes, identity unchanged, no source deletion',async()=>{
  const source=fakeProvider()
  const target=fakeProvider('different')
  const original=await stageVerifiedAsset(source,request)
  const content=await readVerifiedAsset(source,scope,original.location,request.reference)
  const moved=await stageVerifiedAsset(target,{...request,destination:{...destination,provider:'different',accountKey:'account-b'},bytes:content})
  assert.deepEqual(moved.reference,original.reference)
  assert.notDeepEqual(moved.location,original.location)
  assert.equal(source.objects.size,1)
  assert.equal(target.objects.size,1)
})

test('a provider cannot substitute a different pre-reserved object key',async()=>{
  const adapter=fakeProvider()
  await assert.rejects(stageVerifiedAsset(adapter,{...request,objectKey:'provider-assigned-id'}),/verification-failed/)
  assert.equal(adapter.reads,0)
})
