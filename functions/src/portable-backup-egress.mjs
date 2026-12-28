import {createHash} from 'node:crypto'
import {mkdtemp,open,rm} from 'node:fs/promises'
import {tmpdir} from 'node:os'
import {join} from 'node:path'
import {digest} from './commit.mjs'
import {verifyManagedPhotoToken} from './managed-photo-auth.mjs'
import {validatePortableBackupPlan,requiredBackupObjects,PORTABLE_CHUNK_MAX_BYTES} from './portable-backup.mjs'
import {lookupPortableRestoreSelection,listPortableCompletedCaptures} from './portable-backup-store.mjs'
import {makePortableBackupService} from './portable-backup-service.mjs'
import {inspectPortableBusinessSubset,MAX_SUBSET_MANIFEST_BYTES} from './portable-backup-subset.mjs'
import {PORTABLE_BACKUP_LIMITS} from './portable-backup-ingress.mjs'
const CHUNK=PORTABLE_CHUNK_MAX_BYTES,SESSION_AGE=60*60*1000
const uuid=v=>typeof v==='string'&&/^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/.test(v)
const token=v=>typeof v==='string'&&/^[A-Za-z0-9_-]{1,128}$/.test(v)
const integer=v=>Number.isSafeInteger(v)&&v>=0
const fail=code=>{throw Error(code)},invalid=()=>fail('invalid-portable-backup')
const hash=b=>createHash('sha256').update(b).digest('hex')
const same=(a,b)=>digest(a)===digest(b)
function shape(v,keys){if(!v||typeof v!=='object'||Array.isArray(v)||Object.keys(v).length!==keys.length||keys.some(k=>!Object.hasOwn(v,k)))invalid()}
const info=plan=>({source:plan.source,capture:plan.capture,snapshot:plan.snapshot,dependencyCount:requiredBackupObjects(plan,PORTABLE_BACKUP_LIMITS).length-1,planDigest:plan.planDigest})
/** Bounded historical independent restore transport, inactive until callable
 * configuration. Session records contain only verified canonical plan metadata,
 * never provider tokens, locations or blob bytes. Android must verify every
 * complete object hash, reconstruct archive and run existing restore validation
 * before activating; a range response is not proof of the full object.
 */
