import { createHash,randomBytes } from 'node:crypto'
import { MAX_MANAGED_PHOTO_BYTES, verifyAssetBytes } from './managed-photo-assets.mjs'
import { readDriveQuota } from './managed-photo-capacity.mjs'

const API='https://www.googleapis.com/drive/v3'
const UPLOAD='https://www.googleapis.com/upload/drive/v3/files'
const FOLDER='application/vnd.google-apps.folder'
const MAX_METADATA=64*1024
const token=value=>typeof value==='string' && /^[A-Za-z0-9_-]{1,128}$/.test(value)
const hex=value=>typeof value==='string' && /^[a-f0-9]{64}$/.test(value)
const fail=()=>{throw new Error('verification-failed')}
const denied=()=>{throw new Error('denied')}

function checkScope(scope) {
  if (!scope || Object.keys(scope).length!==4 ||
      !['projectId','shopId','datasetId','epoch'].every(key=>token(scope[key]))) denied()
}
export function managedDriveBinding(scope,accountKey) {
  checkScope(scope)
  if(!token(accountKey)) denied()
  return createHash('sha256').update(JSON.stringify([
    'bikepart-managed-photo-v1',scope.projectId,scope.shopId,scope.datasetId,scope.epoch,accountKey,'live',
  ])).digest('hex')
}
async function boundedBytes(response,maxBytes) {
  const declared=response.headers.get('content-length')
  if(declared!==null && (!/^\d+$/.test(declared) || Number(declared)>maxBytes)) {
    await response.body?.cancel()
    fail()
  }
  if(!response.body) fail()
  const reader=response.body.getReader()
  const chunks=[];let size=0
  try {
    for(;;) {
      let chunk
      try {chunk=await reader.read()} catch {throw new Error('retry')}
      const {done,value}=chunk
      if(done) break
      size+=value.byteLength
      if(size>maxBytes) {await reader.cancel();fail()}
      chunks.push(Buffer.from(value))
    }
  } finally {reader.releaseLock()}
  return Buffer.concat(chunks,size)
}
async function json(response) {
  const bytes=await boundedBytes(response,MAX_METADATA)
  try {return JSON.parse(bytes.toString('utf8'))} catch {fail()}
}
function sameScope(a,b) {
  checkScope(a);checkScope(b)
  return ['projectId','shopId','datasetId','epoch'].every(key=>a[key]===b[key])
}

function scopedClient(fetch,binding) {
  async function request(url,accessToken,{method='GET',body,contentType,allowConflict=false}={}) {
    let response
    try {
      response=await fetch(url,{method,headers:{Authorization:'Bearer '+accessToken,
        ...(contentType?{'Content-Type':contentType}:{})},body,redirect:'error',
        signal:AbortSignal.timeout(20000)})
    } catch {throw new Error('retry')}
    if (allowConflict && response.status===409) {await response.body?.cancel();return null}
    if (!response.ok) {
      if(response.status===403) {
        // Only explicit provider reasons justify fallback; never log response contents.
        let reasons
        try {const value=await json(response);reasons=value?.error?.errors?.map(x=>x?.reason)}catch{}
        if(Array.isArray(reasons)&&reasons.length>0&&reasons.every(x=>x==='storageQuotaExceeded'))throw new Error('capacity-exhausted')
        if(Array.isArray(reasons)&&reasons.length>0&&reasons.every(x=>['rateLimitExceeded','userRateLimitExceeded'].includes(x)))throw new Error('retry')
        denied()
      }
      await response.body?.cancel()
      if(response.status===401) throw new Error('reconnect-required')
      if(response.status===429 || response.status>=500) throw new Error('retry')
      fail()
    }
    return response
  }
  async function ownedMetadata(id,accessToken) {
    const url=API+'/files/'+id+'?fields=id,mimeType,trashed,ownedByMe,driveId,parents,size,appProperties'
    const value=await json(await request(url,accessToken))
    if(value?.id!==id || value.trashed!==false || value.ownedByMe!==true ||
        value.driveId) fail()
    const permissions=await json(await request(API+'/files/'+id+'/permissions?pageSize=100&fields=nextPageToken,permissions(type,role)',accessToken))
    if(permissions?.nextPageToken || !Array.isArray(permissions?.permissions) ||
        permissions.permissions.length!==1 || permissions.permissions[0].type!=='user' ||
        permissions.permissions[0].role!=='owner') fail()
    return value
  }
  async function privateMetadata(id,accessToken) {
    const value=await ownedMetadata(id,accessToken)
    if(value.appProperties?.bikepartScope!==binding)fail()
    return value
  }
  return {request,privateMetadata,ownedMetadata}
}

