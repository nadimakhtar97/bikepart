import {createHash} from 'node:crypto'
import {PORTABLE_CHUNK_MAX_BYTES} from './portable-backup.mjs'
const API='https://www.googleapis.com/drive/v3',UPLOAD='https://www.googleapis.com/upload/drive/v3/files'
const FOLDER='application/vnd.google-apps.folder', MIME='application/octet-stream'
const ALIGN=256*1024, MAX_META=64*1024
const token=value=>typeof value==='string'&&/^[A-Za-z0-9_-]{1,128}$/.test(value)
const hash=value=>typeof value==='string'&&/^[a-f0-9]{64}$/.test(value)
const fail=()=>{throw Error('verification-failed')},deny=()=>{throw Error('denied')}
function scopeCheck(scope){if(!scope||Object.keys(scope).length!==5||scope.provider!=='drive'||!['projectId','shopId','accountKey','folderKey'].every(k=>token(scope[k])))deny()}
export function portableDriveBinding(scope){
  if(!scope||scope.provider!=='drive'||!['projectId','shopId','accountKey'].every(k=>token(scope[k])))deny()
  return createHash('sha256').update(JSON.stringify(['bikepart-portable-backup-v1',scope.projectId,scope.shopId,scope.accountKey,'backup'])).digest('hex')
}
async function json(response){
  if(!response.body)fail();const reader=response.body.getReader(),parts=[];let size=0
  try{for(;;){const part=await reader.read();if(part.done)break;size+=part.value.length;if(size>MAX_META)fail();parts.push(Buffer.from(part.value))}
    try{return JSON.parse(Buffer.concat(parts,size).toString('utf8'))}catch{fail()}
  }finally{await reader.cancel();reader.releaseLock()}
}
function client({scope,subject,credential,fetch}){
  if(typeof subject!=='string'||!subject||typeof credential!=='function'||typeof fetch!=='function')deny()
  const binding=portableDriveBinding(scope)
  async function request(url,{method='GET',body,headers={},allowed=[]}={}){
    let grant;try{grant=await credential()}catch{throw Error('reconnect-required')}
    if(grant?.subject!==subject||typeof grant.accessToken!=='string'||!grant.accessToken||/\s/.test(grant.accessToken))deny()
    let response
    try{response=await fetch(url,{method,body,headers:{Authorization:'Bearer '+grant.accessToken,...headers},redirect:'error',signal:AbortSignal.timeout(30000)})}catch{throw Error('retry')}
    if(response.ok||allowed.includes(response.status))return response
    await response.body?.cancel();if(response.status===401)throw Error('reconnect-required');if(response.status===403)deny();if(response.status===429||response.status>=500)throw Error('retry');fail()
  }
  async function privateMetadata(id){
    const value=await json(await request(API+'/files/'+id+'?fields=id,mimeType,trashed,ownedByMe,driveId,parents,size,appProperties'))
    if(value?.id!==id||value.trashed!==false||value.ownedByMe!==true||value.driveId||value.appProperties?.bikepartScope!==binding||value.appProperties?.bikepartPurpose!=='backup')fail()
    const permission=await json(await request(API+'/files/'+id+'/permissions?pageSize=100&fields=nextPageToken,permissions(type,role)'))
    if(permission?.nextPageToken||!Array.isArray(permission?.permissions)||permission.permissions.length!==1||permission.permissions[0].type!=='user'||permission.permissions[0].role!=='owner')fail()
    return value
  }
  async function allocate(){const value=await json(await request(API+'/files/generateIds?count=1&space=drive&type=files'));if(!Array.isArray(value?.ids)||value.ids.length!==1||!token(value.ids[0]))fail();return value.ids[0]}
  return {request,privateMetadata,allocate,binding}
}
function sessionUrl(value){
  // Only a provider-returned HTTPS upload session at the exact fixed endpoint.
  // Do not persist, log, return to clients or accept arbitrary session URLs.
  let url;try{url=new URL(value)}catch{fail()}
  if(url.origin!=='https://www.googleapis.com'||url.pathname!=='/upload/drive/v3/files'||url.username||url.password||url.hash||url.searchParams.getAll('upload_id').length!==1||!url.searchParams.get('upload_id')||url.searchParams.get('upload_id').length>1024||[...url.searchParams.keys()].some(key=>!['upload_id','uploadType'].includes(key))||url.searchParams.getAll('uploadType').length>1||(url.searchParams.has('uploadType')&&url.searchParams.get('uploadType')!=='resumable'))fail()
  return url.href
}
/** Inactive server-only independent backup adapter. Drive resumable protocol
 * uses 256 KiB aligned requests; interrupted invocation retries same reserved
 * object ID, without persisting/returning sensitive provider session URLs. */
