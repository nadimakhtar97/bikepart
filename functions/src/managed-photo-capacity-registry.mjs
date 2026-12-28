import { randomUUID } from 'node:crypto'
import { FieldValue } from 'firebase-admin/firestore'
import { digest } from './commit.mjs'
import { uuid } from './validate.mjs'
import { authorizeManagedPhoto,verifyManagedPhotoToken } from './managed-photo-auth.mjs'
import { accountDestination,matchesAsset,uploadManagedAsset } from './managed-photo-registry.mjs'
import { checkedReference,readVerifiedAsset,stageVerifiedAsset,verifyAssetBytes } from './managed-photo-assets.mjs'
import { managedAccountKeys } from './managed-photo-enrollment.mjs'
import { selectManagedPhotoAccount } from './managed-photo-capacity.mjs'

const MAX_LONG=9223372036854775807n
const token=value=>typeof value==='string'&&/^[A-Za-z0-9_-]{1,128}$/.test(value)
const same=(a,b)=>digest(a)===digest(b)
const fail=reason=>{throw new Error(reason)}
const amount=value=>{
  if(typeof value!=='string'||value.length>19||! /^(0|[1-9]\d*)$/.test(value)||BigInt(value)>MAX_LONG)fail('verification-failed')
  return BigInt(value)
}
const sum=(a,b)=>{const n=amount(a)+BigInt(b);if(n<0n||n>MAX_LONG)fail('verification-failed');return String(n)}
const fallback=reason=>['capacity-exhausted','reconnect-required'].includes(reason)
const DEFAULT_POLICY={headroomBytes:'50000000',budgetBytes:String(MAX_LONG)}

/**
 * A bounded outer operation reserves capacity before creating a provider file.
 * Each approved account gets at most one immutable candidate operation; the
 * existing upload registry owns that candidate's stable provider identity and
 * publication CAS. Unknown or ambiguous writes never release capacity or delete
 * objects. Known quota/reconnect errors may try another approved account.
 *
 * Move/reconcile share the ledger and scope checks; they change only the asset's
 * exact verified locator + revision and retain the old location atomically.
 */