/** Inactive server-only adapter. A credential supplier has already verified the
 * Google subject and holds server-side consent; no Android tokens are accepted.
 * The registry must durably reserve allocateObjectKey() output before invoking
 * putIfAbsent(...,objectKey). Only fixed Drive endpoints and registered folder
 * are reachable. Not exported or connected to production OAuth here.
 */
export function makeManagedDriveAdapter({scope,destination,subject,credential,fetch}) {
  checkScope(scope)
  if (destination?.provider!=='drive' || !token(destination.accountKey) ||
      !token(destination.folderKey) || typeof subject!=='string' || !subject ||
      typeof credential!=='function' || typeof fetch!=='function') denied()
  const boundScope={...scope}, bound={...destination}, binding=managedDriveBinding(boundScope,bound.accountKey)
  function checkTarget(candidateScope,target,hasObject=false) {
    if(!sameScope(candidateScope,boundScope) || target?.provider!=='drive' ||
        target.accountKey!==bound.accountKey || target.folderKey!==bound.folderKey ||
        (hasObject && !token(target.objectKey))) denied()
  }
  async function access() {
    let verified
    try {verified=await credential()} catch(error) {
      if(['denied','session-changed','retry','reconnect-required'].includes(error?.message))throw new Error(error.message)
      throw new Error('retry')
    }
    if(verified?.subject!==subject || typeof verified.accessToken!=='string' ||
        !verified.accessToken || /[\r\n]/.test(verified.accessToken)) denied()
    return verified.accessToken
  }
  const {request,privateMetadata,ownedMetadata}=scopedClient(fetch,binding)
  async function folder(accessToken) {
    const metadata=await privateMetadata(bound.folderKey,accessToken)
    if(metadata.mimeType!==FOLDER || metadata.appProperties?.bikepartPurpose!=='live') fail()
  }
  async function file(id,accessToken,maxBytes,expected,operationId) {
    const metadata=await privateMetadata(id,accessToken)
    if(metadata.mimeType!=='image/jpeg' || !Array.isArray(metadata.parents) ||
        metadata.parents.length!==1 || metadata.parents[0]!==bound.folderKey ||
        metadata.size!==String(maxBytes) || !hex(metadata.appProperties?.bikepartSha256) ||
        (expected && metadata.appProperties.bikepartSha256!==expected.sha256) ||
        (operationId && metadata.appProperties.bikepartOperation!==operationId)) fail()
    return metadata.appProperties.bikepartSha256
  }
  return {
    provider:'drive',
    async quota(candidateScope,target) {
      checkTarget(candidateScope,target)
      const accessToken=await access()
      await folder(accessToken)
      return readDriveQuota(await json(await request(API+'/about?fields=storageQuota(limit,usage)',accessToken)))
    },
    async allocateObjectKey(candidateScope,target) {
      checkTarget(candidateScope,target)
      const accessToken=await access()
      await folder(accessToken)
      const value=await json(await request(API+'/files/generateIds?count=1&space=drive&type=files',accessToken))
      if(!Array.isArray(value?.ids) || value.ids.length!==1 || !token(value.ids[0])) fail()
      return value.ids[0]
    },
    async putIfAbsent(candidateScope,target,reference,operationId,bytes,objectKey) {
      checkTarget(candidateScope,target)
      if(!token(operationId) || !token(objectKey)) throw new Error('invalid-photo')
      verifyAssetBytes(reference,bytes)
      const accessToken=await access()
      await folder(accessToken)
      const boundary='bikepart_'+randomBytes(16).toString('hex')
      const metadata={id:objectKey,name:reference.sha256+'.jpg',mimeType:'image/jpeg',parents:[bound.folderKey],
        appProperties:{bikepartScope:binding,bikepartSha256:reference.sha256,bikepartOperation:operationId}}
      const body=Buffer.concat([Buffer.from('--'+boundary+'\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n'+JSON.stringify(metadata)+'\r\n--'+boundary+'\r\nContent-Type: image/jpeg\r\n\r\n'),bytes,Buffer.from('\r\n--'+boundary+'--\r\n')])
      const response=await request(UPLOAD+'?uploadType=multipart&ignoreDefaultVisibility=true&fields=id',accessToken,
        {method:'POST',body,contentType:'multipart/related; boundary='+boundary,allowConflict:true})
      if(response && (await json(response))?.id!==objectKey) fail()
      await file(objectKey,accessToken,reference.sizeBytes,reference,operationId)
      return {provider:'drive',accountKey:bound.accountKey,folderKey:bound.folderKey,objectKey}
    },
    /** Only explicit Admin recovery uses this exact drive.file-granted object.
     * It may lack managed metadata; verify private ownership, exact bytes and
     * stable parent, then the caller copies into its bound managed folder. */
    async readGranted(candidateScope,target,objectKey,reference) {
      checkTarget(candidateScope,target)
      if(!token(objectKey)||!Number.isSafeInteger(reference?.sizeBytes)||reference.sizeBytes<1||
          reference.sizeBytes>MAX_MANAGED_PHOTO_BYTES)fail()
      const accessToken=await access()
      await folder(accessToken)
      const check=async()=>{
        const value=await ownedMetadata(objectKey,accessToken)
        if(value.mimeType!=='image/jpeg'||value.size!==String(reference.sizeBytes)||
            !Array.isArray(value.parents)||value.parents.length!==1||!token(value.parents[0]))fail()
        return value.parents[0]
      }
      const parent=await check()
      const bytes=await boundedBytes(await request(API+'/files/'+objectKey+'?alt=media',accessToken),reference.sizeBytes)
      verifyAssetBytes(reference,bytes)
      await folder(accessToken)
      if(await check()!==parent)fail()
      return bytes
    },
    async read(candidateScope,location,maxBytes) {
      checkTarget(candidateScope,location,true)
      if(!Number.isSafeInteger(maxBytes) || maxBytes<1 || maxBytes>MAX_MANAGED_PHOTO_BYTES) fail()
      const accessToken=await access()
      await folder(accessToken)
      const sha256=await file(location.objectKey,accessToken,maxBytes)
      const bytes=await boundedBytes(await request(API+'/files/'+location.objectKey+'?alt=media',accessToken),maxBytes)
      verifyAssetBytes({sha256,sizeBytes:maxBytes},bytes)
      await folder(accessToken)
      if(await file(location.objectKey,accessToken,maxBytes)!==sha256) fail()
      return bytes
    },
  }
}

