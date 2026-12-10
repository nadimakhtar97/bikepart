import { digest, canonical, snapshotIdentity, canMirror } from './commit.mjs'
import { validateRequest, validateHead, Rejection } from './validate.mjs'
import { processRequest } from './process-request.mjs'
const business = snapshot => {if(!snapshot.exists)return null;const {_mirror,...body}=snapshot.data();return body}
export function consoleOperationId(path, identity) {
  const hex=digest([path,identity]).slice(0,32)
  return `${hex.slice(0,8)}-${hex.slice(8,12)}-${hex.slice(12,16)}-${hex.slice(16,20)}-${hex.slice(20)}`
}
async function repair(db,base,key,audience,source) {
  await db.runTransaction(async tx=> {
    const ref=base.collection(`${audience}Records`).doc(key)
    const [snapshot,head]=await tx.getAll(ref,base.collection(`${audience}Heads`).doc(key))
    const prior=head.data()
    if(!prior || !canMirror(snapshot,prior,source)) return
    if(prior.deleted) {
      if(snapshot.exists) {
        tx.set(base.collection('mirrorDeletes').doc(digest([snapshot.ref.path,snapshotIdentity(snapshot)])),{digest:digest(snapshot.data())})
        tx.delete(ref)
      }
      return
    }
    try { validateHead(key,audience,prior.fields) } catch(e) {
      if(e instanceof Rejection || e instanceof TypeError || e instanceof RangeError)return
      throw e
    }
    const mirror={token:digest(['repair',source,prior.fields]),digest:digest(prior.fields)}
    tx.set(ref,{...prior.fields,_mirror:mirror})
    tx.update(head.ref,{mirror})
    tx.set(base.collection('mirrorTokens').doc(mirror.token),{digest:mirror.digest,recordKey:key,audience})
  })
}
export async function processConsole(db,event,audience) {
  const {shopId,epoch,recordKey}=event.params, {before,after}=event.data
  const base=db.doc(`shops/${shopId}/liveGenerations/${epoch}`), beforeBody=business(before), afterBody=business(after)
  if(canonical(beforeBody)===canonical(afterBody)) return {status:'noop'}
  if(!after.exists && before.exists) {
    const issued=(await base.collection('mirrorDeletes').doc(digest([before.ref.path,snapshotIdentity(before)])).get()).data()
    if(issued?.digest===digest(before.data()))return {status:'mirror'}
  }
  const raw=after.data(), token=raw?._mirror?.token
  if(token && /^[a-f0-9]{64}$/.test(token)) {
    const issued=(await base.collection('mirrorTokens').doc(token).get()).data()
    if(issued?.recordKey===recordKey && issued.audience===audience && issued.digest===raw._mirror.digest && issued.digest===digest(afterBody)) return {status:'mirror'}
  }
  const source={path:after.ref.path,updateTime:snapshotIdentity(after),digest:after.exists?digest(raw):null}
  const operationId=consoleOperationId(after.ref.path,after.exists?snapshotIdentity(after):event.id)
  const inbox=base.collection('consoleInbox').doc(operationId)
  // Preserve original event evidence once. Retries must not use function execution time.
  let saved=(await inbox.get()).data()
  if(!saved) {
    const marker=(await db.doc(`shops/${shopId}/sync/live`).get()).data()
    if(!marker || marker.epoch!==epoch || marker.state!=='active') return {status:'inactive'}
    const time=after.exists?after.updateTime.toMillis():Date.parse(event.time)
    if(!Number.isFinite(time)) throw new Error('invalid-event-time')
    const fraction=after.exists?after.updateTime.nanoseconds%1000000:Number((/\.(\d+)Z$/.exec(event.time)?.[1]??'0').padEnd(9,'0').slice(3,9))
    const changed=after.exists ? Object.fromEntries(Object.entries(afterBody).filter(([k,v])=>canonical(beforeBody?.[k])!==canonical(v))) : {}
    // Removing any business field is an explicit clear, not a silently omitted patch.
    if(after.exists && beforeBody) for(const k of Object.keys(beforeBody)) if(!Object.hasOwn(afterBody,k)) changed[k]=null
    const request={schemaVersion:2,datasetId:marker.datasetId,epoch,operationId,actorUid:'console',deviceId:'firestore-console',kind:after.exists?(before.exists?'edit':'create'):'delete',editedAtMillis:String(Math.floor(time)),counter:String(fraction),changes:[{audience,recordKey,fields:changed,dependencies:[]}]}
    saved={request,source,eventId:event.id,status:'pending'}
    await db.runTransaction(async tx=> {const previous=await tx.get(inbox);if(!previous.exists)tx.create(inbox,saved)})
    saved=(await inbox.get()).data()
  }
  return processConsoleInbox(db,shopId,epoch,operationId,saved)
}
export async function processConsoleInbox(db,shopId,epoch,operationId,saved) {
  const base=db.doc(`shops/${shopId}/liveGenerations/${epoch}`), inbox=base.collection('consoleInbox').doc(operationId)
  const {request,source}=saved, {recordKey,audience}=request.changes[0]
  let result
  try {
    validateRequest(request)
    result=await processRequest(db,shopId,request,{source})
  } catch(e) {
    if(!(e instanceof Rejection || e instanceof TypeError || e instanceof RangeError))throw e
    result={status:'rejected',code:e.code??e.message}
  }
  if(result.status==='rejected') {
    // Never copy a malformed payload/customer text into error messages.
    await base.collection('consoleErrors').doc(operationId).set({eventId:saved.eventId,recordKey,code:result.code,operationId})
    await repair(db,base,recordKey,audience,source)
  } else if(['applied','superseded'].includes(result.status)) await repair(db,base,recordKey,audience,source)
  await inbox.update({status:result.status})
  return result
}
export async function retryConsole(db,shopId,epoch) {
  let cursor
  for(;;) {
    let query=db.collection(`shops/${shopId}/liveGenerations/${epoch}/consoleInbox`).where('status','in',['pending','waiting-dependency']).orderBy('__name__').limit(50)
    if(cursor)query=query.startAfter(cursor)
    const snapshots=await query.get()
    for(const snapshot of snapshots.docs) await processConsoleInbox(db,shopId,epoch,snapshot.id,snapshot.data())
    if(snapshots.size<50)return
    cursor=snapshots.docs.at(-1)
  }
}
