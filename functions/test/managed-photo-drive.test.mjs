import test from 'node:test'
import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { makeManagedDriveAdapter, managedDriveBinding } from '../src/managed-photo-drive.mjs'

const scope={projectId:'demo-bikepart-permissions',shopId:'bikepart-shop',datasetId:'dataset-a',epoch:'epoch-a'}
const destination={provider:'drive',accountKey:'primary',folderKey:'folder-a'}
const bytes=Buffer.from('opaque synthetic image bytes')
const reference={sha256:createHash('sha256').update(bytes).digest('hex'),sizeBytes:bytes.length}
const location={...destination,objectKey:'generated-id'}
const op='durable-operation'
function fixture(mode={}) {
  const binding=managedDriveBinding(scope,destination.accountKey)
  const calls=[], folder={id:'folder-a',mimeType:'application/vnd.google-apps.folder',trashed:false,ownedByMe:true,appProperties:{bikepartScope:binding,bikepartPurpose:'live'}}
  const file={id:'generated-id',mimeType:'image/jpeg',trashed:false,ownedByMe:true,parents:['folder-a'],size:String(bytes.length),appProperties:{bikepartScope:binding,bikepartSha256:reference.sha256,bikepartOperation:op}}
  let created=false
  const json=(value,status=200)=>new Response(JSON.stringify(value),{status,headers:{'Content-Type':'application/json'}})
  const fetch=async(url,options)=>{
    const u=new URL(url); calls.push({url:u,options})
    assert.equal(options.redirect,'error')
    assert.equal(options.headers.Authorization,'Bearer synthetic-token')
    if(u.pathname.endsWith('/about'))return json(mode.quota??{storageQuota:{limit:'15000000000',usage:'12345'}})
    if(u.pathname.endsWith('/generateIds')) return json({ids:['generated-id']})
    if(u.pathname.endsWith('/permissions')) return json(mode.permissions??{permissions:[{type:'user',role:'owner'}]})
    if(u.pathname.endsWith('/folder-a')) return json({...folder,...mode.folder})
    if(u.pathname.endsWith('/generated-id') && u.searchParams.get('alt')==='media') {
      if(mode.mediaStatus)return new Response('private provider response',{status:mode.mediaStatus})
      if(mode.media) return new Response(mode.media)
      return new Response(bytes)
    }
    if(u.pathname.endsWith('/generated-id')) return json({...file,...mode.file})
    if(u.pathname==='/upload/drive/v3/files') {
      const data=options.body.toString('latin1')
      assert.match(data,/"id":"generated-id"/);assert.match(data,/"parents":\["folder-a"\]/)
      assert.match(data,/synthetic image bytes/)
      if(created) return json({},409)
      created=true
      if(mode.timeout) throw new Error('synthetic timeout')
      return json({id:'generated-id'})
    }
    throw new Error('unexpected network path')
  }
  const adapter=makeManagedDriveAdapter({scope,destination,subject:'google-subject',credential:async()=>({subject:mode.subject??'google-subject',accessToken:'synthetic-token'}),fetch})
  return {adapter,calls}
}
test('allocate ID separately and retry same pre-reserved ID after 409, verify exact readback',async()=>{
  const f=fixture()
  const key=await f.adapter.allocateObjectKey(scope,destination)
  assert.equal(key,'generated-id')
  const first=await f.adapter.putIfAbsent(scope,destination,reference,op,bytes,key)
  assert.deepEqual(first,location)
  assert.deepEqual(await f.adapter.putIfAbsent(scope,destination,reference,op,bytes,key),location)
  assert.deepEqual(await f.adapter.read(scope,location,reference.sizeBytes),bytes)
  assert.equal(f.calls.filter(c=>c.url.pathname.endsWith('/generateIds')).length,1)
})
test('uncertain create then retry with same reserved ID, no second ID',async()=>{
  const f=fixture({timeout:true})
  await assert.rejects(f.adapter.putIfAbsent(scope,destination,reference,op,bytes,location.objectKey),/retry/)
  assert.deepEqual(await f.adapter.putIfAbsent(scope,destination,reference,op,bytes,location.objectKey),location)
  assert.equal(f.calls.filter(c=>c.url.pathname.endsWith('/generateIds')).length,0)
})
test('wrong scope or destination, missing reservation, wrong subject deny before Drive requests',async()=>{
  const f=fixture()
  await assert.rejects(f.adapter.putIfAbsent(scope,destination,reference,op,bytes),/invalid-photo/)
  await assert.rejects(f.adapter.allocateObjectKey({...scope,datasetId:'other'},destination),/denied/)
  await assert.rejects(f.adapter.read(scope,{...location,folderKey:'foreign'},reference.sizeBytes),/denied/)
  assert.equal(f.calls.length,0)
  const foreign=fixture({subject:'another-subject'})
  await assert.rejects(foreign.adapter.allocateObjectKey(scope,destination),/denied/)
  assert.equal(foreign.calls.length,0)
})
test('wrong folder/file provenance or non-private permission fails closed',async()=>{
  for(const mode of [{folder:{ownedByMe:false}},{permissions:{permissions:[{type:'user',role:'owner'},{type:'anyone',role:'reader'}]}},{permissions:{nextPageToken:'more',permissions:[{type:'user',role:'owner'}]}},{file:{parents:['foreign']}},{file:{driveId:'shared-drive'}},{file:{appProperties:{bikepartScope:'different'}}}]) {
    const f=fixture(mode)
    await assert.rejects(f.adapter.read(scope,location,reference.sizeBytes),/verification-failed/)
    assert.equal(f.calls.some(c=>c.url.searchParams.get('alt')==='media'),false)
  }
})
test('oversize and tampered media denied; never return raw provider body',async()=>{
  for(const media of [Buffer.alloc(bytes.length+1),Buffer.alloc(bytes.length)]) {
    const f=fixture({media})
    await assert.rejects(f.adapter.read(scope,location,reference.sizeBytes),/verification-failed/)
  }
})