/** New folder IDs are generated and reserved by the enrollment attempt before
 * creation. Existing bound folders are only verified, never recreated by name.
 * Caller supplies trusted account-scoped credential and explicit environment label.
 */
export function makeManagedDriveFolderBinder({scope,accountKey,subject,folderLabel,credential,fetch}) {
  const binding=managedDriveBinding(scope,accountKey)
  if(typeof subject!=='string'||!subject||typeof credential!=='function'||typeof fetch!=='function'||
      !['BikePart managed product photos','BikePart Staging managed product photos'].includes(folderLabel)) denied()
  const {request,privateMetadata}=scopedClient(fetch,binding)
  async function access() {
    let value
    try{value=await credential()}catch{throw new Error('reconnect-required')}
    if(value?.subject!==subject||typeof value.accessToken!=='string'||!value.accessToken||/[\r\n]/.test(value.accessToken))denied()
    return value.accessToken
  }
  return {
    async allocateFolderKey() {
      const accessToken=await access()
      const value=await json(await request(API+'/files/generateIds?count=1&space=drive&type=files',accessToken))
      if(!Array.isArray(value?.ids)||value.ids.length!==1||!token(value.ids[0]))fail()
      return value.ids[0]
    },
    async bindFolder(folderKey,existing) {
      if(!token(folderKey)||typeof existing!=='boolean')denied()
      const accessToken=await access()
      if(!existing){
        const response=await request(API+'/files?ignoreDefaultVisibility=true&fields=id',accessToken,{
          method:'POST',contentType:'application/json',allowConflict:true,body:JSON.stringify({
            id:folderKey,name:folderLabel,mimeType:FOLDER,appProperties:{bikepartScope:binding,bikepartPurpose:'live'},
          })})
        if(response&&(await json(response))?.id!==folderKey)fail()
      }
      const metadata=await privateMetadata(folderKey,accessToken)
      if(metadata.mimeType!==FOLDER||metadata.appProperties?.bikepartPurpose!=='live')fail()
      return folderKey
    },
  }
}
