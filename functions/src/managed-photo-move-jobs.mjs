import {randomUUID,createHash} from 'node:crypto'
import {FieldPath} from 'firebase-admin/firestore'
import {uuid} from './validate.mjs'
import {checkedReference} from './managed-photo-assets.mjs'
import {authorizeManagedPhoto,verifyManagedPhotoToken} from './managed-photo-auth.mjs'
import {managedAccountKeys} from './managed-photo-enrollment.mjs'
import {accountDestination} from './managed-photo-registry.mjs'
const fail=reason=>{throw Error(reason)}
const hash=x=>typeof x==='string'&&/^[a-f0-9]{64}$/.test(x)
const pageLimit=n=>Number.isInteger(n)&&n>=1&&n<=50
const digest=x=>createHash('sha256').update(JSON.stringify(x)).digest('hex')
const LEASE_MS=120000
const reasons=new Set(['capacity-exhausted','reconnect-required','retry','verification-failed','session-changed','identity-reuse'])
async function defaultAssets(tx,base,key,cursor,limit){
 let q=base.collection('managedPhotoAssets').where('location.accountKey','==',key).orderBy(FieldPath.documentId())
 if(cursor!==null)q=q.startAfter(cursor)
 return (await tx.get(q.limit(limit))).docs
}
async function defaultJobs(tx,base,uid,cursor,limit){
 let q=base.collection('managedPhotoMoveJobs').where('actorUid','==',uid).orderBy(FieldPath.documentId())
 if(cursor!==null)q=q.startAfter(cursor)
 return (await tx.get(q.limit(limit))).docs
}
// All methods remain inactive until explicitly exported by trusted rollout.
export function makeManagedPhotoMoveJobs({db,auth,config,capacity,now=Date.now,scanAssets=defaultAssets,scanJobs=defaultJobs}){
 async function actor(ctx){return verifyManagedPhotoToken(auth,config,ctx.idToken)}
 async function gate(tx,scope,uid){return (await authorizeManagedPhoto(tx,db,config,{scope,uid,action:'manage',productId:null})).base}
 const jobRef=(base,id)=>base.collection('managedPhotoMoveJobs').doc(id)
 function readJob(j,scope,uid,id){
  if(!j||j.schemaVersion!==1||j.datasetId!==scope.datasetId||j.epoch!==scope.epoch||j.actorUid!==uid||j.jobId!==id)fail('denied')
  if(!Array.isArray(j.items)||j.items.length>50||!['preview','ready','running','paused','blocked','complete'].includes(j.state))fail('verification-failed')
  return j
 }
 function report(j,includeAssets=false){
  const items=j.selectedSha256===null?j.items:j.items.filter(x=>j.selectedSha256.includes(x.reference.sha256))
  return {jobId:j.jobId,sourceAccountKey:j.sourceAccountKey,destinationAccountKey:j.destinationAccountKey,state:j.state,
   assetCount:items.length,totalBytes:items.reduce((n,i)=>n+i.reference.sizeBytes,0),verifiedCount:items.filter(i=>i.state==='verified').length,
   conflictCount:items.filter(i=>i.state==='conflict').length,pendingCount:items.filter(i=>i.state==='pending').length,
   blockedReason:j.blockedReason,nextAfterSha256:j.nextAfterSha256,...(includeAssets?{assets:items.map(i=>({reference:i.reference,locationRevision:i.locationRevision,state:i.state}))}:{})}
 }
 async function accounts(tx,base,scope,source,dest){
  const settings=(await tx.get(base.collection('managedPhotoSettings').doc('current'))).data(),keys=managedAccountKeys(settings,scope)
  if(!keys.includes(source)||!keys.includes(dest))fail('denied')
  const rows=await tx.getAll(...[source,dest].map(k=>base.collection('managedPhotoAccounts').doc(k)))
  for(let i=0;i<2;i++)accountDestination(rows[i].data(),scope,[source,dest][i],rows[i].data()?.provider)
 }
 async function preview(ctx,r){
  const uid=await actor(ctx),{scope,sourceAccountKey:source,destinationAccountKey:dest,operationId:id,afterSha256:cursor,limit}=r
  if(!uuid(id)||!uuid(source)||!uuid(dest)||source===dest||!pageLimit(limit)||(cursor!==null&&!hash(cursor)))fail('invalid-photo')
  const requestDigest=digest([scope.projectId,scope.shopId,scope.datasetId,scope.epoch,uid,source,dest,cursor,limit]),ids=Array.from({length:limit},randomUUID)
  return db.runTransaction(async tx=>{
   const base=await gate(tx,scope,uid),ref=jobRef(base,id),old=(await tx.get(ref)).data()
   if(old){const j=readJob(old,scope,uid,id);if(j.requestDigest!==requestDigest)fail('identity-reuse');return report(j,true)}
   await accounts(tx,base,scope,source,dest)
   const docs=await scanAssets(tx,base,source,cursor,limit+1)
   const items=docs.slice(0,limit).map((doc,index)=>{
    const a=doc.data(),reference=checkedReference(a.reference)
    if(a.schemaVersion!==1||a.datasetId!==scope.datasetId||a.epoch!==scope.epoch||doc.id!==reference.sha256||a.location?.accountKey!==source||!Number.isSafeInteger(a.locationRevision)||a.locationRevision<1)fail('verification-failed')
    return {reference,locationRevision:a.locationRevision,operationId:ids[index],state:'pending'}
   })
   const j={schemaVersion:1,jobId:id,datasetId:scope.datasetId,epoch:scope.epoch,actorUid:uid,requestDigest,sourceAccountKey:source,destinationAccountKey:dest,items,selectedSha256:null,nextAfterSha256:docs.length>limit?items.at(-1).reference.sha256:null,state:items.length?'preview':'complete',lease:null,blockedReason:null}
   tx.create(ref,j);return report(j,true)
  })
 }
 async function mutate(ctx,r,fn){
  const {scope,jobId:id}=r;if(!uuid(id))fail('invalid-photo');const uid=await actor(ctx)
  return db.runTransaction(async tx=>{const base=await gate(tx,scope,uid),ref=jobRef(base,id),j=readJob((await tx.get(ref)).data(),scope,uid,id);return fn(tx,base,ref,j,uid)})
 }
 const read=(ctx,r)=>mutate(ctx,r,(_,_b,_r,j)=>report(j,true))
 async function confirm(ctx,r){
  if(!Array.isArray(r.selectedSha256)||r.selectedSha256.length<1||r.selectedSha256.length>50||r.selectedSha256.some(x=>!hash(x))||new Set(r.selectedSha256).size!==r.selectedSha256.length)fail('invalid-photo')
  const selected=[...r.selectedSha256].sort()
  return mutate(ctx,r,(tx,b,ref,j)=>{
   if(j.selectedSha256!==null){if(digest(j.selectedSha256)!==digest(selected))fail('identity-reuse');return report(j,true)}
   if(j.state!=='preview'||selected.some(h=>!j.items.some(i=>i.reference.sha256===h)))fail('invalid-photo')
   const next={...j,selectedSha256:selected,state:'ready'};tx.set(ref,next);return report(next,true)
  })
 }
 function pause(ctx,r){return mutate(ctx,r,(tx,b,ref,j)=>{if(j.state==='preview')fail('session-changed');if(j.state==='complete')return report(j);const next={...j,state:'paused'};tx.set(ref,next);return report(next)})}
 function resume(ctx,r){return mutate(ctx,r,(tx,b,ref,j)=>{if(j.state==='preview')fail('session-changed');if(!['paused','blocked'].includes(j.state))return report(j);const next={...j,state:'ready',blockedReason:null};tx.set(ref,next);return report(next)})}
 async function run(ctx,r){
  const attemptId=randomUUID(),time=now()
  if(!Number.isSafeInteger(time)||time<0||time>Number.MAX_SAFE_INTEGER-LEASE_MS)fail('retry')
  const claim=await mutate(ctx,r,(tx,b,ref,j,uid)=>{
   if(j.state==='preview')fail('session-changed')
   if(!['ready','running'].includes(j.state)||j.lease?.until>time)return {result:report(j)}
   const index=j.items.findIndex(i=>j.selectedSha256?.includes(i.reference.sha256)&&i.state==='pending')
   if(index<0){const next={...j,state:'complete',lease:null};tx.set(ref,next);return {result:report(next)}}
   const next={...j,state:'running',lease:{attemptId,index,until:time+LEASE_MS}};tx.set(ref,next)
   return {uid,item:j.items[index],destinationAccountKey:j.destinationAccountKey,sourceAccountKey:j.sourceAccountKey}
  })
  if(claim.result)return claim.result
  const {item}=claim;let error=null,verified=false
  try{
   const result=await capacity.move(ctx,{scope:r.scope,reference:item.reference,operationId:item.operationId,destinationAccountKey:claim.destinationAccountKey,expectedLocationRevision:item.locationRevision},claim.uid)
   verified=result?.status==='moved'&&result.reference?.sha256===item.reference.sha256&&result.reference?.sizeBytes===item.reference.sizeBytes&&result.locationRevision===item.locationRevision+1
   if(!verified)error='verification-failed'
  }catch(e){if(e?.message==='denied')throw e;error=reasons.has(e?.message)?e.message:'retry'}
  return mutate(ctx,r,async(tx,b,ref,j)=>{
   if(j.lease?.attemptId!==attemptId)return report(j)
   let conflict=false
   if(!verified&&error==='session-changed'){
    const [op,asset]=await tx.getAll(b.collection('managedPhotoOperations').doc(item.operationId),b.collection('managedPhotoAssets').doc(item.reference.sha256))
    const o=op.data(),a=asset.data()
    if(o?.state==='verified'&&o.actorUid===claim.uid&&o.kind==='capacity-move'&&o.result?.status==='moved'&&o.result.reference?.sha256===item.reference.sha256&&o.result.reference?.sizeBytes===item.reference.sizeBytes&&o.result.locationRevision===item.locationRevision+1)verified=true
    else conflict=!a||a.locationRevision!==item.locationRevision||a.location?.accountKey!==claim.sourceAccountKey
   }
   const items=j.items.map((i,index)=>index===j.lease.index?{...i,state:verified?'verified':conflict?'conflict':'pending'}:i)
   const pending=items.some(i=>j.selectedSha256.includes(i.reference.sha256)&&i.state==='pending')
   const blocked=!verified&&!conflict,errorState=blocked?'blocked':'ready',next={...j,items,lease:null,state:!pending?'complete':j.state==='paused'?'paused':errorState,blockedReason:blocked?error:null}
   tx.set(ref,next);return report(next)
  })
 }
 async function list(ctx,r){
  const uid=await actor(ctx);if(!pageLimit(r.limit)||(r.afterJobId!==null&&!uuid(r.afterJobId)))fail('invalid-photo')
  return db.runTransaction(async tx=>{const b=await gate(tx,r.scope,uid),docs=await scanJobs(tx,b,uid,r.afterJobId,r.limit+1),jobs=docs.slice(0,r.limit).map(d=>report(readJob(d.data(),r.scope,uid,d.id)));return {jobs,nextAfterJobId:docs.length>r.limit?jobs.at(-1).jobId:null}})
 }
 async function listAssets(ctx,r){
  const uid=await actor(ctx),{scope,accountKey:key,afterSha256:cursor,limit}=r
  if(!uuid(key)||!pageLimit(limit)||(cursor!==null&&!hash(cursor)))fail('invalid-photo')
  return db.runTransaction(async tx=>{
   const base=await gate(tx,scope,uid),settings=(await tx.get(base.collection('managedPhotoSettings').doc('current'))).data()
   if(!managedAccountKeys(settings,scope).includes(key))fail('denied')
   const account=(await tx.get(base.collection('managedPhotoAccounts').doc(key))).data()
   // Read-only registry discovery is also needed after an approved source
   // grant is disabled; no provider access is attempted here.
   if(typeof account?.enabled!=='boolean')fail('verification-failed')
   accountDestination({...account,enabled:true},scope,key,account?.provider)
   const docs=await scanAssets(tx,base,key,cursor,limit+1),assets=docs.slice(0,limit).map(doc=>{
    const a=doc.data(),reference=checkedReference(a.reference)
    if(a.schemaVersion!==1||a.datasetId!==scope.datasetId||a.epoch!==scope.epoch||doc.id!==reference.sha256||a.location?.accountKey!==key||!Number.isSafeInteger(a.locationRevision)||a.locationRevision<1)fail('verification-failed')
    return {reference,locationRevision:a.locationRevision}
   })
   return {assets,nextAfterSha256:docs.length>limit?assets.at(-1).reference.sha256:null}
  })
 }
 return {preview,confirm,read,run,pause,resume,list,listAssets}
}