test('provider response errors expose only fixed status, not raw response body',async()=>{
  for(const [status,code] of [[401,'reconnect-required'],[403,'denied'],[429,'retry'],[503,'retry'],[404,'verification-failed']]) {
    const adapter=makeManagedDriveAdapter({scope,destination,subject:'sub',credential:async()=>({subject:'sub',accessToken:'synthetic-token'}),fetch:async()=>new Response('private provider payload',{status})})
    await assert.rejects(adapter.allocateObjectKey(scope,destination),error=>error.message===code)
  }
})

test('metadata cap and network stream interruption fail without returning bytes',async()=>{
  let calls=0
  const adapter=makeManagedDriveAdapter({scope,destination,subject:'sub',credential:async()=>({subject:'sub',accessToken:'synthetic-token'}),fetch:async()=>{calls++;return new Response(Buffer.alloc(65537))}})
  await assert.rejects(adapter.allocateObjectKey(scope,destination),/verification-failed/)
  assert.equal(calls,1)
  const interrupted=makeManagedDriveAdapter({scope,destination,subject:'sub',credential:async()=>({subject:'sub',accessToken:'synthetic-token'}),fetch:async()=>new Response(new ReadableStream({start(controller){controller.error(new Error('private transport detail'))}}))})
  await assert.rejects(interrupted.allocateObjectKey(scope,destination),error=>error.message==='retry')
})

import { makeManagedDriveFolderBinder } from '../src/managed-photo-drive.mjs'
test('folder uses explicit pre-reserved Drive ID; verifies owner, purpose and scope even on conflict',async()=>{
  let creates=0
  const binding=managedDriveBinding(scope,destination.accountKey)
  const calls=[]
  const fetch=async(url,options)=>{
    const u=new URL(url);calls.push(u)
    const json=(value,status=200)=>new Response(JSON.stringify(value),{status})
    if(u.pathname.endsWith('/generateIds'))return json({ids:['new-folder']})
    if(u.pathname==='/drive/v3/files'&&options.method==='POST'){
      creates++;const body=JSON.parse(options.body)
      assert.equal(body.id,'new-folder');assert.equal(body.mimeType,'application/vnd.google-apps.folder')
      assert.equal(body.name,'BikePart Staging managed product photos')
      assert.deepEqual(body.appProperties,{bikepartScope:binding,bikepartPurpose:'live'})
      return creates===1?json({id:'new-folder'}):json({},409)
    }
    if(u.pathname.endsWith('/permissions'))return json({permissions:[{type:'user',role:'owner'}]})
    if(u.pathname.endsWith('/new-folder'))return json({id:'new-folder',mimeType:'application/vnd.google-apps.folder',trashed:false,ownedByMe:true,appProperties:{bikepartScope:binding,bikepartPurpose:'live'}})
    throw new Error('unexpected')
  }
  const folder=makeManagedDriveFolderBinder({scope,accountKey:destination.accountKey,subject:'sub',
    folderLabel:'BikePart Staging managed product photos',credential:async()=>({subject:'sub',accessToken:'token'}),fetch})
  assert.equal(await folder.allocateFolderKey(),'new-folder')
  await folder.bindFolder('new-folder',false)
  await folder.bindFolder('new-folder',false)
  await folder.bindFolder('new-folder',true)
  assert.equal(creates,2,'reconnect verifies existing folder without create')
  assert.equal(calls.filter(u=>u.pathname.endsWith('/generateIds')).length,1)
})

