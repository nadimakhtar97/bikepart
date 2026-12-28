import {createHash,randomUUID} from 'node:crypto'
import {mkdtemp,open,rm} from 'node:fs/promises'
import {createReadStream} from 'node:fs'
import {tmpdir} from 'node:os'
import {join} from 'node:path'
import {digest} from './commit.mjs'
import {verifyManagedPhotoToken,authorizeManagedPhoto} from './managed-photo-auth.mjs'
import {makePortableBackupPlan,validatePortableBackupPlan,requiredBackupObjects,requiredBackupObject,PORTABLE_CHUNK_MAX_BYTES} from './portable-backup.mjs'
import {makePortableBackupService} from './portable-backup-service.mjs'
import {inspectPortableBusinessSubset,MAX_BUSINESS_SUBSET_BYTES,MAX_SUBSET_MANIFEST_BYTES} from './portable-backup-subset.mjs'
export const PORTABLE_BACKUP_LIMITS=Object.freeze({maxSnapshotBytes:MAX_BUSINESS_SUBSET_BYTES,maxPhotoReferences:10000,maxManifestBytes:MAX_SUBSET_MANIFEST_BYTES})
const CHUNK=PORTABLE_CHUNK_MAX_BYTES,MAX_PLAN=MAX_SUBSET_MANIFEST_BYTES,MAX_ACTIVE=2,CLEAN_BATCH=100
const uuid=v=>typeof v==='string'&&/^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/.test(v)
const token=v=>typeof v==='string'&&/^[A-Za-z0-9_-]{1,128}$/.test(v)
const sha=v=>typeof v==='string'&&/^[a-f0-9]{64}$/.test(v)
const int=v=>Number.isSafeInteger(v)&&v>=0
const fail=code=>{throw Error(code)}
const invalid=()=>fail('invalid-portable-backup')
const same=(a,b)=>digest(a)===digest(b)
const hash=b=>createHash('sha256').update(b).digest('hex')
const offsetKey=offset=>String(offset).padStart(12,'0')
function shape(v,keys){if(!v||typeof v!=='object'||Array.isArray(v)||Object.keys(v).length!==keys.length||keys.some(k=>!Object.hasOwn(v,k)))invalid()}
function chunkBytes(value){if(typeof value!=='string'||value.length<4||value.length>4*Math.ceil(CHUNK/3)||value.length%4!==0||!/^[A-Za-z0-9+/]+={0,2}$/.test(value))invalid();const bytes=Buffer.from(value,'base64');if(!bytes.length||bytes.length>CHUNK||bytes.toString('base64')!==value)invalid();return bytes}
function status(job,upload){return {captureId:job.capture.captureId,status:job.state==='complete'?'complete':job.state==='snapshot-verified'?'snapshot-verified':'pending',uploadId:job.state==='pending'?upload.uploadId:null,nextOffset:job.state==='pending'?upload.nextOffset:job.snapshot.sizeBytes}}
const photoStatus=(upload)=>({status:upload.state==='verified'?'verified':'pending',uploadId:upload.state==='verified'?null:upload.uploadId,nextOffset:upload.nextOffset})
/** Inactive authenticated bounded ingress. No staging bytes are directly
 * readable by clients, and no provider IDs/credentials are exposed. At most
 * two active captures per shop, each one ≤64MiB in-flight object. Incomplete
 * chunks are immutable and durable across function/process restarts. Verified
 * redundant temporary chunks are discarded only after the durable provider pin.
 */
