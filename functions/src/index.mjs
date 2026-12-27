import { processCustomerContactRequest } from './customer-contacts.mjs'
import { initializeApp } from 'firebase-admin/app'
import { getFirestore } from 'firebase-admin/firestore'
import { onDocumentCreated, onDocumentWritten } from 'firebase-functions/v2/firestore'
import { onSchedule } from 'firebase-functions/v2/scheduler'
import { setGlobalOptions } from 'firebase-functions/v2'
import { processRequest, retryWaiting } from './process-request.mjs'
import { processConsole, retryConsole } from './process-console.mjs'
import { digest } from './commit.mjs'
import { uuid } from './validate.mjs'
import { notifyAdminsOfPendingMember, isPendingSignup, pendingReviewMessaging } from './member-alerts.mjs'
initializeApp()
setGlobalOptions({ region: 'asia-south2' })
const db=getFirestore()
const generation='shops/{shopId}/liveGenerations/{epoch}'
async function admit(snapshot,shopId,epoch) {
  const request=snapshot.data()
  if(request.operationId!==snapshot.id || request.epoch!==epoch) {
    await snapshot.ref.parent.parent.collection('consoleErrors').doc(digest(snapshot.ref.path)).set({code:'request-path-mismatch'});return
  }
  try {await processRequest(db,shopId,request)} catch(e) {
    if(!['Rejection','TypeError','RangeError'].includes(e.constructor.name))throw e
    // Invalid requests get a safe terminal receipt, not an endlessly crashing trigger.
    if(uuid(snapshot.id)) await snapshot.ref.parent.parent.collection('results').doc(snapshot.id).create({operationId:snapshot.id,actorUid:typeof request.actorUid==='string'?request.actorUid:'',requestDigest:digest(request),status:'rejected',code:e.code??e.message}).catch(error=>{if(error.code!==6)throw error})
  }
}
export const liveRequestCreated=onDocumentCreated({document:`${generation}/requests/{operationId}`,retry:true},async event=> {
  if(event.data)await admit(event.data,event.params.shopId,event.params.epoch)
})
export const livePublicRecordWritten=onDocumentWritten({document:`${generation}/publicRecords/{recordKey}`,retry:true},event=>processConsole(db,event,'public'))
export const livePrivateRecordWritten=onDocumentWritten({document:`${generation}/privateRecords/{recordKey}`,retry:true},event=>processConsole(db,event,'private'))
export const liveDependencyCommitted=onDocumentWritten({document:`${generation}/head/{audience}`,retry:true},async event=> {
  await retryWaiting(db,event.params.shopId,event.params.epoch)
  await retryConsole(db,event.params.shopId,event.params.epoch)
})
export const liveReconcile=onSchedule('every 5 minutes',async ()=> {
  let cursor
  for(;;) {
    let query=db.collectionGroup('sync').where('schemaVersion','==',2).where('state','==','active').orderBy('__name__').limit(50)
    if(cursor)query=query.startAfter(cursor)
    const markers=await query.get()
    for(const marker of markers.docs) {
      if(marker.id!=='live' || marker.ref.parent.parent?.parent.id!=='shops')continue
      const shopId=marker.ref.parent.parent.id, epoch=marker.data().epoch
      if(!uuid(epoch))continue
      let requestCursor
      for(;;) {
        let requests=db.collection(`shops/${shopId}/liveGenerations/${epoch}/requests`).orderBy('__name__').limit(50)
        if(requestCursor)requests=requests.startAfter(requestCursor)
        const page=await requests.get()
        for(const snapshot of page.docs)await admit(snapshot,shopId,epoch)
        if(page.size<50)break
        requestCursor=page.docs.at(-1)
      }
      await retryWaiting(db,shopId,epoch);await retryConsole(db,shopId,epoch)
    }
    if(markers.size<50)break
    cursor=markers.docs.at(-1)
  }
})
export const memberPendingReviewAlert=onDocumentCreated(
  {document:'shops/{shopId}/members/{uid}',retry:true},async event=>{
    const data=event.data?.data()
    if(!data||!isPendingSignup(data))return
    await notifyAdminsOfPendingMember(
      db,pendingReviewMessaging(),event.params.shopId,event.params.uid,
    )
  },
)

export const customerContactRequestCreated=onDocumentCreated({document:generation+'/customerContactRequests/{saleId}',retry:true},async event=> {
  if(event.data)await processCustomerContactRequest(db,event.params.shopId,event.params.epoch,event.params.saleId)
})