export function makeManagedPhotoCapacityOperations({db,auth,config,adapterFor,capacityPolicy=DEFAULT_POLICY,now=Date.now}) {
  const policy={headroomBytes:String(amount(capacityPolicy.headroomBytes)),budgetBytes:String(amount(capacityPolicy.budgetBytes))}
  const actor=ctx=>verifyManagedPhotoToken(auth,config,ctx.idToken)
  async function currentActor(ctx,uid){if(await actor(ctx)!==uid)fail('denied')}
  function identity(kind,request,uid) {
    const scope={...request.scope},reference=checkedReference(request.reference),{operationId}=request
    if(!uuid(operationId))fail('invalid-photo')
    if(kind==='upload'&&!uuid(request.productId))fail('invalid-photo')
    if(kind!=='upload'&&(!uuid(request.destinationAccountKey)||!Number.isSafeInteger(request.expectedLocationRevision)||
        request.expectedLocationRevision<1||request.expectedLocationRevision>=Number.MAX_SAFE_INTEGER))fail('invalid-photo')
    if(kind==='reconcile'&&!token(request.objectKey))fail('invalid-photo')
    const clean={kind,scope,uid,operationId,reference,productId:kind==='upload'?request.productId:null,
      ...(kind!=='upload'?{destinationAccountKey:request.destinationAccountKey,expectedLocationRevision:request.expectedLocationRevision}:{}),
      ...(kind==='reconcile'?{objectKey:request.objectKey}:{})}
    return {...clean,requestDigest:digest(clean),action:kind==='upload'?'write':'manage'}
  }
  function opBase(i){return {schemaVersion:1,kind:'capacity-'+i.kind,datasetId:i.scope.datasetId,epoch:i.scope.epoch,
    actorUid:i.uid,requestDigest:i.requestDigest,state:'pending',attempts:[],activeAccountKey:null}}
  function validateOp(op,i) {
    if(!op)return
    if(op.schemaVersion!==1||op.kind!=='capacity-'+i.kind||op.datasetId!==i.scope.datasetId||op.epoch!==i.scope.epoch||
        op.actorUid!==i.uid||op.requestDigest!==i.requestDigest||!['pending','verified'].includes(op.state)||
        !Array.isArray(op.attempts)||op.attempts.length>5)fail('identity-reuse')
    const keys=new Set()
    for(const a of op.attempts){
      if(!uuid(a.accountKey)||!uuid(a.candidateOperationId)||keys.has(a.accountKey)||
          a.destination?.accountKey!==a.accountKey||!token(a.destination.provider)||!token(a.destination.folderKey)||
          !['held','retained','committed'].includes(a.state)||a.sizeBytes!==i.reference.sizeBytes||
          (a.objectKey!==undefined&&!token(a.objectKey)))fail('verification-failed')
      keys.add(a.accountKey)
    }
    if(op.activeAccountKey!==null&&!op.attempts.some(a=>a.accountKey===op.activeAccountKey&&a.state==='held'))fail('verification-failed')
    if(op.state==='verified'&&(!op.result||!same(op.result.reference,i.reference)))fail('verification-failed')
  }
  async function state(tx,i){
    const {base}=await authorizeManagedPhoto(tx,db,config,{scope:i.scope,uid:i.uid,action:i.action,productId:i.productId})
    const opRef=base.collection('managedPhotoOperations').doc(i.operationId),assetRef=base.collection('managedPhotoAssets').doc(i.reference.sha256)
    const [settings,operation,registry]=await tx.getAll(base.collection('managedPhotoSettings').doc('current'),opRef,assetRef)
    const keys=managedAccountKeys(settings.data(),i.scope),op=operation.data(),asset=registry.data()
    validateOp(op,i)
    if(registry.exists&&!matchesAsset(asset,i.scope,i.reference))fail('verification-failed')
    // Do not recreate a missing verified asset.
    if(op?.state==='verified'&&!registry.exists)fail('verification-failed')
    return {base,keys,op,asset,opRef,assetRef}
  }
  function initialLedger(i){return{schemaVersion:1,datasetId:i.scope.datasetId,epoch:i.scope.epoch,
    reservedBytes:'0',committedBytes:'0',...policy}}
  function checkedLedger(value,i) {
    if(!value)return initialLedger(i)
    if(value.schemaVersion!==1||value.datasetId!==i.scope.datasetId||value.epoch!==i.scope.epoch)fail('session-changed')
    amount(value.reservedBytes);amount(value.committedBytes)
    // Trusted configured policy may tighten between requests; never trust a client or stale ledger policy.
    return {...value,...policy}
  }
  async function accountState(tx,s,i,key){
    if(!s.keys.includes(key))fail('denied')
    const ref=s.base.collection('managedPhotoAccounts').doc(key),ledgerRef=s.base.collection('managedPhotoCapacity').doc(key)
    const [a,l]=await tx.getAll(ref,ledgerRef),account=a.data()
    if(!account||account.datasetId!==i.scope.datasetId||account.epoch!==i.scope.epoch||
        account.schemaVersion!==1||account.purpose!=='live'||typeof account.enabled!=='boolean')fail('session-changed')
    if(!account.enabled)fail('reconnect-required')
    const destination=accountDestination(account,i.scope,key,account.provider)
    return {account,destination,ledger:checkedLedger(l.data(),i),ledgerRef}
  }
  function unchangedAccount(a,b){return same(a.destination,b.destination)&&a.account.subject===b.account.subject&&b.account.enabled===true}
  const storedAttempt=(s,key)=>s.op?.attempts.find(a=>a.accountKey===key)
  function writeOp(tx,s,op){if(s.op)tx.set(s.opRef,op);else tx.create(s.opRef,op)}
  function replaceAttempt(op,attempt){return [...op.attempts.filter(a=>a.accountKey!==attempt.accountKey),attempt]}
  async function preflight(i,key){
    return db.runTransaction(async tx=>{const s=await state(tx,i);return {...s,...await accountState(tx,s,i,key)}})
  }
  async function adapter(ctx,i,key,acct){return adapterFor(ctx,i.scope,i.uid,i.productId,i.action,key,acct.account)}

  /** Quota is advisory. Reserve against provider usage plus all currently held
   * bytes and post-sample commits; never release held bytes by time expiry. */
  async function reserve(ctx,i,key,prepared,provider) {
    const existing=storedAttempt(prepared,key)
    let sample=null
    if(!existing){
      if(typeof provider.quota!=='function')fail('retry')
      const committedBefore=prepared.ledger.committedBytes
      const quota=await provider.quota(i.scope,prepared.destination)
      if(!quota)fail('retry')
      try{amount(quota.limitBytes);amount(quota.usageBytes)}catch{fail('retry')}
      const sampleAt=now()
      if(!Number.isSafeInteger(sampleAt)||sampleAt<0)fail('retry')
      sample={quota:{limitBytes:quota.limitBytes,usageBytes:quota.usageBytes},sampleAt,sampleCommittedBytes:committedBefore}
    }
    await currentActor(ctx,i.uid)
    const candidateOperationId=randomUUID()
    return db.runTransaction(async tx=>{
      const s=await state(tx,i)
      if(i.kind==='upload'&&s.asset)return {dedup:true}
      if(i.kind!=='upload'&&s.asset?.locationRevision!==i.expectedLocationRevision)fail('session-changed')
      if(!same(s.keys,prepared.keys))fail('session-changed')
      const a=await accountState(tx,s,i,key)
      if(!unchangedAccount(prepared,a))fail('session-changed')
      const op=s.op??opBase(i),old=storedAttempt(s,key)
      if(op.state==='verified')return {done:op.result}
      if(op.activeAccountKey&&op.activeAccountKey!==key)fail('session-changed')
      if(old){
        if(!same(old.destination,a.destination)||old.state==='committed'||amount(a.ledger.reservedBytes)<BigInt(i.reference.sizeBytes))fail('session-changed')
        const attempt={...old,state:'held'}
        writeOp(tx,s,{...op,activeAccountKey:key,attempts:replaceAttempt(op,attempt)})
        return {attempt}
      }
      if(!sample||op.attempts.length>=5)fail('session-changed')
      const evaluated=selectManagedPhotoAccount([{...a.ledger,...sample,accountKey:key,enabled:true}],i.reference.sizeBytes,now())
      if(evaluated.status!=='selected')fail(evaluated.status)
      const attempt={accountKey:key,candidateOperationId,destination:a.destination,sizeBytes:i.reference.sizeBytes,state:'held'}
      tx.set(a.ledgerRef,{...a.ledger,...sample,reservedBytes:sum(a.ledger.reservedBytes,i.reference.sizeBytes)})
      writeOp(tx,s,{...op,activeAccountKey:key,attempts:replaceAttempt(op,attempt)})
      return {attempt}
    })
  }
  async function retain(ctx,i,key){
    await currentActor(ctx,i.uid)
    await db.runTransaction(async tx=>{
      const s=await state(tx,i),a=storedAttempt(s,key)
      if(s.op?.state==='verified'||!a||s.op.activeAccountKey!==key)return
      // A response may fail after creation. Keep its reservation and immutable identity.
      writeOp(tx,s,{...s.op,activeAccountKey:null,attempts:replaceAttempt(s.op,{...a,state:'retained'})})
    })
  }
  function committedLedger(a,i){return{...a.ledger,reservedBytes:sum(a.ledger.reservedBytes,-i.reference.sizeBytes),
    committedBytes:sum(a.ledger.committedBytes,i.reference.sizeBytes)}}
  async function dedup(ctx,i){
    const prepared=await db.runTransaction(async tx=>{const s=await state(tx,i);if(!s.asset)fail('session-changed')
      return {...s,...await accountState(tx,s,i,s.asset.location.accountKey)}})
    const p=await adapter(ctx,i,prepared.asset.location.accountKey,prepared)
    await readVerifiedAsset(p,i.scope,prepared.asset.location,i.reference)
    await currentActor(ctx,i.uid)
    return db.runTransaction(async tx=>{
      const s=await state(tx,i)
      if(!s.asset||!same(s.asset,prepared.asset))fail('session-changed')
      const a=await accountState(tx,s,i,s.asset.location.accountKey)
      if(!unchangedAccount(prepared,a))fail('session-changed')
      const op=s.op??opBase(i),held=storedAttempt(s,a.destination.accountKey)
      // Recover a crash between candidate publication and the outer ledger settle.
      let finalized=op
      if(held&&held.state!=='committed'){
        const candidate=(await tx.get(s.base.collection('managedPhotoOperations').doc(held.candidateOperationId))).data()
        if(candidate?.state==='verified'&&same(candidate.destination,a.destination)&&
            (candidate.providerObjectKey===s.asset.location.objectKey||(!candidate.providerObjectKey&&s.asset.location.objectKey===held.candidateOperationId))){
          tx.set(a.ledgerRef,committedLedger(a,i))
          finalized={...op,attempts:replaceAttempt(op,{...held,state:'committed'})}
        }
      }
      const result={reference:i.reference}
      if(op.state!=='verified'||finalized!==op)writeOp(tx,s,{...finalized,state:'verified',activeAccountKey:null,result})
      return result
    })
  }

  async function upload(ctx,request,uid){
    const i=identity('upload',request,uid)
    verifyAssetBytes(i.reference,request.bytes)
    const initial=await db.runTransaction(tx=>state(tx,i))
    if(initial.asset)return dedup(ctx,i)
    if(!initial.keys.length)fail('reconnect-required')
    // Resume the active account first after transient failure, not another provider.
    const ordered=initial.op?.activeAccountKey?[initial.op.activeAccountKey,...initial.keys.filter(k=>k!==initial.op.activeAccountKey)]:initial.keys
    let reconnect=false
    for(const key of ordered){
      let claimed=false
      try{
        const prepared=await preflight(i,key)
        if(prepared.asset)return dedup(ctx,i)
        const provider=await adapter(ctx,i,key,prepared)
        const reserved=await reserve(ctx,i,key,prepared,provider)
        if(reserved.dedup)return dedup(ctx,i)
        if(reserved.done)return reserved.done
        claimed=true
        const attempt=reserved.attempt
        async function assertReservation(tx,destination) {
          const s=await state(tx,i),current=storedAttempt(s,key)
          if(!s.keys.includes(key)||s.op?.state!=='pending'||s.op.activeAccountKey!==key||
              current?.state!=='held'||current.candidateOperationId!==attempt.candidateOperationId||
              !same(current.destination,destination))fail('session-changed')
          const a=await accountState(tx,s,i,key)
          if(!same(a.destination,destination)||amount(a.ledger.reservedBytes)<BigInt(i.reference.sizeBytes))fail('session-changed')
        }
        await uploadManagedAsset({db,auth,config,idToken:ctx.idToken,adapter:provider,accountKey:key,assertReservation},
          {...request,scope:i.scope,reference:i.reference,operationId:attempt.candidateOperationId})
        return dedup(ctx,i)
      }catch(error){
        if(!fallback(error?.message))throw error
        if(error.message==='reconnect-required')reconnect=true
        // A previously held active attempt may now require reconnect before new I/O.
        if(claimed||initial.op?.activeAccountKey===key)await retain(ctx,i,key)
      }
    }
    fail(reconnect?'reconnect-required':'capacity-exhausted')
  }

  async function existingOperation(i){
    const s=await db.runTransaction(tx=>state(tx,i))
    if(s.op?.state==='verified')return {done:s.op.result}
    if(!s.asset||s.asset.locationRevision!==i.expectedLocationRevision)fail('session-changed')
    return s
  }
  async function allocateMoveKey(ctx,i,key,provider,attempt){
    if(attempt.objectKey)return attempt.objectKey
    const proposed=typeof provider.allocateObjectKey==='function'?await provider.allocateObjectKey(i.scope,attempt.destination):attempt.candidateOperationId
    if(!token(proposed))fail('verification-failed')
    await currentActor(ctx,i.uid)
    return db.runTransaction(async tx=>{
      const s=await state(tx,i),a=storedAttempt(s,key)
      if(s.asset?.locationRevision!==i.expectedLocationRevision||s.op?.activeAccountKey!==key||
          a?.candidateOperationId!==attempt.candidateOperationId)fail('session-changed')
      if(a.objectKey)return a.objectKey
      writeOp(tx,s,{...s.op,attempts:replaceAttempt(s.op,{...a,objectKey:proposed})})
      return proposed
    })
  }
  /** Exactly one old revision is retained before changing the current locator.
   * No product head is rewritten and no provider delete API is reachable. */
  async function finalizeRelocation(ctx,i,source,destination,location,attempt=null){
    await currentActor(ctx,i.uid)
    return db.runTransaction(async tx=>{
      const s=await state(tx,i)
      if(s.op?.state==='verified')return s.op.result
      if(!s.asset||!same(s.asset,source.asset)||s.asset.locationRevision!==i.expectedLocationRevision)fail('session-changed')
      const target=await accountState(tx,s,i,i.destinationAccountKey)
      if(!unchangedAccount(destination,target)||location.provider!==target.destination.provider||
          location.accountKey!==target.destination.accountKey||location.folderKey!==target.destination.folderKey)fail('session-changed')
      const retainedRef=s.base.collection('managedPhotoRetainedLocations').doc(i.reference.sha256+'-'+i.expectedLocationRevision)
      const oldRetained=(await tx.get(retainedRef)).data()
      if(oldRetained)fail('verification-failed')
      const op=s.op??opBase(i),current=storedAttempt(s,i.destinationAccountKey)
      if(attempt&&(!current||current.candidateOperationId!==attempt.candidateOperationId||
          current.objectKey!==location.objectKey||op.activeAccountKey!==i.destinationAccountKey))fail('session-changed')
      const revision=i.expectedLocationRevision+1,result={status:i.kind==='move'?'moved':'reconciled',reference:i.reference,locationRevision:revision}
      tx.create(retainedRef,{schemaVersion:1,datasetId:i.scope.datasetId,epoch:i.scope.epoch,reference:i.reference,
        location:s.asset.location,locationRevision:i.expectedLocationRevision,retainedAt:FieldValue.serverTimestamp()})
      tx.update(s.assetRef,{location,locationRevision:revision,verifiedAt:FieldValue.serverTimestamp()})
      tx.set(target.ledgerRef,attempt?committedLedger(target,i):{...target.ledger,
        committedBytes:sum(target.ledger.committedBytes,i.reference.sizeBytes)})
      writeOp(tx,s,{...op,state:'verified',activeAccountKey:null,result,
        attempts:attempt?replaceAttempt(op,{...current,state:'committed'}):op.attempts})
      return result
    })
  }
  async function move(ctx,request,uid){
    const i=identity('move',request,uid),s=await existingOperation(i)
    if(s.done)return s.done
    if(s.asset.location.accountKey===i.destinationAccountKey)fail('invalid-photo')
    const source=await preflight(i,s.asset.location.accountKey),target=await preflight(i,i.destinationAccountKey)
    if(!same(source.asset,s.asset)||!same(target.asset,s.asset))fail('session-changed')
    const reader=await adapter(ctx,i,source.asset.location.accountKey,source)
    const bytes=await readVerifiedAsset(reader,i.scope,source.asset.location,i.reference)
    const writer=await adapter(ctx,i,i.destinationAccountKey,target),reserved=await reserve(ctx,i,i.destinationAccountKey,target,writer)
    if(reserved.done)return reserved.done
    const attempt=reserved.attempt,objectKey=await allocateMoveKey(ctx,i,i.destinationAccountKey,writer,attempt)
    const candidate=await stageVerifiedAsset(writer,{scope:i.scope,destination:attempt.destination,reference:i.reference,
      operationId:attempt.candidateOperationId,bytes,objectKey})
    return finalizeRelocation(ctx,i,source,target,candidate.location,attempt)
  }
  async function reconcile(ctx,request,uid){
    const i=identity('reconcile',request,uid),s=await existingOperation(i)
    if(s.done)return s.done
    // One exact file selected/granted by the Admin, under the approved private
    // account. A pre-bound managed file can be adopted; an otherwise private
    // granted file is copied into the registered folder, never modified.
    const target=await preflight(i,i.destinationAccountKey)
    if(!same(target.asset,s.asset))fail('session-changed')
    const location={...target.destination,objectKey:i.objectKey}
    if(same(location,s.asset.location))fail('invalid-photo')
    const reader=await adapter(ctx,i,i.destinationAccountKey,target)
    try {
      await readVerifiedAsset(reader,i.scope,location,i.reference)
    }catch(error){
      if(error?.message!=='verification-failed'||typeof reader.readGranted!=='function')throw error
      const bytes=await reader.readGranted(i.scope,target.destination,i.objectKey,i.reference)
      verifyAssetBytes(i.reference,bytes)
      const reserved=await reserve(ctx,i,i.destinationAccountKey,target,reader)
      if(reserved.done)return reserved.done
      const attempt=reserved.attempt,objectKey=await allocateMoveKey(ctx,i,i.destinationAccountKey,reader,attempt)
      const candidate=await stageVerifiedAsset(reader,{scope:i.scope,destination:attempt.destination,reference:i.reference,
        operationId:attempt.candidateOperationId,bytes,objectKey})
      return finalizeRelocation(ctx,i,s,target,candidate.location,attempt)
    }
    return finalizeRelocation(ctx,i,s,target,location)
  }
  // A native picker gives the Admin exact selected bytes, not Drive tokens.
  // The existing registered hash and immutable size prove identity; never
  // reinterpret, recompress or update the product reference.
  async function reconcileBytes(ctx,request,uid){
    const i=identity('reconcile-bytes',request,uid),s=await existingOperation(i)
    verifyAssetBytes(i.reference,request.bytes)
    if(s.done)return s.done
    const target=await preflight(i,i.destinationAccountKey)
    if(!same(target.asset,s.asset))fail('session-changed')
    const writer=await adapter(ctx,i,i.destinationAccountKey,target),reserved=await reserve(ctx,i,i.destinationAccountKey,target,writer)
    if(reserved.done)return reserved.done
    const attempt=reserved.attempt,objectKey=await allocateMoveKey(ctx,i,i.destinationAccountKey,writer,attempt)
    const candidate=await stageVerifiedAsset(writer,{scope:i.scope,destination:attempt.destination,reference:i.reference,
      operationId:attempt.candidateOperationId,bytes:request.bytes,objectKey})
    return finalizeRelocation(ctx,i,s,target,candidate.location,attempt)
  }
  return {upload,move,reconcile,reconcileBytes}
}