test('quota uses the bound private folder and exact about.get storageQuota fields; missing limit is unknown',async()=>{
  const f=fixture()
  assert.deepEqual(await f.adapter.quota(scope,destination),{limitBytes:'15000000000',usageBytes:'12345'})
  const about=f.calls.find(c=>c.url.pathname.endsWith('/about'))
  assert.equal(about.url.searchParams.get('fields'),'storageQuota(limit,usage)')
  assert.equal(await fixture({quota:{storageQuota:{usage:'12345'}}}).adapter.quota(scope,destination),null)
  const foreign=fixture()
  await assert.rejects(foreign.adapter.quota(scope,{...destination,accountKey:'other'}),/denied/)
  assert.equal(foreign.calls.length,0)
})
test('only explicit storage quota/reconnect errors permit fallback; credential transients stay retry',async()=>{
  const adapterFor=async(reason)=>makeManagedDriveAdapter({scope,destination,subject:'sub',credential:async()=>({subject:'sub',accessToken:'synthetic-token'}),
    fetch:async()=>new Response(JSON.stringify({error:{errors:[{reason}]}}),{status:403})})
  for(const [reason,code] of [['storageQuotaExceeded','capacity-exhausted'],['userRateLimitExceeded','retry'],['insufficientPermissions','denied']]){
    await assert.rejects((await adapterFor(reason)).quota(scope,destination),e=>e.message===code)
  }
  for(const [message,expected] of [['retry','retry'],['reconnect-required','reconnect-required'],['session-changed','session-changed'],['unexpected private error','retry']]){
    const adapter=makeManagedDriveAdapter({scope,destination,subject:'sub',credential:async()=>{throw new Error(message)},fetch:async()=>{throw new Error('unexpected network')}})
    await assert.rejects(adapter.quota(scope,destination),e=>e.message===expected)
  }
})

test('explicitly granted private exact-file recovery can read unbound bytes but never broad-list or mutate',async()=>{
  const f=fixture({file:{parents:['other-private-folder'],appProperties:{}}})
  await assert.rejects(f.adapter.read(scope,location,reference.sizeBytes),/verification-failed/)
  assert.deepEqual(await f.adapter.readGranted(scope,destination,location.objectKey,reference),bytes)
  assert.equal(f.calls.some(c=>c.options.method!=='GET'),false)
  assert.equal(f.calls.some(c=>c.url.pathname==='/drive/v3/files'),false)
  for(const mode of [{file:{ownedByMe:false}},{file:{driveId:'shared-drive'}},{permissions:{permissions:[{type:'anyone',role:'reader'}]}},{media:Buffer.from('wrong bytes')},{media:bytes.subarray(0,bytes.length-1)}]) {
    await assert.rejects(fixture(mode).adapter.readGranted(scope,destination,location.objectKey,reference),/verification-failed/)
  }
})

test('granted-file media revocation/denial stops recovery; no provider mutation',async()=>{
  for(const [status,reason] of [[401,'reconnect-required'],[403,'denied'],[503,'retry']]){
    const f=fixture({file:{parents:['other-private-folder'],appProperties:{}},mediaStatus:status})
    await assert.rejects(f.adapter.readGranted(scope,destination,location.objectKey,reference),e=>e.message===reason)
    assert.equal(f.calls.some(c=>c.options.method!=='GET'),false)
  }
})
