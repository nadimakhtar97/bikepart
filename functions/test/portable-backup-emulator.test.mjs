import test from 'node:test'
import assert from 'node:assert/strict'
import {createHash,randomUUID} from 'node:crypto'
import {getAuth} from 'firebase-admin/auth'
import {initializeApp} from 'firebase-admin/app'
import {db,fixture,project} from './helpers.mjs'
import {makePortableBackupPlan,requiredBackupObjects,encodePortableBackupManifest} from '../src/portable-backup.mjs'
import {
  reservePortableBackup,findPortableBackupObject,registerPortableBackupPin,readPortableBackupManifest,
  completePortableBackupCapture,loadPortableRestoreMarker,prepareStoredPortableRestore,
} from '../src/portable-backup-store.mjs'

const limits={maxSnapshotBytes:1000000,maxPhotoReferences:100,maxManifestBytes:100000}
const ref=bytes=>({sha256:createHash('sha256').update(bytes).digest('hex'),sizeBytes:bytes.length})
const selection=plan=>({source:plan.source,captureId:plan.capture.captureId,destination:plan.destination})

async function setup(){
  const f=await fixture(),shop=db.doc('shops/'+f.shopId)
  const source={projectId:project,shopId:f.shopId,datasetId:f.datasetId,epoch:f.epoch}
  await f.base.collection('managedPhotoProtocol').doc('current').set({schemaVersion:1,state:'active',datasetId:f.datasetId,epoch:f.epoch})
  const auth=getAuth(initializeApp({projectId:project},randomUUID()))
  async function actor(role){
    const email=randomUUID()+'@example.test',password='synthetic-only-password-123'
    const {uid}=await auth.createUser({email,password})
    await shop.collection('members').doc(uid).set({active:true,role,permissions:[]})
    const response=await fetch(`http://${process.env.FIREBASE_AUTH_EMULATOR_HOST}/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=fake`,
      {method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({email,password,returnSecureToken:true})})
    assert.equal(response.status,200)
    return {uid,token:(await response.json()).idToken}
  }
  const admin=await actor('admin'),staff=await actor('staff'),another=await actor('admin')
  const destination={provider:'fake',accountKey:'independent-backup',folderKey:'synthetic-backup-folder'}
  const accountRef=shop.collection('portableBackupAccounts').doc(destination.accountKey)
  const account={schemaVersion:1,projectId:project,shopId:f.shopId,purpose:'backup',provider:destination.provider,
    folderKey:destination.folderKey,authorizationRevision:1,enabled:true}
  await accountRef.set(account)
  const snapshot=Buffer.from('synthetic local Room business material'),photo=Buffer.from('fake photo bytes exact')
  const photoSets=[{kind:'product',id:randomUUID(),references:[ref(photo)]},{kind:'template',id:randomUUID(),references:[ref(photo)]}]
  function plan(captureId=randomUUID()){
    return makePortableBackupPlan({source,capture:{captureId,revision:'42',capturedAt:'1798416000000',
      archiveVersion:3,roomVersion:1,roomIdentity:'9402e4560dbc999352e65b901f1f436a'},destination,
      snapshot:ref(snapshot),photoSets},limits)
  }
  const blobs=new Map(),reads=[]
  const options={db,auth,config:{projectId:project,shopId:f.shopId},idToken:admin.token,
    openRead:async ({backupScope,location,maxBytes})=>{
      assert.deepEqual(backupScope,{projectId:project,shopId:f.shopId,...destination})
      assert.equal(location.accountKey,destination.accountKey);assert.equal(location.folderKey,destination.folderKey)
      reads.push({kind:location.objectKey,maxBytes})
      const data=blobs.get(location.objectKey)
      if(!data)throw new Error('synthetic missing')
      return [Buffer.from(data)]
    }}
  function candidate(object){
    const location={...destination,objectKey:object.kind+'-'+object.reference.sha256}
    blobs.set(location.objectKey,object.kind==='photo'?photo:snapshot)
    return {kind:object.kind,reference:object.reference,location,locationRevision:1}
  }
  return {...f,source,shop,account,accountRef,admin,staff,another,destination,snapshot,photo,photoSets,
    plan,blobs,reads,options,candidate}
}

async function complete(f,p){
  await reservePortableBackup(f.options,p,limits)
  for(const object of requiredBackupObjects(p,limits))await registerPortableBackupPin(f.options,p,f.candidate(object),limits)
  const manifest=await readPortableBackupManifest(f.options,p,limits)
  const location={...f.destination,objectKey:'manifest-'+p.capture.captureId}
  f.blobs.set(location.objectKey,encodePortableBackupManifest(manifest,limits))
  const marker=await completePortableBackupCapture(f.options,p,{location,locationRevision:1},limits)
  return {marker,manifest,location}
}

