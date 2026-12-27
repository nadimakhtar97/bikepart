import test from 'node:test'
import assert from 'node:assert/strict'
import {createHash} from 'node:crypto'
import {makePortableDriveAdapter,makePortableDriveFolderBinder,portableDriveBinding} from '../src/portable-backup-drive.mjs'
const scope={projectId:'demo-bikepart',shopId:'shop',provider:'drive',accountKey:'backup',folderKey:'folder'}
const bytes=Buffer.alloc(640*1024+17,79),reference={sha256:createHash('sha256').update(bytes).digest('hex'),sizeBytes:bytes.length}
const location={provider:'drive',accountKey:'backup',folderKey:'folder',objectKey:'object'}
async function* source(){for(let i=0;i<bytes.length;i+=65536)yield bytes.subarray(i,i+65536)}
function fixture(){
  let written=null,metadata=null,received=[],ranges=[],url='https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&upload_id=synthetic-id',purpose='backup',owner=true
  const json=(value,status=200,headers={})=>new Response(JSON.stringify(value),{status,headers})
  const adapter=makePortableDriveAdapter({backupScope:scope,subject:'synthetic-subject',credential:async()=>({subject:'synthetic-subject',accessToken:'fake-access'}),maxObjectBytes:64*1024*1024,
    fetch:async (address,options)=>{
      assert.equal(options.redirect,'error');assert.equal(options.headers.Authorization,'Bearer fake-access')
      const path=new URL(address).pathname
      if(path.endsWith('/permissions'))return json({permissions:[{type:'user',role:owner?'owner':'reader'}]})
      if(path.endsWith('/generateIds'))return json({ids:['object']})
      if(path==='/drive/v3/files/folder')return json({id:'folder',mimeType:'application/vnd.google-apps.folder',trashed:false,ownedByMe:true,appProperties:{bikepartScope:portableDriveBinding(scope),bikepartPurpose:purpose}})
      if(path==='/drive/v3/files/object'&&new URL(address).searchParams.get('alt')==='media'){
        if(options.headers.Range){const match=/^bytes=(\d+)-(\d+)$/.exec(options.headers.Range);assert.ok(match);const start=Number(match[1]),end=Number(match[2]),part=written.subarray(start,end+1);return new Response(part,{status:206,headers:{'content-range':`bytes ${start}-${end}/${written.length}`,'content-length':String(part.length)}})}
        return new Response(written,{headers:{'content-length':String(written.length)}})
      }
      if(path==='/drive/v3/files/object')return metadata?json({...metadata,trashed:false,ownedByMe:true,size:String(written.length)}):json({},404)
      if(path==='/upload/drive/v3/files'&&options.method==='POST'){
        if(metadata)return json({},409)
        metadata=JSON.parse(options.body);received=[];return new Response(null,{headers:{Location:url}})
      }
      if(path==='/upload/drive/v3/files'&&options.method==='PUT'){
        assert.ok(options.body.length<=256*1024);ranges.push(options.headers['Content-Range']);received.push(Buffer.from(options.body))
        const size=received.reduce((n,b)=>n+b.length,0)
        if(size<bytes.length)return new Response(null,{status:308,headers:{Range:`bytes=0-${size-1}`}})
        written=Buffer.concat(received);return json({id:'object'})
      }
      throw Error('unexpected provider URL')
    }});
  return {adapter,ranges,getWritten:()=>written,locationUrl:v=>{url=v},purpose:v=>{purpose=v},owner:v=>{owner=v},corrupt:()=>{written[0]^=1}}
}
const args={backupScope:scope,kind:'photo',reference,location,openSource:source}
test('Drive backup uses private purpose binding and bounded resumable chunks for exact legacy bytes',async()=>{
  const f=fixture();assert.equal(await f.adapter.allocateObjectKey(args),'object');await f.adapter.putIfAbsent(args)
  assert.deepEqual(f.getWritten(),bytes);assert.deepEqual(f.ranges,['bytes 0-262143/655377','bytes 262144-524287/655377','bytes 524288-655376/655377'])
  const chunks=[];for await(const chunk of await f.adapter.openRead(args)){assert.ok(chunk.length<=65536);chunks.push(chunk)}assert.deepEqual(Buffer.concat(chunks),bytes)
  await f.adapter.putIfAbsent({...args,openSource:async()=>{throw Error('do not overwrite')}})
  assert.equal(f.ranges.length,3)
})
test('Drive rejects wrong folder purpose, public permission and forged provider upload URL',async()=>{
  const f=fixture();f.purpose('live');await assert.rejects(f.adapter.allocateObjectKey(args),/verification-failed/);f.purpose('backup');f.owner(false);await assert.rejects(f.adapter.allocateObjectKey(args),/verification-failed/);f.owner(true)
  f.locationUrl('https://example.test/steal?upload_id=secret');await assert.rejects(f.adapter.putIfAbsent(args),/verification-failed/)
  assert.equal(f.ranges.length,0)
})
test('readback rejects changed content and cross-account requests',async()=>{
  const f=fixture();await f.adapter.putIfAbsent(args);f.corrupt();await assert.rejects(async()=>{for await(const chunk of await f.adapter.openRead(args)){}},/verification-failed/)
  await assert.rejects(f.adapter.allocateObjectKey({...args,backupScope:{...scope,accountKey:'other'}}),/denied/)
})

test('separate folder binder creates only reserved private backup folder, reconnect verifies exact identity',async()=>{
  let item=null,creates=0
  const binder=makePortableDriveFolderBinder({scope:{projectId:scope.projectId,shopId:scope.shopId},accountKey:scope.accountKey,subject:'synthetic-subject',folderLabel:'BikePart Staging portable backups',credential:async()=>({subject:'synthetic-subject',accessToken:'fake-access'}),fetch:async(url,options)=>{
    const path=new URL(url).pathname;const json=(value,status=200)=>new Response(JSON.stringify(value),{status})
    if(path.endsWith('/generateIds'))return json({ids:['folder']})
    if(path==='/drive/v3/files'&&options.method==='POST'){creates++;item=JSON.parse(options.body);return json({id:item.id})}
    if(path.endsWith('/permissions'))return json({permissions:[{type:'user',role:'owner'}]})
    if(path.endsWith('/folder'))return json({...item,trashed:false,ownedByMe:true})
    throw Error('unexpected')
  }})
  const folderKey=await binder.allocateFolderKey();assert.equal(folderKey,'folder')
  assert.equal(await binder.bindFolder(folderKey,false),folderKey)
  assert.equal(item.appProperties.bikepartPurpose,'backup');assert.equal(item.appProperties.bikepartScope,portableDriveBinding(scope))
  assert.equal(await binder.bindFolder(folderKey,true),folderKey);assert.equal(creates,1)
  item.appProperties.bikepartPurpose='live';await assert.rejects(binder.bindFolder(folderKey,true),/verification-failed/)
})

test('bounded independent backup range reads validate exact provider response and allow only aligned offsets',async()=>{
  const f=fixture();await f.adapter.putIfAbsent(args)
  const first=await f.adapter.readRange({...args,offset:0});assert.deepEqual(first,bytes.subarray(0,65536))
  const last=await f.adapter.readRange({...args,offset:655360});assert.deepEqual(last,bytes.subarray(655360))
  await assert.rejects(f.adapter.readRange({...args,offset:1}),/verification-failed/)
  await assert.rejects(f.adapter.readRange({...args,offset:bytes.length}),/verification-failed/)
})
