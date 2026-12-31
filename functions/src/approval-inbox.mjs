import { FieldPath } from 'firebase-admin/firestore'
import { approvalActor,approvalRef,requireApprovalMember,requireStoredApproval } from './approval-auth.mjs'
import { approvalError,approvalText,mayReviewApproval,mayReadOwnApproval,verifiedPendingApplicant,activeApprovalMember,applicantApprovalView,reviewableApprovalTypes } from './approval-policy.mjs'
import { parseApprovalCommand } from './approval-command.mjs'

// Display metadata is a bounded projection of the current requester member,
// returned only after read authorization. Never expose their private contact
// fields or trust a name supplied in the request payload.
function withRequesterDisplay(record,member){
  let name=null
  try{if(typeof member?.displayName==='string')name=approvalText(member.displayName,80)||null}catch{}
  const role=['admin','owner','staff'].includes(member?.role)?member.role:null
  return {...record,requesterDisplay:{name,role}}
}

export async function getApproval(options,command){
  command=parseApprovalCommand('detail',command)
  const identity=await approvalActor(options),{uid,shop}=identity,ref=approvalRef(shop,command.requestId)
  return options.db.runTransaction(async tx=>{
    const [snapshot,member]=await tx.getAll(ref,shop.collection('members').doc(uid))
    const actor=member.data(),record=requireStoredApproval(snapshot.data(),options.config,command.requestId)
    if(!mayReadOwnApproval(record,uid,actor,identity.email,identity.emailVerified)&&!mayReviewApproval(record,uid,actor))approvalError('denied')
    if(!activeApprovalMember(actor))return applicantApprovalView(record)
    const requester=(await tx.get(shop.collection('members').doc(record.requesterUid))).data()
    return withRequesterDisplay(record,requester)
  })
}

/** Server-authorized bounded chronological inbox. Cursor is the last scanned
 * record, not the last returned item, since self-review or obsolete policies
 * may filter a row. No broad client listener reveals private requests.
 */
export async function listApprovals(options,command){
  command=parseApprovalCommand('list',command)
  const identity=await approvalActor(options),{uid,shop}=identity
  return options.db.runTransaction(async tx=>{
    const member=(await tx.get(shop.collection('members').doc(uid))).data()
    if(!activeApprovalMember(member)&&!verifiedPendingApplicant(member,identity.email,identity.emailVerified))approvalError('denied')
    const types=reviewableApprovalTypes(member)
    if(command.mode==='review'&&!types.length)return {items:[],next:null,reviewAllowed:false}
    const base=shop.collection('approvals')
    let query=(command.mode==='my'?base.where('requesterUid','==',uid):base.where('type','in',types))
      .orderBy('createdAt','desc').orderBy(FieldPath.documentId(),'desc')
    if(command.after!==null)query=query.startAfter(command.after.createdAt,command.after.requestId)
    const page=await tx.get(query.limit(command.limit)),items=[]
    for(const snap of page.docs){
      const record=requireStoredApproval(snap.data(),options.config,snap.id)
      if(command.mode==='my'?mayReadOwnApproval(record,uid,member,identity.email,identity.emailVerified):mayReviewApproval(record,uid,member))items.push(record)
    }
    const uids=[...new Set(items.map(record=>record.requesterUid))]
    const requesters=uids.length?await tx.getAll(...uids.map(uid=>shop.collection('members').doc(uid))):[]
    const byUid=new Map(requesters.map(snapshot=>[snapshot.id,snapshot.data()]))
    const last=page.docs.at(-1)
    return {items:items.map(record=>activeApprovalMember(member)?withRequesterDisplay(record,byUid.get(record.requesterUid)):applicantApprovalView(record)),reviewAllowed:types.length>0,next:page.size===command.limit?{createdAt:last.data().createdAt,requestId:last.id}:null}
  })
}
