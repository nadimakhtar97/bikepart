import test from 'node:test'
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import sharp from 'sharp'
import { memoryStore } from './memory-store.mjs'
import { assetReference } from '../src/managed-photo-assets.mjs'
import { makeManagedPhotoService } from '../src/managed-photo-service.mjs'
import { managedPhotoCallableHandler } from '../src/managed-photo-callable.mjs'

async function fixture() {
  const db=memoryStore(),scope={projectId:'demo-bikepart-permissions',shopId:'synthetic',datasetId:randomUUID(),epoch:randomUUID()}
  const productId=randomUUID(),primary=randomUUID(),secondary=randomUUID(),config={projectId:scope.projectId,shopId:scope.shopId}
  const root='shops/'+scope.shopId, base=root+'/liveGenerations/'+scope.epoch
  db.rows.set(root+'/sync/live',{state:'active',schemaVersion:2,minimumClientProtocol:2,datasetId:scope.datasetId,epoch:scope.epoch})
  db.rows.set(root+'/members/admin',{active:true,role:'admin'})
  db.rows.set(root+'/members/staff',{active:true,role:'staff'})
  db.rows.set(base+'/managedPhotoProtocol/current',{schemaVersion:1,state:'active',datasetId:scope.datasetId,epoch:scope.epoch})
  db.rows.set(base+'/publicHeads/products-'+productId,{recordKey:'products-'+productId,deleted:false})
  const settings=base+'/managedPhotoSettings/current'
  db.rows.set(settings,{schemaVersion:1,datasetId:scope.datasetId,epoch:scope.epoch,primaryAccountKey:primary,accountKeys:[primary,secondary]})
  for(const key of [primary,secondary]) db.rows.set(base+'/managedPhotoAccounts/'+key,{schemaVersion:1,datasetId:scope.datasetId,epoch:scope.epoch,provider:'fake',folderKey:'folder-'+key,purpose:'live',enabled:true,subject:'subject-'+key})
  const auth={app:{options:{projectId:scope.projectId}},verifyIdToken:async token=>({uid:token,aud:scope.projectId})}
  const objects=new Map(),writes=[],allocations=[],quotas=new Map([primary,secondary].map(key=>[key,{limitBytes:'1000000',usageBytes:'0'}]))
  const errors=new Map(),quotaErrors=new Map(),hooks={}
  const keyFor=location=>location.accountKey+':'+location.objectKey
  const providerFactory=async({destination})=>({
    provider:destination.provider,
    async quota(){ const error=quotaErrors.get(destination.accountKey);if(error)throw new Error(error);return quotas.get(destination.accountKey) },
    async allocateObjectKey(){const key=randomUUID();allocations.push({accountKey:destination.accountKey,key});return key},
    async putIfAbsent(_,target,reference,operationId,bytes,key){
      const location={...target,objectKey:key??operationId}
      if(!objects.has(keyFor(location)))objects.set(keyFor(location),Buffer.from(bytes))
      writes.push(location)
      if(hooks.afterWrite)await hooks.afterWrite(location)
      const error=errors.get(destination.accountKey);if(error)throw new Error(error)
      return location
    },
    async readGranted(_,target,id){if(hooks.grantError)throw new Error(hooks.grantError);const bytes=objects.get(keyFor({...target,objectKey:id}));if(!bytes)throw new Error('verification-failed');return Buffer.from(bytes)},
    async read(_,location){const bytes=objects.get(keyFor(location));if(!bytes||hooks.unbound===location.objectKey)throw new Error('verification-failed');if(hooks.onRead)await hooks.onRead(location);return Buffer.from(bytes)},
  })
  const service=makeManagedPhotoService({db,auth,config,capacityPolicy:{headroomBytes:'0',budgetBytes:'1000000'},oauthConfig:{clientId:'synthetic'},folderLabel:'BikePart Staging managed product photos',
    providerFactory,secretStore:{store:async()=>{throw new Error('unexpected secret store')},read:async()=>{throw new Error('unexpected secret read')}},fetch:async()=>{throw new Error('unexpected network')}})
  const bytes=await sharp({create:{width:32,height:16,channels:3,background:'red'}}).jpeg().toBuffer()
  const reference=assetReference(bytes),request={scope,productId,operationId:randomUUID(),reference,bytes}
  const asset=()=>db.rows.get(base+'/managedPhotoAssets/'+reference.sha256)
  const ledger=key=>db.rows.get(base+'/managedPhotoCapacity/'+key)
  return {db,base,scope,primary,secondary,service,request,reference,bytes,objects,writes,allocations,quotas,errors,quotaErrors,asset,ledger,keyFor,settings,hooks}
}