test('real transactions converge concurrent duplicate pins, preserve independent dedup and immutable completion',async()=>{
  const f=await setup(),p=f.plan(),objects=requiredBackupObjects(p,limits)
  const statuses=await Promise.all([reservePortableBackup(f.options,p,limits),reservePortableBackup(f.options,p,limits)])
  assert.deepEqual(statuses[0],statuses[1])
  const image=objects.find(object=>object.kind==='photo'),candidate=f.candidate(image)
  const pins=await Promise.all([registerPortableBackupPin(f.options,p,candidate,limits),registerPortableBackupPin(f.options,p,candidate,limits)])
  assert.deepEqual(pins[0],pins[1])
  assert.equal((await f.shop.collection('portableBackupCaptures').doc(p.capture.captureId).get()).data().verifiedPins,1)
  assert.equal((await f.shop.collection('portableBackupObjects').get()).size,1)
  await assert.rejects(readPortableBackupManifest(f.options,p,limits),/backup-incomplete/)
  const second=f.plan()
  await reservePortableBackup(f.options,second,limits)
  const existing=await findPortableBackupObject(f.options,second,{kind:'photo',reference:ref(f.photo)},limits)
  assert.deepEqual(existing,candidate)
  const anotherPin=await registerPortableBackupPin(f.options,second,existing,limits)
  assert.equal(anotherPin.objectId,pins[0].objectId)
  assert.notEqual(anotherPin.pinId,pins[0].pinId)
  await registerPortableBackupPin(f.options,p,f.candidate(objects[0]),limits)
  const manifest=await readPortableBackupManifest(f.options,p,limits),location={...f.destination,objectKey:'manifest'}
  f.blobs.set(location.objectKey,encodePortableBackupManifest(manifest,limits))
  const receipt={location,locationRevision:1}
  const markers=await Promise.all([completePortableBackupCapture(f.options,p,receipt,limits),
    completePortableBackupCapture(f.options,p,receipt,limits)])
  assert.deepEqual(markers[0],markers[1])
  assert.equal((await f.shop.collection('portableBackupObjects').get()).size,2)
  assert.equal((await f.shop.collection('portableBackupPins').get()).size,3)
  const otherLocation={...location,objectKey:'different-manifest'}
  f.blobs.set(otherLocation.objectKey,encodePortableBackupManifest(manifest,limits))
  await assert.rejects(completePortableBackupCapture(f.options,p,{location:otherLocation,locationRevision:1},limits),
    /backup-completion-conflict/)
})

test('genuine Auth, backup-purpose consent and private collections fail closed; restore survives changed live epoch',async()=>{
  const f=await setup(),p=f.plan()
  await assert.rejects(reservePortableBackup({...f.options,idToken:f.staff.token},p,limits),/denied/)
  await f.accountRef.update({purpose:'live'})
  await assert.rejects(reservePortableBackup(f.options,p,limits),/denied/)
  await f.accountRef.update({purpose:'backup'})
  const completed=await complete(f,p)
  const object=requiredBackupObjects(p,limits)[1]
  const paths=[f.accountRef,f.shop.collection('portableBackupCaptures').doc(p.capture.captureId),
    f.shop.collection('portableBackupObjects').doc(object.objectId),f.shop.collection('portableBackupPins').doc(object.pinId)]
  for(const actor of [f.admin,f.staff])for(const path of paths){
    const url='http://'+process.env.FIRESTORE_EMULATOR_HOST+'/v1/projects/'+project+'/databases/(default)/documents/'+path.path
    const headers={Authorization:'Bearer '+actor.token,'Content-Type':'application/json'}
    assert.equal((await fetch(url,{headers})).status,403)
    assert.equal((await fetch(url,{method:'PATCH',headers,body:JSON.stringify({fields:{enabled:{booleanValue:true}}})})).status,403)
  }
  // Synthetic generation replacement only; no live or backup object deletion.
  await f.base.collection('managedPhotoProtocol').doc('current').update({state:'inactive'})
  await f.shop.collection('sync').doc('live').update({datasetId:randomUUID(),epoch:randomUUID()})
  await assert.rejects(reservePortableBackup(f.options,p,limits),/session-changed/)
  const options={...f.options,idToken:f.another.token}
  assert.deepEqual(await loadPortableRestoreMarker(options,selection(p),limits),completed.marker)
  await assert.rejects(loadPortableRestoreMarker({...f.options,idToken:f.staff.token},selection(p),limits),/denied/)
  const staged=new Map();let finished=false,discarded=false
  const staging={
    openObject:async ({kind})=>{
      const bytes=[]
      return {write:async chunk=>bytes.push(chunk),finish:async()=>staged.set(kind,Buffer.concat(bytes))}
    },
    inspectBusinessSnapshot:async()=>({datasetId:f.source.datasetId,capture:p.capture,photoSets:f.photoSets}),
    finish:async()=>{finished=true},discard:async()=>{discarded=true;staged.clear()},
  }
  const result=await prepareStoredPortableRestore(options,selection(p),staging,limits)
  assert.equal(result.state,'verified-staging');assert.equal(finished,true);assert.equal(discarded,false)
  assert.deepEqual(staged.get('snapshot'),f.snapshot);assert.deepEqual(staged.get('photo'),f.photo)
})

test('revocation during provider read prevents count/pin publication; reconnect safely resumes',async()=>{
  const f=await setup(),p=f.plan(),object=requiredBackupObjects(p,limits)[0],candidate=f.candidate(object)
  await reservePortableBackup(f.options,p,limits)
  const revoked={...f.options,openRead:async descriptor=>{
    await f.accountRef.update({enabled:false,authorizationRevision:2})
    return f.options.openRead(descriptor)
  }}
  await assert.rejects(registerPortableBackupPin(revoked,p,candidate,limits),/backup-denied|session-changed/)
  assert.equal((await f.shop.collection('portableBackupPins').get()).size,0)
  assert.equal((await f.shop.collection('portableBackupObjects').get()).size,0)
  assert.equal((await f.shop.collection('portableBackupCaptures').doc(p.capture.captureId).get()).data().verifiedPins,0)
  await f.accountRef.update({enabled:true,authorizationRevision:3})
  await registerPortableBackupPin(f.options,p,candidate,limits)
  assert.equal((await f.shop.collection('portableBackupCaptures').doc(p.capture.captureId).get()).data().verifiedPins,1)
})