export function makePortableDriveAdapter({backupScope,subject,credential,fetch,maxObjectBytes}){
  scopeCheck(backupScope);if(!Number.isSafeInteger(maxObjectBytes)||maxObjectBytes<1)deny()
  const scope={...backupScope},c=client({scope,subject,credential,fetch})
  function target(args,withLocation=false){
    scopeCheck(args.backupScope);if(Object.keys(scope).some(k=>args.backupScope[k]!==scope[k]))deny()
    if(!['photo','snapshot','manifest'].includes(args.kind)||!hash(args.reference?.sha256)||!Number.isSafeInteger(args.reference.sizeBytes)||args.reference.sizeBytes<1||args.reference.sizeBytes>maxObjectBytes)fail()
    if(withLocation&&(!args.location||Object.keys(args.location).length!==4||!token(args.location.objectKey)||['provider','accountKey','folderKey'].some(k=>args.location[k]!==scope[k])))deny()
  }
  async function folder(){if((await c.privateMetadata(scope.folderKey)).mimeType!==FOLDER)fail()}
  async function file(args){
    const item=await c.privateMetadata(args.location.objectKey)
    if(item.mimeType!==MIME||item.parents?.length!==1||item.parents[0]!==scope.folderKey||item.size!==String(args.reference.sizeBytes)||item.appProperties.bikepartSha256!==args.reference.sha256||item.appProperties.bikepartKind!==args.kind)fail()
  }
  return {
    async allocateObjectKey(args){target(args);await folder();return c.allocate()},
    async putIfAbsent(args){
      target(args,true);await folder()
      const ref=args.reference,metadata={id:args.location.objectKey,name:args.kind+'-'+ref.sha256,mimeType:MIME,parents:[scope.folderKey],appProperties:{bikepartScope:c.binding,bikepartPurpose:'backup',bikepartSha256:ref.sha256,bikepartKind:args.kind}}
      const start=await c.request(UPLOAD+'?uploadType=resumable&ignoreDefaultVisibility=true&fields=id',{method:'POST',headers:{'Content-Type':'application/json; charset=UTF-8','X-Upload-Content-Type':MIME,'X-Upload-Content-Length':String(ref.sizeBytes)},body:JSON.stringify(metadata),allowed:[409]})
      if(start.status===409){await start.body?.cancel();await file(args);return}
      const url=sessionUrl(start.headers.get('location'));await start.body?.cancel()
      const chunk=Buffer.alloc(ALIGN);let used=0,offset=0,total=0;const digest=createHash('sha256')
      async function send(final){
        const part=chunk.subarray(0,used),end=offset+used-1
        const response=await c.request(url,{method:'PUT',body:part,headers:{'Content-Type':MIME,'Content-Length':String(used),'Content-Range':`bytes ${offset}-${end}/${ref.sizeBytes}`},allowed:[308,409]})
        if(response.status===409){await response.body?.cancel();throw Error('retry')}
        if(final){if(!response.ok||(await json(response))?.id!==args.location.objectKey)fail()}
        else{if(response.status!==308||response.headers.get('range')!==`bytes=0-${end}`){await response.body?.cancel();fail()}await response.body?.cancel()}
        offset+=used;used=0
      }
      const source=await args.openSource()
      for await(const bytes of source){
        if(!(bytes instanceof Uint8Array)||bytes.length<1||bytes.length>PORTABLE_CHUNK_MAX_BYTES||bytes.length>ref.sizeBytes-total)fail()
        digest.update(bytes);total+=bytes.length
        let i=0;while(i<bytes.length){const count=Math.min(ALIGN-used,bytes.length-i);chunk.set(bytes.subarray(i,i+count),used);used+=count;i+=count;if(used===ALIGN&&offset+used<ref.sizeBytes)await send(false)}
      }
      if(total!==ref.sizeBytes||digest.digest('hex')!==ref.sha256||used<1)fail()
      await send(true);await folder();await file(args)
    },
    async readRange(args){
      target(args,true);const {offset}=args,size=args.reference.sizeBytes
      if(!Number.isSafeInteger(offset)||offset<0||offset%PORTABLE_CHUNK_MAX_BYTES!==0||offset>=size)fail()
      const count=Math.min(PORTABLE_CHUNK_MAX_BYTES,size-offset),end=offset+count-1
      await folder();await file(args)
      const response=await c.request(API+'/files/'+args.location.objectKey+'?alt=media',{headers:{Range:`bytes=${offset}-${end}`}})
      const length=response.headers.get('content-length')
      if(response.status!==206||response.headers.get('content-range')!==`bytes ${offset}-${end}/${size}`||(length!==null&&length!==String(count))||!response.body){await response.body?.cancel();fail()}
      const reader=response.body.getReader(),bytes=Buffer.alloc(count);let used=0
      try{for(;;){const part=await reader.read();if(part.done)break;if(part.value.length>count-used)fail();bytes.set(part.value,used);used+=part.value.length}if(used!==count)fail()}
      finally{await reader.cancel();reader.releaseLock()}
      await folder();await file(args);return bytes
    },
    async openRead(args){
      target(args,true);await folder();await file(args)
      const response=await c.request(API+'/files/'+args.location.objectKey+'?alt=media'),declared=response.headers.get('content-length')
      if(!response.body||(declared!==null&&declared!==String(args.reference.sizeBytes))){await response.body?.cancel();fail()}
      return (async function*(){
        const reader=response.body.getReader(),digest=createHash('sha256');let total=0
        try{for(;;){const part=await reader.read();if(part.done)break;if(part.value.length>args.reference.sizeBytes-total)fail();total+=part.value.length;digest.update(part.value);for(let off=0;off<part.value.length;off+=PORTABLE_CHUNK_MAX_BYTES)yield Buffer.from(part.value.subarray(off,off+PORTABLE_CHUNK_MAX_BYTES))}
          if(total!==args.reference.sizeBytes||digest.digest('hex')!==args.reference.sha256)fail();await folder();await file(args)
        }finally{await reader.cancel();reader.releaseLock()}
      })()
    },
  }
}

/** Backup-purpose folder creation is separate from live product photo folders.
 * Caller must durably reserve generated ID before bindFolder(false).
 */
export function makePortableDriveFolderBinder({scope,accountKey,subject,folderLabel,credential,fetch}){
  if(!scope||Object.keys(scope).length!==2||!token(scope.projectId)||!token(scope.shopId)||!token(accountKey)||
    !['BikePart portable backups','BikePart Staging portable backups'].includes(folderLabel))deny()
  const c=client({scope:{...scope,provider:'drive',accountKey},subject,credential,fetch})
  return {
    allocateFolderKey:c.allocate,
    async bindFolder(folderKey,existing){
      if(!token(folderKey)||typeof existing!=='boolean')deny()
      if(!existing){const response=await c.request(API+'/files?ignoreDefaultVisibility=true&fields=id',{
        method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({id:folderKey,name:folderLabel,mimeType:FOLDER,appProperties:{bikepartScope:c.binding,bikepartPurpose:'backup'}}),allowed:[409]})
        if(response.status===409)await response.body?.cancel();else if((await json(response))?.id!==folderKey)fail()}
      if((await c.privateMetadata(folderKey)).mimeType!==FOLDER)fail();return folderKey
    },
  }
}