test('known full primary selects approved secondary and records durable committed bytes; dedup reads actual location',async()=>{
  const f=await fixture()
  f.quotas.set(f.primary,{limitBytes:'100',usageBytes:'100'})
  assert.deepEqual(await f.service.upload('admin',f.request),{reference:f.reference})
  assert.equal(f.asset().location.accountKey,f.secondary)
  assert.equal(f.ledger(f.secondary).committedBytes,String(f.reference.sizeBytes))
  assert.equal(f.ledger(f.secondary).reservedBytes,'0')
  assert.equal(f.writes.length,1)
  f.quotas.set(f.primary,{limitBytes:'1000000',usageBytes:'0'})
  assert.deepEqual(await f.service.upload('admin',{...f.request,operationId:randomUUID()}),{reference:f.reference})
  assert.equal(f.writes.length,1)
})

test('unknown quota and transient write never blindly fallback; repeated same operation uses stable candidate',async()=>{
  const f=await fixture()
  f.quotas.set(f.primary,null)
  await assert.rejects(f.service.upload('admin',f.request),/retry/)
  assert.equal(f.writes.length,0)
  f.quotas.set(f.primary,{limitBytes:'1000000',usageBytes:'0'})
  f.errors.set(f.primary,'retry')
  await assert.rejects(f.service.upload('admin',f.request),/retry/)
  assert.equal(f.writes.length,1)
  assert.equal(f.ledger(f.primary).reservedBytes,String(f.reference.sizeBytes))
  f.errors.delete(f.primary)
  await f.service.upload('admin',f.request)
  assert.equal(f.writes[0].accountKey,f.primary)
  assert.deepEqual(f.writes[1],f.writes[0])
  assert.equal(f.allocations.length,1)
  assert.equal(f.ledger(f.primary).reservedBytes,'0')
})

test('capacity failure after uncertain provider write retains reservation and safely tries secondary',async()=>{
  const f=await fixture()
  f.errors.set(f.primary,'capacity-exhausted')
  await f.service.upload('admin',f.request)
  assert.equal(f.asset().location.accountKey,f.secondary)
  assert.equal(f.ledger(f.primary).reservedBytes,String(f.reference.sizeBytes))
  assert.equal(f.ledger(f.secondary).committedBytes,String(f.reference.sizeBytes))
  assert.equal(f.objects.size,2)
  await f.service.upload('admin',f.request)
  assert.equal(f.writes.length,2)
})

test('all full or unknown credentials fail without provider writes, unauthorized staff fails first',async()=>{
  const f=await fixture()
  for(const key of [f.primary,f.secondary])f.quotas.set(key,{limitBytes:'1',usageBytes:'1'})
  await assert.rejects(f.service.upload('staff',f.request),/denied/)
  await assert.rejects(f.service.upload('admin',f.request),/capacity-exhausted/)
  assert.equal(f.writes.length,0)
  f.quotaErrors.set(f.primary,'reconnect-required')
  f.quotas.set(f.secondary,{limitBytes:'1000000',usageBytes:'0'})
  await f.service.upload('admin',f.request)
  assert.equal(f.asset().location.accountKey,f.secondary)
})

test('move copies verified bytes then CAS updates only locator; source retained; retry is idempotent',async()=>{
  const f=await fixture()
  await f.service.upload('admin',f.request)
  const original=f.asset(),head={scope:f.scope,productId:f.request.productId,operationId:randomUUID(),editedAtMillis:'1000',counter:'0',photos:[f.reference]}
  await f.service.publish('admin',head)
  const before=await f.service.readHead('staff',head)
  // Synthetic second provider proves byte copy rather than Drive-only locator rename.
  f.db.rows.get(f.base+'/managedPhotoAccounts/'+f.secondary).provider='second-provider'
  const move={scope:f.scope,reference:f.reference,operationId:randomUUID(),destinationAccountKey:f.secondary,expectedLocationRevision:1}
  await assert.rejects(f.service.move('staff',move),/denied/)
  assert.deepEqual(await f.service.move('admin',move),{status:'moved',reference:f.reference,locationRevision:2})
  const current=f.asset()
  assert.equal(current.location.accountKey,f.secondary)
  assert.equal(current.location.provider,'second-provider')
  assert.deepEqual(current.reference,original.reference)
  assert.deepEqual(f.objects.get(f.keyFor(original.location)),f.bytes)
  assert.deepEqual(f.objects.get(f.keyFor(current.location)),f.bytes)
  assert.deepEqual(f.db.rows.get(f.base+'/managedPhotoRetainedLocations/'+f.reference.sha256+'-1').location,original.location)
  assert.deepEqual(await f.service.readHead('staff',head),before)
  assert.deepEqual(await f.service.readBlob('staff',{scope:f.scope,productId:head.productId,reference:f.reference}),f.bytes)
  const writes=f.writes.length
  await f.service.move('admin',move)
  assert.equal(f.writes.length,writes)
  await assert.rejects(f.service.move('admin',{...move,operationId:randomUUID()}),/session-changed/)
})

