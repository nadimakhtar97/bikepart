import { createHash } from 'node:crypto'
const API='https://secretmanager.googleapis.com/v1/'
const token=value=>typeof value==='string' && /^[A-Za-z0-9_-]{1,128}$/.test(value)
const credentialValue=value=>typeof value==='string' && value.length>0 && value.length<=8192 && !/\s/.test(value)
const fail=()=>{throw new Error('verification-failed')}
const deny=()=>{throw new Error('denied')}

// Castagnoli CRC32C, for Secret Manager payload transport integrity.
export function crc32c(bytes) {
  let crc=0xffffffff
  for(const byte of bytes) {
    crc^=byte
    for(let i=0;i<8;i++) crc=(crc>>>1)^((crc&1)?0x82f63b78:0)
  }
  return (crc^0xffffffff)>>>0
}
async function json(response) {
  if(!response.body) fail()
  const reader=response.body.getReader(),chunks=[];let size=0
  try {
    for(;;) {
      let part
      try {part=await reader.read()}catch{throw new Error('retry')}
      if(part.done)break
      size+=part.value.byteLength
      if(size>64*1024){await reader.cancel();fail()}
      chunks.push(Buffer.from(part.value))
    }
  } finally{reader.releaseLock()}
  try{return JSON.parse(Buffer.concat(chunks,size).toString('utf8'))}catch{fail()}
}

/** Inactive scoped Secret Manager adapter. Credential is a trusted workload
 * identity (not Google Drive OAuth token); actual IAM setup/ADC wiring requires
 * separate approved activation. Creates/adds only at deterministic namespace;
 * never deletes or reads "latest" or caller-supplied arbitrary secret names.
 */
export function makeManagedPhotoSecretStore(config) {return makePhotoSecretStore(config,false)}
export function makePortableBackupSecretStore(config) {return makePhotoSecretStore(config,true)}
function makePhotoSecretStore({projectId,projectNumber,credential,fetch},backup) {
  if(!token(projectId)||typeof projectNumber!=='string'||!/^\d{1,20}$/.test(projectNumber)||
      typeof credential!=='function'||typeof fetch!=='function') deny()
  function binding(scope,accountKey,subject,purpose) {
    const scopeKeys=backup?['shopId']:['shopId','datasetId','epoch']
    if(!scope||Object.keys(scope).length!==scopeKeys.length+1||scope.projectId!==projectId||
        !scopeKeys.every(key=>token(scope[key]))||!token(accountKey)||!credentialValue(subject)||subject.length>255||
        (backup?purpose!=='backup':purpose==='backup')) deny()
    const hash=createHash('sha256').update(JSON.stringify(backup?['bikepart-backup-secret-v1',projectId,scope.shopId,accountKey,'backup']:
      ['bikepart-photo-secret-v1',projectId,scope.shopId,scope.datasetId,scope.epoch,accountKey])).digest('hex')
    const secretId=(backup?'bikepart-backup-':'bikepart-photo-')+hash
    // Requests are always anchored to the trusted textual project ID.
    // Numeric resource names are only canonical response/ref evidence, never
    // a destination chosen by a configuration typo or stored reference.
    return {secretId,path:'projects/'+projectId+'/secrets/'+secretId,name:'projects/'+projectNumber+'/secrets/'+secretId,scopeKeys,
      labels:{scope:hash.slice(0,48),purpose:backup?'bikepart-backup':'bikepart-photo'}}
  }
  async function request(path,{method='GET',body,allowConflict=false}={}) {
    let access
    try{access=await credential()}catch{deny()}
    if(!credentialValue(access)) deny()
    let response
    try{response=await fetch(API+path,{method,headers:{Authorization:'Bearer '+access,
      ...(body?{'Content-Type':'application/json'}:{})},body:body?JSON.stringify(body):undefined,
      redirect:'error',signal:AbortSignal.timeout(15000)})}catch{throw new Error('retry')}
    if(allowConflict&&response.status===409){await response.body?.cancel();return null}
    if(!response.ok){await response.body?.cancel();if(response.status===429||response.status>=500)throw new Error('retry');deny()}
    return json(response)
  }
  function versionMatches(ref,name) {
    return typeof ref==='string' && ref.startsWith(name+'/versions/') &&
      /^[1-9]\d*$/.test(ref.slice((name+'/versions/').length))
  }
  return {
    async store({scope,accountKey,subject,refreshToken,purpose}) {
      const bound=binding(scope,accountKey,subject,purpose)
      if(!credentialValue(refreshToken))deny()
      const metadata=await request('projects/'+projectId+'/secrets?secretId='+bound.secretId,
        {method:'POST',body:{labels:bound.labels,replication:{automatic:{}}},allowConflict:true})
        ??await request(bound.path)
      if(metadata?.name!==bound.name||metadata.labels?.scope!==bound.labels.scope||
          metadata.labels?.purpose!==bound.labels.purpose)deny()
      const bytes=Buffer.from(JSON.stringify({schemaVersion:1,scope,accountKey,subject,refreshToken,...(backup?{purpose:'backup'}:{})}))
      const result=await request(bound.path+':addVersion',{method:'POST',body:{payload:{
        data:bytes.toString('base64'),dataCrc32c:String(crc32c(bytes)),
      }}})
      if(!versionMatches(result?.name,bound.name)||result.state!=='ENABLED'||
          result.clientSpecifiedPayloadChecksum!==true)fail()
      return result.name
    },
    async read({scope,accountKey,subject,secretRef,purpose}) {
      const bound=binding(scope,accountKey,subject,purpose)
      if(!versionMatches(secretRef,bound.name))deny()
      const version=secretRef.slice((bound.name+'/versions/').length)
      const result=await request(bound.path+'/versions/'+version+':access')
      const data=result?.payload?.data
      if(result?.name!==secretRef||typeof data!=='string'||data.length>32768||
          !/^[A-Za-z0-9+/]+={0,2}$/.test(data))fail()
      const bytes=Buffer.from(data,'base64')
      if(bytes.toString('base64')!==data||String(crc32c(bytes))!==String(result.payload.dataCrc32c))fail()
      let stored
      try{stored=JSON.parse(bytes.toString('utf8'))}catch{fail()}
      if(stored?.schemaVersion!==1||stored.accountKey!==accountKey||stored.subject!==subject||
          (backup?stored.purpose!=='backup':stored.purpose==='backup')||
          !stored.scope||Object.keys(stored.scope).length!==bound.scopeKeys.length+1||
          !['projectId',...bound.scopeKeys].every(k=>stored.scope[k]===scope[k])||
          !credentialValue(stored.refreshToken))deny()
      return stored.refreshToken
    },
  }
}