export function makePortableBackupEgress(options){
  const {db,auth,config,idToken}=options,limits=PORTABLE_BACKUP_LIMITS,inspect=options.inspectSubset??inspectPortableBusinessSubset
  const shop=db.doc('shops/'+config.shopId),actor=()=>verifyManagedPhotoToken(auth,config,idToken),service=revision=>options.jobService??makePortableBackupService({...options,limits,expectedBackupAccountRevision:revision})
  const now=()=>{const n=(options.now??Date.now)();if(!integer(n))invalid();return n}
  async function lookup(request){if(!token(request.accountKey)||!uuid(request.captureId))invalid();return lookupPortableRestoreSelection(options,{accountKey:request.accountKey,captureId:request.captureId},limits)}
  function sessionRef(uid,request){return shop.collection('portableBackupRestoreSessions').doc(digest(['portable-restore-session-v1',uid,request.accountKey,request.captureId]))}
  function partRef(ref,i){return ref.collection('planParts').doc(String(i).padStart(4,'0'))}
  async function unchanged(request,prior){const current=await lookup(request);if(current.accountRevision!==prior.accountRevision||!same(current.marker,prior.marker))fail('session-changed');return current}
  async function openRestore(request){
    shape(request,['accountKey','captureId']);const uid=await actor(),prior=await lookup(request),ref=sessionRef(uid,request)
    const directory=await mkdtemp(join(tmpdir(),'bikepart-restore-inspect-')),file=join(directory,'subset.zip');let handle
    const staging={openObject:async({kind})=>{if(kind!=='snapshot'||handle)invalid();handle=await open(file,'wx',0o600);return {write:bytes=>handle.writeFile(bytes),finish:async()=>{await handle.close();handle=null}}},inspectBusinessSnapshot:()=>inspect(file),discard:async()=>{await handle?.close();handle=null;await rm(directory,{recursive:true,force:true})}}
    try{
      const manifest=await service(prior.accountRevision).inspectRestore(prior.selection,staging),plan=validatePortableBackupPlan(manifest.plan,limits),encoded=Buffer.from(JSON.stringify(plan))
      if(plan.planDigest!==prior.marker.planDigest||encoded.length>MAX_SUBSET_MANIFEST_BYTES)fail('backup-verification-failed')
      await unchanged(request,prior);if(await actor()!==uid)fail('denied')
      await db.runTransaction(async tx=>{const existing=(await tx.get(ref)).data();if(existing&&(existing.planDigest!==plan.planDigest||existing.planSha256!==hash(encoded)||existing.planBytes!==encoded.length))fail('backup-verification-failed')
        if(!existing)for(let i=0,off=0;off<encoded.length;i++,off+=CHUNK)tx.create(partRef(ref,i),{index:i,bytesBase64:encoded.subarray(off,off+CHUNK).toString('base64')})
        tx.set(ref,{schemaVersion:1,actorUid:uid,accountKey:request.accountKey,captureId:request.captureId,authorizationRevision:prior.accountRevision,planDigest:plan.planDigest,planBytes:encoded.length,planSha256:hash(encoded),expiresAt:now()+SESSION_AGE})})
      await unchanged(request,prior);return info(plan)
    }finally{await staging.discard()}
  }
  async function session(request,includePlan=false){
    const uid=await actor(),prior=await lookup(request),ref=sessionRef(uid,request)
    const plan=await db.runTransaction(async tx=>{const row=(await tx.get(ref)).data();if(row?.schemaVersion!==1||row.actorUid!==uid||row.accountKey!==request.accountKey||row.captureId!==request.captureId||row.authorizationRevision!==prior.accountRevision||row.planDigest!==prior.marker.planDigest||!integer(row.expiresAt)||row.expiresAt<now())fail('backup-incomplete')
      if(!includePlan)return null
      if(!integer(row.planBytes)||row.planBytes<1||row.planBytes>MAX_SUBSET_MANIFEST_BYTES)fail('backup-verification-failed')
      const parts=await tx.getAll(...Array.from({length:Math.ceil(row.planBytes/CHUNK)},(_,i)=>partRef(ref,i))),data=parts.map((p,i)=>{const d=p.data();if(d?.index!==i||typeof d.bytesBase64!=='string'||d.bytesBase64.length>4*Math.ceil(CHUNK/3))fail('backup-verification-failed');const b=Buffer.from(d.bytesBase64,'base64');if(!b.length||b.length>CHUNK||b.toString('base64')!==d.bytesBase64)fail('backup-verification-failed');return b}),encoded=Buffer.concat(data)
      if(encoded.length!==row.planBytes||hash(encoded)!==row.planSha256)fail('backup-verification-failed');const plan=validatePortableBackupPlan(JSON.parse(encoded.toString('utf8')),limits);if(plan.planDigest!==row.planDigest)fail('backup-verification-failed');return plan})
    return {...prior,plan}
  }
  async function listRestoreDependencies(request){shape(request,['accountKey','captureId','afterIndex','limit']);if(!integer(request.afterIndex)||!integer(request.limit)||request.limit<1||request.limit>100)invalid();const current=await session(request,true),refs=requiredBackupObjects(current.plan,limits).filter(o=>o.kind==='photo').map(o=>o.reference);if(request.afterIndex>refs.length)invalid();const next=request.afterIndex+request.limit;await unchanged(request,current);return {references:refs.slice(request.afterIndex,next),nextIndex:next<refs.length?next:null}}
  async function readRestoreChunk(request){
    shape(request,['accountKey','captureId','kind','reference','offset']);const {kind,reference,offset}=request
    if(!['snapshot','photo'].includes(kind)||!integer(offset)||offset%CHUNK!==0)invalid()
    const prior=await session(request),bytes=await service(prior.accountRevision).readRestoreRange(prior.selection,{kind,reference,offset})
    if(!(bytes instanceof Uint8Array)||!integer(reference?.sizeBytes)||offset>=reference.sizeBytes||bytes.length!==Math.min(CHUNK,reference.sizeBytes-offset))fail('backup-verification-failed')
    await unchanged(request,prior);return {kind,reference,offset,nextOffset:offset+bytes.length,chunkSha256:hash(bytes),bytesBase64:Buffer.from(bytes).toString('base64')}
  }
  return {openRestore,listRestoreDependencies,readRestoreChunk,listCompletedCaptures:request=>{shape(request,['scope','accountKey','afterCaptureId','limit']);return listPortableCompletedCaptures(options,request,limits)}}
}