test('reconcile only an exact approved file with verified bytes and expected revision; retains old locator',async()=>{
  const f=await fixture()
  await f.service.upload('admin',f.request)
  const old=f.asset(),location={provider:'fake',accountKey:f.secondary,folderKey:'folder-'+f.secondary,objectKey:'granted-file'}
  const request={scope:f.scope,reference:f.reference,operationId:randomUUID(),destinationAccountKey:f.secondary,expectedLocationRevision:1,objectKey:location.objectKey}
  f.objects.set(f.keyFor(location),Buffer.from('wrong'))
  await assert.rejects(f.service.reconcile('admin',request),/verification-failed/)
  assert.deepEqual(f.asset(),old)
  f.objects.set(f.keyFor(location),f.bytes)
  await assert.rejects(f.service.reconcile('staff',request),/denied/)
  assert.deepEqual(await f.service.reconcile('admin',request),{status:'reconciled',reference:f.reference,locationRevision:2})
  assert.deepEqual(f.asset().location,location)
  assert.deepEqual(f.objects.get(f.keyFor(old.location)),f.bytes)
  assert.equal(f.writes.length,1)
  assert.deepEqual(await f.service.reconcile('admin',request),{status:'reconciled',reference:f.reference,locationRevision:2})
})

test('account removal or Admin revocation during candidate write fails publication and retains bytes',async()=>{
  for(const revoke of ['account','admin']){
    const f=await fixture()
    f.hooks.afterWrite=async()=>{
      if(revoke==='account'){
        f.db.rows.set(f.settings,{schemaVersion:1,datasetId:f.scope.datasetId,epoch:f.scope.epoch,
          primaryAccountKey:f.secondary,accountKeys:[f.secondary]})
      }else f.db.rows.get('shops/'+f.scope.shopId+'/members/admin').active=false
    }
    await assert.rejects(f.service.upload('admin',f.request),/session-changed|denied/)
    assert.equal(f.asset(),undefined)
    assert.equal(f.objects.size,1)
    assert.equal(f.ledger(f.primary).reservedBytes,String(f.reference.sizeBytes))
  }
})
test('move tampered source or competing registry revision never switches locator or deletes candidate',async()=>{
  const f=await fixture()
  await f.service.upload('admin',f.request)
  const old=f.asset(),request={scope:f.scope,reference:f.reference,operationId:randomUUID(),destinationAccountKey:f.secondary,expectedLocationRevision:1}
  f.objects.set(f.keyFor(old.location),Buffer.from('tampered'))
  await assert.rejects(f.service.move('admin',request),/verification-failed/)
  assert.deepEqual(f.asset(),old)
  assert.equal(f.writes.length,1)
  f.objects.set(f.keyFor(old.location),f.bytes)
  f.hooks.afterWrite=async(location)=>{
    if(location.accountKey===f.secondary)f.db.rows.set(f.base+'/managedPhotoAssets/'+f.reference.sha256,{...old,locationRevision:2})
  }
  await assert.rejects(f.service.move('admin',request),/session-changed/)
  assert.deepEqual(f.asset().location,old.location)
  assert.equal(f.objects.size,2)
  assert.equal(f.ledger(f.secondary).reservedBytes,String(f.reference.sizeBytes))
  assert.equal(f.db.rows.has(f.base+'/managedPhotoRetainedLocations/'+f.reference.sha256+'-1'),false)
})
test('retained reservation counts against unrelated uploads, no expiry or hidden account addition',async()=>{
  const f=await fixture()
  const nextBytes=await sharp({create:{width:32,height:16,channels:3,background:'blue'}}).jpeg().toBuffer()
  const other={...f.request,operationId:randomUUID(),bytes:nextBytes,reference:assetReference(nextBytes)}
  f.quotas.set(f.primary,{limitBytes:String(f.reference.sizeBytes),usageBytes:'0'})
  f.errors.set(f.primary,'retry')
  await assert.rejects(f.service.upload('admin',f.request),/retry/)
  f.errors.delete(f.primary)
  await f.service.upload('admin',other)
  assert.equal(f.db.rows.get(f.base+'/managedPhotoAssets/'+other.reference.sha256).location.accountKey,f.secondary)
  assert.equal(f.ledger(f.primary).reservedBytes,String(f.reference.sizeBytes))
  assert.equal(f.objects.size,2)
})