export function makePortableBackupIngress(options){
  const {db,config,auth,idToken}=options,limits=PORTABLE_BACKUP_LIMITS,serviceFor=revision=>options.jobService??makePortableBackupService({...options,limits,expectedBackupAccountRevision:revision}),inspect=options.inspectSubset??inspectPortableBusinessSubset
  if(!token(config?.projectId)||!token(config?.shopId))invalid()
  const shop=db.doc('shops/'+config.shopId),budgetRef=shop.collection('portableBackupIngressBudget').doc('current')
  const actor=()=>verifyManagedPhotoToken(auth,config,idToken)
  async function gate(tx,source,accountKey,uid,expected,allowDisabled=false){
    if(!uuid(accountKey))invalid()
    await authorizeManagedPhoto(tx,db,config,{scope:source,uid,action:'manage',productId:null})
    const a=(await tx.get(shop.collection('portableBackupAccounts').doc(accountKey))).data()
    if(a?.schemaVersion!==1||a.projectId!==config.projectId||a.shopId!==config.shopId||a.purpose!=='backup'||typeof a.enabled!=='boolean'||!allowDisabled&&!a.enabled||!token(a.provider)||!token(a.folderKey)||!int(a.authorizationRevision)||a.authorizationRevision<1)fail('denied')
    const destination={provider:a.provider,accountKey,folderKey:a.folderKey}
    if(expected&&!same(destination,expected))fail('session-changed')
    return {destination,revision:a.authorizationRevision}
  }
  function refs(captureId,uploadId){if(!uuid(captureId)||uploadId!==undefined&&!uuid(uploadId))invalid();const jobRef=shop.collection('portableBackupIngressJobs').doc(captureId);return {jobRef,uploadRef:uploadId===undefined?null:jobRef.collection('uploads').doc(uploadId)}}
  async function jobState(tx,captureId,uid){const {jobRef}=refs(captureId),job=(await tx.get(jobRef)).data();if(job?.schemaVersion!==1||job.actorUid!==uid||job.capture?.captureId!==captureId||!['pending','snapshot-verified','complete'].includes(job.state))fail('denied');const selected=await gate(tx,job.source,job.destination.accountKey,uid,job.destination);return {jobRef,job,revision:selected.revision}}
  async function uploadState(tx,captureId,uploadId,uid){const s=await jobState(tx,captureId,uid),{uploadRef}=refs(captureId,uploadId),upload=(await tx.get(uploadRef)).data();if(upload?.schemaVersion!==1||upload.uploadId!==uploadId||!['snapshot','photo'].includes(upload.kind)||!['pending','verified'].includes(upload.state)||!int(upload.nextOffset)||!int(upload.cleanupOffset)||upload.nextOffset>upload.reference.sizeBytes||upload.cleanupOffset>upload.nextOffset)fail('denied');return {...s,uploadRef,upload}}
  async function planFor(tx,s){const {job,jobRef}=s;if(!sha(job.planDigest)||!int(job.planBytes)||job.planBytes<1||job.planBytes>MAX_PLAN)fail('backup-incomplete');const parts=Array.from({length:Math.ceil(job.planBytes/CHUNK)},(_,i)=>jobRef.collection('planParts').doc(offsetKey(i*CHUNK)));const rows=await tx.getAll(...parts),buffers=rows.map((r,i)=>{const d=r.data();if(!d||d.offset!==i*CHUNK)fail('backup-verification-failed');return chunkBytes(d.bytesBase64)});const data=Buffer.concat(buffers);if(data.length!==job.planBytes||hash(data)!==job.planSha256)fail('backup-verification-failed');let plan;try{plan=validatePortableBackupPlan(JSON.parse(data.toString('utf8')),limits)}catch{fail('backup-verification-failed')}if(plan.planDigest!==job.planDigest||!same(plan.source,job.source)||!same(plan.capture,job.capture)||!same(plan.destination,job.destination)||!same(plan.snapshot,job.snapshot))fail('backup-verification-failed');return plan}
  function uploadRow(id,kind,reference){return {schemaVersion:1,uploadId:id,kind,reference,state:'pending',nextOffset:0,cleanupOffset:0}}
  async function beginCapture(request){
    shape(request,['source','capture','accountKey','snapshot']);const uid=await actor(),captureId=request.capture?.captureId,{jobRef}=refs(captureId),uploadId=randomUUID()
    return db.runTransaction(async tx=>{
      const {destination}=await gate(tx,request.source,request.accountKey,uid),plan=makePortableBackupPlan({source:request.source,capture:request.capture,destination,snapshot:request.snapshot,photoSets:[]},limits)
      const prior=(await tx.get(jobRef)).data()
      if(prior){if(!['pending','snapshot-verified','complete'].includes(prior.state)||prior.actorUid!==uid||!same(prior.source,plan.source)||!same(prior.capture,plan.capture)||!same(prior.destination,destination)||!same(prior.snapshot,plan.snapshot))fail('backup-identity-reuse');const upload=(await tx.get(refs(captureId,prior.snapshotUploadId).uploadRef)).data();if(!upload)fail('backup-verification-failed');return status(prior,upload)}
      const budget=(await tx.get(budgetRef)).data(),active=budget?.activeCaptureIds??[]
      if(!Array.isArray(active)||active.some(id=>!uuid(id))||new Set(active).size!==active.length||active.length>=MAX_ACTIVE)fail('capacity-exhausted')
      const job={schemaVersion:1,source:plan.source,capture:plan.capture,destination,snapshot:plan.snapshot,actorUid:uid,state:'pending',snapshotUploadId:uploadId,activeUploadId:uploadId,planDigest:null,verifiedPins:0,totalPins:0,dependencyCount:0}
      const upload=uploadRow(uploadId,'snapshot',plan.snapshot);tx.create(jobRef,job);tx.create(refs(captureId,uploadId).uploadRef,upload);tx.set(budgetRef,{schemaVersion:1,activeCaptureIds:[...active,captureId]});return status(job,upload)
    })
  }
  async function appendChunk(request){
    shape(request,['captureId','uploadId','offset','chunkSha256','bytesBase64']);const {captureId,uploadId,offset,chunkSha256}=request,bytes=chunkBytes(request.bytesBase64),uid=await actor()
    if(!int(offset)||offset%CHUNK!==0||!sha(chunkSha256)||hash(bytes)!==chunkSha256)invalid()
    return db.runTransaction(async tx=>{
      const {job,upload,uploadRef}=await uploadState(tx,captureId,uploadId,uid)
      if(job.activeUploadId!==uploadId||upload.state!=='pending'||offset>=upload.reference.sizeBytes||bytes.length!==Math.min(CHUNK,upload.reference.sizeBytes-offset))invalid()
      const ref=uploadRef.collection('chunks').doc(offsetKey(offset)),prior=(await tx.get(ref)).data()
      if(offset<upload.nextOffset){if(prior?.offset!==offset||prior.chunkSha256!==chunkSha256||prior.bytesBase64!==request.bytesBase64)fail('backup-chunk-conflict');return {nextOffset:upload.nextOffset}}
      if(offset!==upload.nextOffset||prior)fail('backup-offset-mismatch')
      const nextOffset=offset+bytes.length;tx.create(ref,{offset,chunkSha256,bytesBase64:request.bytesBase64});tx.update(uploadRef,{nextOffset});return {nextOffset}
    })
  }
  async function* staged(captureId,uploadId,reference,uid,revision){
    const digest=createHash('sha256');let total=0
    for(let offset=0;offset<reference.sizeBytes;offset+=CHUNK){
      if(await actor()!==uid)fail('denied')
      const bytes=await db.runTransaction(async tx=>{const s=await uploadState(tx,captureId,uploadId,uid);if(s.revision!==revision)fail('session-changed');if(s.upload.nextOffset!==reference.sizeBytes||!same(s.upload.reference,reference)||s.upload.state!=='pending')fail('backup-incomplete');const row=(await tx.get(s.uploadRef.collection('chunks').doc(offsetKey(offset)))).data();if(row?.offset!==offset)fail('backup-incomplete');const b=chunkBytes(row.bytesBase64);if(b.length!==Math.min(CHUNK,reference.sizeBytes-offset)||hash(b)!==row.chunkSha256)fail('backup-verification-failed');return b})
      total+=bytes.length;digest.update(bytes);yield bytes
    }
    if(total!==reference.sizeBytes||digest.digest('hex')!==reference.sha256)fail('backup-verification-failed')
  }
  async function cleanup(captureId,uploadId,uid){
    // Only redundant private ingress chunks of an already verified pin. Not
    // provider objects, durable backup pins, pending edits or completed backups.
    for(;;){const done=await db.runTransaction(async tx=>{
      const s=await uploadState(tx,captureId,uploadId,uid),u=s.upload;if(u.state!=='verified')fail('backup-incomplete');if(s.job.activeUploadId!==uploadId)return true
      let offset=u.cleanupOffset;const refs=[];while(offset<u.nextOffset&&refs.length<CLEAN_BATCH){refs.push(s.uploadRef.collection('chunks').doc(offsetKey(offset)));offset=Math.min(u.nextOffset,offset+CHUNK)}
      const rows=refs.length?await tx.getAll(...refs):[];if(rows.some(r=>!r.exists))fail('backup-verification-failed')
      for(const ref of refs)tx.delete(ref);tx.update(s.uploadRef,{cleanupOffset:offset});if(offset===u.nextOffset)tx.update(s.jobRef,{activeUploadId:null});return offset===u.nextOffset
    });if(done)return}
  }
  async function markVerified(captureId,uploadId,uid,revision){return db.runTransaction(async tx=>{
    const s=await uploadState(tx,captureId,uploadId,uid),u=s.upload;if(s.revision!==revision)fail('session-changed');if(u.state==='verified')return s.job
    if(s.job.activeUploadId!==uploadId||u.nextOffset!==u.reference.sizeBytes||!sha(s.job.planDigest)||s.job.verifiedPins>=s.job.totalPins)fail('backup-incomplete')
    const update={verifiedPins:s.job.verifiedPins+1,...(u.kind==='snapshot'?{state:'snapshot-verified'}:{})};tx.update(s.uploadRef,{state:'verified'});tx.update(s.jobRef,update);return {...s.job,...update}
  })}
  const snapshotStatus=job=>({status:'snapshot-verified',captureId:job.capture.captureId,verifiedPins:job.verifiedPins,totalPins:job.totalPins,dependencyCount:job.dependencyCount})
  async function sealSnapshot(request){
    shape(request,['captureId']);const {captureId}=request,uid=await actor(),initial=await db.runTransaction(async tx=>{const s=await jobState(tx,captureId,uid);return uploadState(tx,captureId,s.job.snapshotUploadId,uid)})
    const {upload,job,revision}=initial
    if(upload.state==='verified'){await cleanup(captureId,upload.uploadId,uid);return snapshotStatus(job)}
    if(upload.nextOffset!==job.snapshot.sizeBytes)fail('backup-incomplete')
    const directory=await mkdtemp(join(tmpdir(),'bikepart-backup-inspect-')),file=join(directory,'subset.zip');let handle
    try{
      handle=await open(file,'wx',0o600);for await(const bytes of staged(captureId,upload.uploadId,job.snapshot,uid,revision))await handle.writeFile(bytes);await handle.close();handle=null
      const derived=await inspect(file);if(derived.datasetId!==job.source.datasetId||!same(derived.capture,job.capture))fail('backup-dependency-mismatch')
      const plan=makePortableBackupPlan({source:job.source,capture:job.capture,destination:job.destination,snapshot:job.snapshot,photoSets:derived.photoSets},limits),encoded=Buffer.from(JSON.stringify(plan)),objects=requiredBackupObjects(plan,limits)
      if(encoded.length>MAX_PLAN)fail('capacity-exhausted')
      await db.runTransaction(async tx=>{const s=await uploadState(tx,captureId,upload.uploadId,uid);if(s.revision!==revision)fail('session-changed');if(s.job.planDigest){if(s.job.planDigest!==plan.planDigest)fail('backup-identity-reuse');return}if(s.upload.state!=='pending')fail('backup-incomplete')
        for(let off=0;off<encoded.length;off+=CHUNK)tx.create(s.jobRef.collection('planParts').doc(offsetKey(off)),{offset:off,bytesBase64:encoded.subarray(off,off+CHUNK).toString('base64')})
        tx.update(s.jobRef,{planDigest:plan.planDigest,planBytes:encoded.length,planSha256:hash(encoded),totalPins:objects.length,dependencyCount:objects.length-1})})
      const service=serviceFor(revision);await service.reserve(plan);await service.upload(plan,{kind:'snapshot',reference:job.snapshot},()=>createReadStream(file,{highWaterMark:CHUNK}));const verified=await markVerified(captureId,upload.uploadId,uid,revision);await cleanup(captureId,upload.uploadId,uid);return snapshotStatus(verified)
    }finally{await handle?.close();await rm(directory,{recursive:true,force:true})}
  }
  async function settleVerified(captureId,uid){
    const active=await db.runTransaction(async tx=>{const s=await jobState(tx,captureId,uid);if(!s.job.activeUploadId)return null;const row=(await tx.get(refs(captureId,s.job.activeUploadId).uploadRef)).data();return row?.state==='verified'?row.uploadId:null})
    if(active)await cleanup(captureId,active,uid)
  }
  async function beginPhoto(request){
    shape(request,['captureId','reference']);const {captureId,reference}=request,uid=await actor(),uploadId=randomUUID()
    await settleVerified(captureId,uid)
    const started=await db.runTransaction(async tx=>{const s=await jobState(tx,captureId,uid);if(s.job.state!=='snapshot-verified')fail('backup-incomplete');const plan=await planFor(tx,s),object=requiredBackupObject(plan,'photo',reference,limits),photoRef=s.jobRef.collection('photoUploads').doc(object.objectId),prior=(await tx.get(photoRef)).data()
      if(prior){const row=(await tx.get(refs(captureId,prior.uploadId).uploadRef)).data();if(!row||!same(row.reference,object.reference))fail('backup-verification-failed');return {upload:row,plan,revision:s.revision}}
      if(s.job.activeUploadId!==null)fail('backup-upload-active')
      const upload=uploadRow(uploadId,'photo',object.reference);tx.create(photoRef,{uploadId});tx.create(refs(captureId,uploadId).uploadRef,upload);tx.update(s.jobRef,{activeUploadId:uploadId});return {upload,plan,revision:s.revision}})
    const {upload,plan,revision}=started
    if(upload.state==='verified'||upload.nextOffset!==0)return photoStatus(upload)
    const service=serviceFor(revision)
    const reused=typeof service.reuse==='function'?await service.reuse(plan,{kind:'photo',reference:upload.reference}):null
    if(!reused)return photoStatus(upload)
    // Reused via fresh readback and durable pin; no local staging bytes exist.
    // If a concurrent chunk arrived, leave its upload intact for regular seal.
    return db.runTransaction(async tx=>{const s=await uploadState(tx,captureId,upload.uploadId,uid),u=s.upload;if(s.revision!==revision)fail('session-changed');if(u.state==='verified'||u.nextOffset!==0)return photoStatus(u);if(s.job.activeUploadId!==u.uploadId||s.job.verifiedPins>=s.job.totalPins)fail('backup-incomplete');const update={state:'verified',nextOffset:u.reference.sizeBytes,cleanupOffset:u.reference.sizeBytes};tx.update(s.uploadRef,update);tx.update(s.jobRef,{activeUploadId:null,verifiedPins:s.job.verifiedPins+1});return photoStatus({...u,...update})})
  }
  async function sealPhoto(request){
    shape(request,['captureId','uploadId']);const {captureId,uploadId}=request,uid=await actor(),s=await db.runTransaction(async tx=>{const state=await uploadState(tx,captureId,uploadId,uid);return {...state,plan:await planFor(tx,state)}})
    const {upload,plan,revision}=s;if(upload.kind!=='photo')invalid()
    if(upload.state!=='verified'){if(upload.nextOffset!==upload.reference.sizeBytes||s.job.activeUploadId!==uploadId)fail('backup-incomplete');await serviceFor(revision).upload(plan,{kind:'photo',reference:upload.reference},()=>staged(captureId,uploadId,upload.reference,uid,revision));await markVerified(captureId,uploadId,uid,revision)}
    await cleanup(captureId,uploadId,uid);return {status:'verified',reference:upload.reference}
  }
  async function listDependencies(request){
    shape(request,['captureId','afterIndex','limit']);const {captureId,afterIndex,limit}=request;if(!int(afterIndex)||!int(limit)||limit<1||limit>100)invalid();const uid=await actor()
    return db.runTransaction(async tx=>{const s=await jobState(tx,captureId,uid),plan=await planFor(tx,s),refs=requiredBackupObjects(plan,limits).filter(o=>o.kind==='photo').map(o=>o.reference);if(afterIndex>refs.length)invalid();const next=afterIndex+limit;return {references:refs.slice(afterIndex,next),nextIndex:next<refs.length?next:null}})
  }
  async function completeCapture(request){
    shape(request,['captureId']);const {captureId}=request,uid=await actor();await settleVerified(captureId,uid);const s=await db.runTransaction(async tx=>{const s=await jobState(tx,captureId,uid);if(!['snapshot-verified','complete'].includes(s.job.state)||s.job.verifiedPins!==s.job.totalPins||s.job.activeUploadId!==null)fail('backup-incomplete');return {...s,plan:await planFor(tx,s)}})
    const result=await serviceFor(s.revision).complete(s.plan)
    await db.runTransaction(async tx=>{const current=await jobState(tx,captureId,uid);if(current.revision!==s.revision||current.job.planDigest!==s.plan.planDigest||current.job.verifiedPins!==current.job.totalPins||current.job.activeUploadId!==null)fail('session-changed');if(current.job.state==='complete')return;const budget=(await tx.get(budgetRef)).data();if(!Array.isArray(budget?.activeCaptureIds)||!budget.activeCaptureIds.includes(captureId))fail('backup-verification-failed');tx.update(current.jobRef,{state:'complete'});tx.set(budgetRef,{schemaVersion:1,activeCaptureIds:budget.activeCaptureIds.filter(id=>id!==captureId)})})
    return result
  }
  async function currentAdmin(tx,uid){const member=(await tx.get(shop.collection('members').doc(uid))).data();if(member?.active!==true||member.role!=='admin')fail('denied')}
  async function listPendingCaptures(request){
    shape(request,['scope']);shape(request.scope,['projectId','shopId']);if(request.scope.projectId!==config.projectId||request.scope.shopId!==config.shopId)fail('denied');const uid=await actor()
    return db.runTransaction(async tx=>{await currentAdmin(tx,uid);const budget=(await tx.get(budgetRef)).data(),ids=budget?.activeCaptureIds??[];if(!Array.isArray(ids)||ids.length>MAX_ACTIVE||ids.some(id=>!uuid(id)))fail('backup-verification-failed');const rows=ids.length?await tx.getAll(...ids.map(id=>refs(id).jobRef)):[];return {captures:rows.map((row,i)=>{const job=row.data();if(!job||job.capture?.captureId!==ids[i]||!['pending','snapshot-verified','cancelling'].includes(job.state))fail('backup-verification-failed');return {captureId:ids[i],source:job.source,accountKey:job.destination.accountKey,state:job.state,verifiedPins:job.verifiedPins,totalPins:job.totalPins}})}})
  }
  async function cancelCapture(request){
    const hasDescriptor=Object.hasOwn(request??{},'descriptor')
    shape(request,hasDescriptor?['captureId','descriptor']:['captureId'])
    const {captureId,descriptor}=request,uid=await actor(),{jobRef}=refs(captureId)
    if(hasDescriptor){shape(descriptor,['source','capture','accountKey','snapshot']);if(descriptor.capture?.captureId!==captureId||!uuid(descriptor.accountKey))invalid()}
    // An absent row is not terminal: begin may still commit after a lost
    // request. Only an exact local draft may reserve a cancellation tombstone.
    // Both begin and cancel read/create the same job document transactionally.
    // Known cancelled/complete jobs are never replaced, and provider pins are
    // never deleted by this operation.
    async function cancelState(tx,allowAbsent=false){
      await currentAdmin(tx,uid);const job=(await tx.get(jobRef)).data()
      if(!job&&allowAbsent&&hasDescriptor){
        const {destination}=await gate(tx,descriptor.source,descriptor.accountKey,uid,undefined,true)
        const plan=makePortableBackupPlan({source:descriptor.source,capture:descriptor.capture,destination,snapshot:descriptor.snapshot,photoSets:[]},limits)
        // Missing ingress alone cannot override inconsistent independent pin,
        // completed-index or active-budget evidence. Never acknowledge removal
        // of local source bytes when a durable capture may already exist.
        const [durable,completed,budget]=await tx.getAll(shop.collection('portableBackupCaptures').doc(captureId),
          shop.collection('portableBackupAccounts').doc(descriptor.accountKey).collection('completedCaptures').doc(captureId),budgetRef)
        if(completed.exists||durable.data()?.state==='complete')fail('backup-completion-conflict')
        const active=budget.data()?.activeCaptureIds??[]
        if(durable.exists||!Array.isArray(active)||active.some(id=>!uuid(id))||new Set(active).size!==active.length||active.includes(captureId))fail('backup-verification-failed')
        const tombstone={schemaVersion:1,source:plan.source,capture:plan.capture,destination,snapshot:plan.snapshot,actorUid:uid,state:'cancelled',snapshotUploadId:null,activeUploadId:null,planDigest:null,verifiedPins:0,totalPins:0,dependencyCount:0}
        tx.create(jobRef,tombstone);return tombstone
      }
      if(job?.schemaVersion!==1||job.capture?.captureId!==captureId||job.source?.projectId!==config.projectId||job.source?.shopId!==config.shopId)fail('denied')
      if(hasDescriptor){
        if(job.actorUid!==uid||!same(job.source,descriptor.source)||!same(job.capture,descriptor.capture)||job.destination?.accountKey!==descriptor.accountKey||!same(job.snapshot,descriptor.snapshot))fail('backup-identity-reuse')
      }
      return job
    }
    const started=await db.runTransaction(async tx=>{const job=await cancelState(tx,true);if(job.state==='cancelled'||job.state==='cancelling')return job;if(job.state==='complete'||job.state==='snapshot-verified'&&job.verifiedPins===job.totalPins)fail('backup-completion-conflict');tx.update(jobRef,{state:'cancelling'});return {...job,state:'cancelling'}})
    if(started.state==='cancelled')return {status:'cancelled',captureId}
    for(;;){const done=await db.runTransaction(async tx=>{
      const job=await cancelState(tx);if(job.state==='cancelled')return true;if(job.state!=='cancelling')fail('session-changed')
      if(job.activeUploadId){
        const {uploadRef}=refs(captureId,job.activeUploadId),u=(await tx.get(uploadRef)).data();if(!u||!int(u.nextOffset)||!int(u.cleanupOffset)||u.cleanupOffset>u.nextOffset)fail('backup-verification-failed')
        let offset=u.cleanupOffset;const chunks=[];while(offset<u.nextOffset&&chunks.length<CLEAN_BATCH){chunks.push(uploadRef.collection('chunks').doc(offsetKey(offset)));offset=Math.min(u.nextOffset,offset+CHUNK)}
        const rows=chunks.length?await tx.getAll(...chunks):[];if(rows.some(r=>!r.exists))fail('backup-verification-failed');for(const r of chunks)tx.delete(r);tx.update(uploadRef,{cleanupOffset:offset});if(offset===u.nextOffset)tx.update(jobRef,{activeUploadId:null});return false
      }
      const budget=(await tx.get(budgetRef)).data();if(!Array.isArray(budget?.activeCaptureIds)||!budget.activeCaptureIds.includes(captureId))fail('backup-verification-failed');tx.update(jobRef,{state:'cancelled'});tx.set(budgetRef,{schemaVersion:1,activeCaptureIds:budget.activeCaptureIds.filter(id=>id!==captureId)});return true
    });if(done)return {status:'cancelled',captureId}}
  }
  return {beginCapture,appendChunk,sealSnapshot,beginPhoto,sealPhoto,listDependencies,completeCapture,cancelCapture,listPendingCaptures}
}
