import test from 'node:test'
import assert from 'node:assert/strict'
import { makeManagedPhotoSecretStore,makePortableBackupSecretStore,crc32c } from '../src/managed-photo-secrets.mjs'
const scope={projectId:'demo-bikepart-permissions',shopId:'synthetic',datasetId:'dataset',epoch:'epoch'}
const accountKey='account-a',subject='google-subject',refreshToken='synthetic-refresh'
function fixture(mode={}) {
  const calls=[];let secretName,requestName,labels,stored
  const json=(value,status=200)=>new Response(JSON.stringify(value),{status})
  const fetch=async(url,options)=>{
    const u=new URL(url);calls.push({u,options})
    assert.equal(options.headers.Authorization,'Bearer synthetic-cloud-token')
    assert.equal(options.redirect,'error')
    if(options.method==='POST' && u.pathname==='/v1/projects/'+scope.projectId+'/secrets') {
      secretName='projects/123456/secrets/'+u.searchParams.get('secretId')
      requestName='projects/'+scope.projectId+'/secrets/'+u.searchParams.get('secretId')
      labels=JSON.parse(options.body).labels
      return mode.conflict?json({},409):json({name:secretName,labels})
    }
    if(options.method==='GET' && u.pathname==='/v1/'+requestName) return json({name:secretName,labels:mode.foreign?{scope:'wrong'}:labels})
    if(options.method==='POST' && u.pathname==='/v1/'+requestName+':addVersion') {
      stored=JSON.parse(options.body).payload
      assert.equal(Number(stored.dataCrc32c),crc32c(Buffer.from(stored.data,'base64')))
      return json({name:secretName+'/versions/1',state:'ENABLED',clientSpecifiedPayloadChecksum:true})
    }
    if(options.method==='GET' && u.pathname==='/v1/'+requestName+'/versions/1:access') {
      const payload=mode.corrupt?{...stored,dataCrc32c:'0'}:stored
      return json({name:secretName+'/versions/1',payload})
    }
    throw new Error('unexpected endpoint')
  }
  const store=(mode.backup?makePortableBackupSecretStore:makeManagedPhotoSecretStore)({projectId:scope.projectId,projectNumber:mode.projectNumber??'123456',credential:async()=>'synthetic-cloud-token',fetch})
  return {store,calls}
}
test('CRC32C known reference and authenticated create/add/access explicit version',async()=>{
  assert.equal(crc32c(Buffer.from('123456789')),0xe3069283)
  const f=fixture()
  const secretRef=await f.store.store({scope,accountKey,subject,refreshToken})
  assert.match(secretRef,/^projects\/123456\/secrets\/bikepart-photo-[a-f0-9]{64}\/versions\/1$/)
  assert.equal(await f.store.read({scope,accountKey,subject,secretRef}),refreshToken)
})
test('existing secret metadata must match scope and never overwrite another account',async()=>{
  const f=fixture({conflict:true})
  const ref=await f.store.store({scope,accountKey,subject,refreshToken})
  assert.equal(await f.store.read({scope,accountKey,subject,secretRef:ref}),refreshToken)
  const foreign=fixture({conflict:true,foreign:true})
  await assert.rejects(foreign.store.store({scope,accountKey,subject,refreshToken}),/denied/)
  assert.equal(foreign.calls.some(c=>c.u.pathname.endsWith(':addVersion')),false)
})
test('wrong scope/version or corrupted payload cannot disclose refresh token',async()=>{
  const f=fixture({corrupt:true})
  const ref=await f.store.store({scope,accountKey,subject,refreshToken})
  await assert.rejects(f.store.read({scope,accountKey,subject,secretRef:ref}),/verification-failed/)
  const count=f.calls.length
  await assert.rejects(f.store.read({scope:{...scope,projectId:'production'},accountKey,subject,secretRef:ref}),/denied/)
  await assert.rejects(f.store.read({scope,accountKey:'other',subject,secretRef:ref}),/denied/)
  await assert.rejects(f.store.read({scope,accountKey,subject,secretRef:ref.replace(/1$/,'latest')}),/denied/)
  assert.equal(f.calls.length,count)
})

test('backup credential secret namespace is separate, purpose-bound and independent of live epoch',async()=>{
  const f=fixture({backup:true}),backupScope={projectId:scope.projectId,shopId:scope.shopId}
  const request={scope:backupScope,purpose:'backup',accountKey,subject,refreshToken}
  const ref=await f.store.store(request)
  assert.match(ref,/^projects\/123456\/secrets\/bikepart-backup-[a-f0-9]{64}\/versions\/1$/)
  assert.equal(await f.store.read({...request,secretRef:ref}),refreshToken)
  await assert.rejects(f.store.read({...request,purpose:'live',secretRef:ref}),/denied/)
  await assert.rejects(f.store.read({...request,scope,secretRef:ref}),/denied/)
  const live=fixture();await assert.rejects(live.store.read({scope,accountKey,subject,secretRef:ref}),/denied/)
})

test('misconfigured numeric project never redirects either purpose outside fixed project ID',async()=>{
  for(const backup of [false,true]){
    const f=fixture({backup,projectNumber:'654321'})
    const request={scope:backup?{projectId:scope.projectId,shopId:scope.shopId}:scope,accountKey,subject,refreshToken,...(backup?{purpose:'backup'}:{})}
    await assert.rejects(f.store.store(request),/denied/)
    assert.equal(f.calls.length,1)
    assert.equal(f.calls[0].u.pathname,'/v1/projects/'+scope.projectId+'/secrets')
    assert.equal(f.calls.some(c=>c.u.pathname.includes('654321')),false)
    assert.equal(f.calls.some(c=>c.u.pathname.endsWith(':addVersion')),false)
  }
})
test('all version operations use fixed ID while canonical references remain numeric',async()=>{
  for(const backup of [false,true]){
    const f=fixture({backup})
    const request={scope:backup?{projectId:scope.projectId,shopId:scope.shopId}:scope,accountKey,subject,refreshToken,...(backup?{purpose:'backup'}:{})}
    const ref=await f.store.store(request)
    assert.equal(await f.store.read({...request,secretRef:ref}),refreshToken)
    assert.ok(f.calls.every(c=>c.u.pathname.startsWith('/v1/projects/'+scope.projectId+'/secrets')))
    const count=f.calls.length
    await assert.rejects(f.store.read({...request,secretRef:ref.replace('/123456/','/654321/')}),/denied/)
    assert.equal(f.calls.length,count)
  }
})