test('inactive callable contracts expose only stable refs/status, require Admin and reject arbitrary locator fields',async()=>{
  const f=await fixture()
  await f.service.upload('admin',f.request)
  const call=(action,uid,data)=>managedPhotoCallableHandler(f.service,action)({
    auth:uid?{uid}:null,rawRequest:{headers:{authorization:uid?'Bearer '+uid:undefined}},data,
  })
  const move={scope:f.scope,reference:f.reference,operationId:randomUUID(),destinationAccountKey:f.secondary,expectedLocationRevision:1}
  await assert.rejects(call('move',null,move),e=>e.code==='permission-denied')
  await assert.rejects(call('move','staff',move),e=>e.code==='permission-denied')
  await assert.rejects(call('move','admin',{...move,folderKey:'arbitrary'}),e=>e.code==='invalid-argument')
  assert.deepEqual(await call('move','admin',move),{status:'moved',reference:f.reference,locationRevision:2})
  const reconcile={scope:f.scope,reference:f.reference,operationId:randomUUID(),destinationAccountKey:f.primary,
    expectedLocationRevision:2,objectKey:'specifically-granted'}
  await assert.rejects(call('reconcile','admin',{...reconcile,destinationAccountKey:randomUUID()}),e=>e.code==='permission-denied')
  await assert.rejects(call('reconcile','admin',{...reconcile,objectKey:'https://bad.invalid'}),e=>e.code==='invalid-argument')
  await assert.rejects(call('reconcile','admin',reconcile),e=>e.code==='failed-precondition')
  const target={provider:'fake',accountKey:f.primary,folderKey:'folder-'+f.primary,objectKey:reconcile.objectKey}
  f.objects.set(f.keyFor(target),f.bytes)
  assert.deepEqual(await call('reconcile','admin',reconcile),{status:'reconciled',reference:f.reference,locationRevision:3})
})

test('explicit unbound granted file is verified and copied into managed folder; selected file unchanged',async()=>{
  const f=await fixture()
  await f.service.upload('admin',f.request)
  const old=f.asset(),selected={provider:'fake',accountKey:f.secondary,folderKey:'folder-'+f.secondary,objectKey:'manual-granted'}
  f.objects.set(f.keyFor(selected),f.bytes)
  f.hooks.unbound=selected.objectKey
  const request={scope:f.scope,reference:f.reference,operationId:randomUUID(),destinationAccountKey:f.secondary,expectedLocationRevision:1,objectKey:selected.objectKey}
  assert.deepEqual(await f.service.reconcile('admin',request),{status:'reconciled',reference:f.reference,locationRevision:2})
  assert.notEqual(f.asset().location.objectKey,selected.objectKey)
  assert.deepEqual(f.objects.get(f.keyFor(selected)),f.bytes)
  assert.deepEqual(f.objects.get(f.keyFor(f.asset().location)),f.bytes)
  assert.deepEqual(f.objects.get(f.keyFor(old.location)),f.bytes)
  assert.equal(f.ledger(f.secondary).committedBytes,String(f.reference.sizeBytes))
})

