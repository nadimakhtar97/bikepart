import test from 'node:test'
import assert from 'node:assert/strict'
import {randomUUID,createHash} from 'node:crypto'
import {initializeApp} from 'firebase-admin/app'
import {getAuth} from 'firebase-admin/auth'
import {getFirestore} from 'firebase-admin/firestore'
import {fixture} from './portable-subset-fixture.mjs'
const projectId='demo-bikepart-permissions',shopId='portable-backup-callable-shop',scope={projectId,shopId}
assert.match(process.env.FIRESTORE_EMULATOR_HOST??'',/^(127\.0\.0\.1|localhost):\d+$/);assert.match(process.env.FIREBASE_AUTH_EMULATOR_HOST??'',/^(127\.0\.0\.1|localhost):\d+$/);assert.equal(process.env.PORTABLE_CALLABLE_EMULATOR,'127.0.0.1:8381')
const app=initializeApp({projectId},randomUUID()),db=getFirestore(app),auth=getAuth(app),shop=db.doc('shops/'+shopId),hash=b=>createHash('sha256').update(b).digest('hex'),ref=b=>({sha256:hash(b),sizeBytes:b.length})
async function actor(role){const email=randomUUID()+'@example.test',password='synthetic-password-only',user=await auth.createUser({email,password});await shop.collection('members').doc(user.uid).set({active:true,role,permissions:[]});const r=await fetch('http://'+process.env.FIREBASE_AUTH_EMULATOR_HOST+'/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=fake',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({email,password,returnSecureToken:true})});assert.equal(r.status,200);return {uid:user.uid,token:(await r.json()).idToken}}
async function request(action,actor,data){const response=await fetch('http://'+process.env.PORTABLE_CALLABLE_EMULATOR+'/'+projectId+'/asia-south2/portableBackup'+action,{method:'POST',headers:{'Content-Type':'application/json',...(actor?{Authorization:'Bearer '+actor.token}:{})},body:JSON.stringify({data})}),body=await response.json();return {status:response.status,body}}
async function call(action,actor,data,expected=200){const {status,body}=await request(action,actor,data);assert.equal(status,expected,action+' '+JSON.stringify(body.error??{}));return body.result}
async function append(admin,captureId,uploadId,data){for(let offset=0;offset<data.length;offset+=65536){const bytes=data.subarray(offset,offset+65536),request={captureId,uploadId,offset,chunkSha256:hash(bytes),bytesBase64:bytes.toString('base64')};assert.deepEqual(await call('AppendChunk',admin,request),{nextOffset:offset+bytes.length});assert.deepEqual(await call('AppendChunk',admin,request),{nextOffset:offset+bytes.length})}}
test('real callable HTTPS protocol: strict synthetic Room subset, exact independent backup and historical ranged restore',async()=>{
  const source={...scope,datasetId:randomUUID(),epoch:randomUUID()},captureId=randomUUID(),capture={captureId,revision:'5',capturedAt:'123',archiveVersion:3,roomVersion:1,roomIdentity:'9402e4560dbc999352e65b901f1f436a'}
  await shop.collection('sync').doc('live').set({state:'active',schemaVersion:2,minimumClientProtocol:2,datasetId:source.datasetId,epoch:source.epoch});await shop.collection('liveGenerations').doc(source.epoch).collection('managedPhotoProtocol').doc('current').set({state:'active',schemaVersion:1,datasetId:source.datasetId,epoch:source.epoch})
  const admin=await actor('admin'),staff=await actor('staff'),restorer=await actor('admin'),photos=[Buffer.alloc(65536+13,17),Buffer.from('synthetic-template-photo')],refs=photos.map(ref)
  const snapshot=fixture(undefined,undefined,{datasetId:source.datasetId,captureId,ref:refs[0],ref2:refs[1]})
  const data={source,capture,accountKey:randomUUID(),snapshot:ref(snapshot)}
  await call('BeginCapture',null,data,403);await call('BeginEnrollment',staff,{scope,accountKey:null},403)
  const enrollment=await call('BeginEnrollment',admin,{scope,accountKey:null}),account=await call('FinishEnrollment',admin,{scope,attemptId:enrollment.attemptId,code:'synthetic-code'});data.accountKey=account.accountKey
  const draft=()=>({...data,capture:{...capture,captureId:randomUUID()}})
  const abandon=async d=>call('CancelCapture',admin,{captureId:d.capture.captureId,descriptor:d})
  const first=draft();assert.deepEqual(await abandon(first),{status:'cancelled',captureId:first.capture.captureId});await call('BeginCapture',admin,first,409)
  const second=draft();await call('BeginCapture',admin,second);assert.deepEqual(await abandon(second),{status:'cancelled',captureId:second.capture.captureId});await call('BeginCapture',admin,second,409)
  const raced=draft(),racedId=raced.capture.captureId
  const [beginRace,cancelRace]=await Promise.all([request('BeginCapture',admin,raced),request('CancelCapture',admin,{captureId:racedId,descriptor:raced})])
  assert.ok([200,409].includes(beginRace.status));assert.equal(cancelRace.status,200);assert.deepEqual(cancelRace.body.result,{status:'cancelled',captureId:racedId})
  assert.deepEqual(await abandon(raced),{status:'cancelled',captureId:racedId});await call('BeginCapture',admin,raced,409)
  assert.deepEqual(await call('ListPendingCaptures',admin,{scope}),{captures:[]})
  const orphan=draft(),orphanId=orphan.capture.captureId,durable=shop.collection('portableBackupCaptures').doc(orphanId)
  await durable.set({state:'pending',verifiedPins:1});await call('CancelCapture',admin,{captureId:orphanId,descriptor:orphan},400)
  assert.equal((await durable.get()).data().verifiedPins,1);assert.equal((await shop.collection('portableBackupIngressJobs').doc(orphanId).get()).exists,false)
  await call('CancelCapture',staff,{captureId:first.capture.captureId,descriptor:first},403)
  await call('CancelCapture',admin,{captureId:first.capture.captureId,descriptor:{...first,snapshot:ref(Buffer.from('different'))}},409)
  const started=await call('BeginCapture',admin,data);assert.equal(started.status,'pending');await append(admin,captureId,started.uploadId,snapshot)
  const sealed=await call('SealSnapshot',admin,{captureId});assert.equal(sealed.totalPins,3);assert.equal(sealed.verifiedPins,1)
  const dependencies=await call('ListDependencies',admin,{captureId,afterIndex:0,limit:100});assert.deepEqual(dependencies.references,[...refs].sort((a,b)=>a.sha256.localeCompare(b.sha256)));await call('CompleteCapture',admin,{captureId},400)
  for(let i=0;i<photos.length;i++){const request={captureId,reference:refs[i]},stage=await call('BeginPhoto',admin,request);await append(admin,captureId,stage.uploadId,photos[i]);assert.deepEqual(await call('SealPhoto',admin,{captureId,uploadId:stage.uploadId}),{status:'verified',reference:refs[i]})}
  const complete=await call('CompleteCapture',admin,{captureId});assert.equal(complete.status,'complete');await call('CancelCapture',admin,{captureId,descriptor:data},409)
  await shop.collection('sync').doc('live').update({datasetId:randomUUID(),epoch:randomUUID()})
  const selection={accountKey:account.accountKey,captureId},history=await call('ListCompletedCaptures',restorer,{scope,accountKey:account.accountKey,afterCaptureId:null,limit:50});assert.equal(history.captures.length,1);assert.equal(history.captures[0].capture.captureId,captureId)
  await call('OpenRestore',staff,selection,403);const opened=await call('OpenRestore',restorer,selection);assert.equal(opened.planDigest,complete.planDigest);assert.deepEqual(opened.snapshot,ref(snapshot));assert.equal(opened.dependencyCount,2)
  assert.deepEqual(await call('ListRestoreDependencies',restorer,{...selection,afterIndex:0,limit:100}),dependencies)
  for(const [kind,bytes] of [['snapshot',snapshot],...photos.map(b=>['photo',b])]){const parts=[];for(let offset=0;offset<bytes.length;offset+=65536){const piece=await call('ReadRestoreChunk',restorer,{...selection,kind,reference:ref(bytes),offset});const chunk=Buffer.from(piece.bytesBase64,'base64');assert.equal(piece.chunkSha256,hash(chunk));parts.push(chunk)}assert.deepEqual(Buffer.concat(parts),bytes)}
  const jobRef=shop.collection('portableBackupIngressJobs').doc(captureId);assert.equal((await jobRef.collection('uploads').doc(started.uploadId).collection('chunks').get()).size,0)
  for(const path of [jobRef.path,shop.collection('portableBackupAccounts').doc(account.accountKey).collection('completedCaptures').doc(captureId).path]){const res=await fetch('http://'+process.env.FIRESTORE_EMULATOR_HOST+'/v1/projects/'+projectId+'/databases/(default)/documents/'+path,{headers:{Authorization:'Bearer '+admin.token}});assert.equal(res.status,403)}
  await call('DisableAccount',admin,{scope,accountKey:account.accountKey});await call('ReadRestoreChunk',restorer,{...selection,kind:'photo',reference:refs[0],offset:0},403)
})
