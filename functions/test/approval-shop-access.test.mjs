import test from 'node:test'
import assert from 'node:assert/strict'
import {randomUUID} from 'node:crypto'
import {parseApprovalCommand} from '../src/approval-command.mjs'
import {createApproval,decideApproval,cancelApproval} from '../src/approval-state.mjs'
const uid='pending-applicant',email='applicant@example.test',admin={active:true,role:'admin',permissions:[]}
const member={active:false,role:'pendingApproval',permissions:[],email,displayName:'Applicant'}
const scope={projectId:'demo-bikepart-ci',shopId:'bikepart-shop',datasetId:randomUUID(),liveEpoch:randomUUID(),checkoutFence:0}
const request={requestId:randomUUID(),type:'SHOP_ACCESS',policyVersion:1,scope,target:{applicantUid:uid},reason:'Join shop'}
const config={projectId:scope.projectId,shopId:scope.shopId},live={state:'active',schemaVersion:2,minimumClientProtocol:2,datasetId:scope.datasetId,epoch:scope.liveEpoch}
const context={actorUid:uid,actorMember:member,requesterMember:member,actorEmail:email,actorEmailVerified:true,config,live,now:1000}
const review={...context,actorUid:'admin',actorMember:admin,now:1001}
const grant={role:'staff',permissions:['checkout','receiveStock']}
const denied=e=>e.message==='approval-denied',invalid=e=>e.message==='approval-invalid'

test('shop access submission accepts only stable ID plus reason, no caller-selected grant or subject',()=>{
 const input={requestId:request.requestId,reason:request.reason}
 assert.deepEqual(parseApprovalCommand('createShopAccess',input),input)
 for(const extra of [{uid},{scope},{target:request.target},{grant}])assert.throws(()=>parseApprovalCommand('createShopAccess',{...input,...extra}),invalid)
})
test('pending applicant eligibility is narrow and binds verified email, UID and current shop scope',()=>{
 const record=createApproval(request,context)
 assert.equal(record.requesterUid,uid)
 assert.equal(record.status,'PENDING')
 for(const patch of [{actorEmailVerified:false},{actorEmail:'other@example.test'},{actorUid:'foreign'},{actorMember:{...member,permissions:['checkout']}},{actorMember:{...member,active:true}}, {actorMember:{...member,role:'staff'}}])assert.throws(()=>createApproval(request,{...context,...patch}),denied)
 assert.equal(cancelApproval(record,1,context).status,'CANCELLED')
})
test('review requires explicit exact role and grants, pending applicant and current Admin',()=>{
 const record=createApproval(request,context),command={expectedRevision:1,decision:'APPROVED',reason:'',grant}
 const next=decideApproval(record,command,review)
 assert.deepEqual(next.decision.grant,{role:'staff',permissions:['checkout','receiveStock']})
 assert.equal(next.effect.state,'EXECUTION_PENDING')
 for(const bad of [{role:'admin',permissions:[]},{role:'staff',permissions:['unknown']},{role:'staff',permissions:['checkout','checkout']}])assert.throws(()=>decideApproval(record,{...command,grant:bad},review),invalid)
 assert.throws(()=>decideApproval(record,{expectedRevision:1,decision:'APPROVED',reason:''},review),invalid)
 assert.throws(()=>decideApproval(record,command,{...review,actorUid:uid}),denied)
 assert.throws(()=>decideApproval(record,command,{...review,requesterMember:{...member,active:true,role:'staff'}}),denied)
 assert.equal(decideApproval(record,{expectedRevision:1,decision:'REJECTED',reason:'Not yet'},review).status,'REJECTED')
 assert.throws(()=>decideApproval(record,{...command,decision:'REJECTED'},review),invalid)
})