test('unbound reconcile verifies grant and destination quota before writing; partial copy retains reservation/source',async()=>{
  const f=await fixture()
  await f.service.upload('admin',f.request)
  const old=f.asset(),selected={provider:'fake',accountKey:f.secondary,folderKey:'folder-'+f.secondary,objectKey:'exact-grant'}
  f.objects.set(f.keyFor(selected),f.bytes);f.hooks.unbound=selected.objectKey
  const request={scope:f.scope,reference:f.reference,operationId:randomUUID(),destinationAccountKey:f.secondary,expectedLocationRevision:1,objectKey:selected.objectKey}
  for(const reason of ['reconnect-required','denied','retry']){
    f.hooks.grantError=reason
    await assert.rejects(f.service.reconcile('admin',request),e=>e.message===reason)
    assert.deepEqual(f.asset(),old);assert.equal(f.writes.length,1)
  }
  delete f.hooks.grantError
  f.quotas.set(f.secondary,{limitBytes:'1',usageBytes:'1'})
  await assert.rejects(f.service.reconcile('admin',request),/capacity-exhausted/)
  assert.deepEqual(f.asset(),old);assert.equal(f.writes.length,1)
  f.quotas.set(f.secondary,{limitBytes:'1000000',usageBytes:'0'})
  f.hooks.afterWrite=async location=>{if(location.accountKey===f.secondary)f.objects.set(f.keyFor(location),f.bytes.subarray(0,f.bytes.length-1))}
  await assert.rejects(f.service.reconcile('admin',request),/verification-failed/)
  assert.deepEqual(f.asset(),old)
  assert.deepEqual(f.objects.get(f.keyFor(selected)),f.bytes)
  assert.deepEqual(f.objects.get(f.keyFor(old.location)),f.bytes)
  assert.equal(f.ledger(f.secondary).reservedBytes,String(f.reference.sizeBytes))
})
test('unbound reconcile competing revision fails CAS even after verified destination copy',async()=>{
  const f=await fixture()
  await f.service.upload('admin',f.request)
  const old=f.asset(),selected={provider:'fake',accountKey:f.secondary,folderKey:'folder-'+f.secondary,objectKey:'race-grant'}
  f.objects.set(f.keyFor(selected),f.bytes);f.hooks.unbound=selected.objectKey
  f.hooks.afterWrite=async location=>{if(location.accountKey===f.secondary)f.db.rows.set(f.base+'/managedPhotoAssets/'+f.reference.sha256,{...old,locationRevision:2})}
  await assert.rejects(f.service.reconcile('admin',{scope:f.scope,reference:f.reference,operationId:randomUUID(),
    destinationAccountKey:f.secondary,expectedLocationRevision:1,objectKey:selected.objectKey}),/session-changed/)
  assert.deepEqual(f.asset().location,old.location)
  assert.deepEqual(f.objects.get(f.keyFor(selected)),f.bytes)
  assert.equal(f.ledger(f.secondary).reservedBytes,String(f.reference.sizeBytes))
})

test('selected exact bytes reconcile preserves old file, validates hash and same operation, rejects staff/stale revision',async()=>{
 const f=await fixture();await f.service.upload('admin',f.request)
 const old=f.asset(),r={scope:f.scope,reference:f.reference,operationId:randomUUID(),destinationAccountKey:f.secondary,expectedLocationRevision:1,bytes:f.bytes}
 await assert.rejects(f.service.reconcileBytes('staff',r),/denied/)
 await assert.rejects(f.service.reconcileBytes('admin',{...r,bytes:Buffer.alloc(f.bytes.length,1)}),/verification-failed/)
 assert.deepEqual(f.asset(),old);assert.equal(f.writes.length,1)
 // Original provider file unavailable; selected exact bytes recover independently.
 f.hooks.unbound=old.location.objectKey
 const result=await f.service.reconcileBytes('admin',r);assert.equal(result.status,'reconciled');assert.equal(result.locationRevision,2)
 assert.equal(f.asset().location.accountKey,f.secondary);assert.deepEqual(f.objects.get(f.keyFor(old.location)),f.bytes)
 assert.deepEqual(await f.service.reconcileBytes('admin',r),result);assert.equal(f.writes.length,2)
 await assert.rejects(f.service.reconcileBytes('admin',{...r,operationId:randomUUID()}),/session-changed/)
})
test('selected-byte reconcile partial writes, capacity and callable strict base64 fail safely',async()=>{
 const f=await fixture();await f.service.upload('admin',f.request)
 const old=f.asset(),r={scope:f.scope,reference:f.reference,operationId:randomUUID(),destinationAccountKey:f.secondary,expectedLocationRevision:1,bytes:f.bytes}
 f.quotas.set(f.secondary,{limitBytes:'1',usageBytes:'1'});await assert.rejects(f.service.reconcileBytes('admin',r),/capacity-exhausted/);assert.deepEqual(f.asset(),old)
 f.quotas.set(f.secondary,{limitBytes:'1000000',usageBytes:'0'});f.errors.set(f.secondary,'retry');await assert.rejects(f.service.reconcileBytes('admin',r),/retry/);assert.deepEqual(f.asset(),old)
 const candidate=f.writes.at(-1);f.errors.delete(f.secondary)
 const {bytes,...wire}=r,handler=managedPhotoCallableHandler(f.service,'reconcileBytes'),envelope={auth:{uid:'admin'},rawRequest:{headers:{authorization:'Bearer admin'}}}
 await assert.rejects(handler({...envelope,data:{...wire,bytesBase64:'invalid'}}),/invalid-photo/)
 await handler({...envelope,data:{...wire,bytesBase64:bytes.toString('base64')}});assert.deepEqual(f.asset().location,candidate)
 assert.equal(f.ledger(f.secondary).reservedBytes,'0')
})
