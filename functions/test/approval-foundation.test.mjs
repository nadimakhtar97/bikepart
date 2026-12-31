import test from 'node:test'
import assert from 'node:assert/strict'
import { randomUUID,generateKeyPairSync } from 'node:crypto'
import { readDeviceKey } from '../src/primary-checkout-authority.mjs'
import { policyFor,parseApprovalCreate,mayReviewApproval } from '../src/approval-policy.mjs'
import { createApproval,assertSameApprovalRequest,approvalConflictKey,decideApproval,cancelApproval,expireApproval,invalidateApproval } from '../src/approval-state.mjs'

function fixture(){
  const scope={projectId:'demo-bikepart-permissions',shopId:'synthetic-shop',datasetId:randomUUID(),liveEpoch:randomUUID(),checkoutFence:4}
  const key=generateKeyPairSync('ec',{namedCurve:'prime256v1'}).publicKey.export({type:'spki',format:'der'}).toString('base64url')
  const {installationId}=readDeviceKey(key)
  const input={requestId:randomUUID(),type:'PRIMARY_DEVICE_SELECTION',policyVersion:1,scope,
    target:{installationId,deviceLabel:'Counter phone',prior:{state:'unconfigured',authorityEpoch:null,installationId:null}},reason:'Set up counter'}
  const member={active:true,role:'owner',permissions:[]}
  const admin={active:true,role:'admin',permissions:[]}
  const context={actorUid:'owner',actorMember:member,now:1000,config:{projectId:scope.projectId,shopId:scope.shopId},
    live:{state:'active',schemaVersion:2,minimumClientProtocol:2,datasetId:scope.datasetId,epoch:scope.liveEpoch,checkoutFence:scope.checkoutFence},
    enrollment:{schemaVersion:1,installationId,enrolledUid:'owner',publicKeySpki:key,datasetId:scope.datasetId,liveEpoch:scope.liveEpoch},
    authority:null,deviceProofVerified:true}
  const reviewer={...context,actorUid:'admin',actorMember:admin,requesterMember:member,now:1100}
  return {input,context,reviewer,member,admin}
}

test('only an explicitly supported typed policy with a bounded exact request shape is admitted',()=>{
  const f=fixture()
  assert.equal(policyFor(f.input.type,1).expiresAfterMs,86400000)
  assert.deepEqual(parseApprovalCreate(f.input),f.input)
  for(const request of [
    {...f.input,type:'__proto__'}, {...f.input,type:'SHOP_ACCESS'}, {...f.input,policyVersion:2},
    {...f.input,requestId:'not-a-uuid'}, {...f.input,requesterUid:'forged'}, {...f.input,recipientUid:'admin'},
    {...f.input,effect:'grant-admin'}, {...f.input,reason:'x'.repeat(501)}, {...f.input,reason:'bad\u0000'},
    {...f.input,scope:{...f.input.scope,unknown:1}}, {...f.input,scope:{...f.input.scope,checkoutFence:-1}},
    {...f.input,target:{...f.input.target,installationId:'x'}}, {...f.input,target:{...f.input.target,deviceLabel:'x'.repeat(81)}},
    {...f.input,target:{...f.input.target,prior:{state:'active',authorityEpoch:1,installationId:'a'.repeat(64)}}},
  ]) assert.throws(()=>parseApprovalCreate(request),/approval-invalid/)
})

test('create requires verified current scope, checkout grant and enrolled installation proof bound to requester',()=>{
  const f=fixture(), record=createApproval(f.input,f.context)
  assert.equal(record.requesterUid,'owner')
  assert.equal(record.status,'PENDING')
  assert.equal(record.revision,1)
  assert.equal(record.expiresAt,86401000)
  assert.deepEqual(record.effect,{state:'NOT_STARTED'})
  for(const context of [
    {...f.context,actorMember:{...f.member,active:false}},
    {...f.context,actorMember:{...f.member,role:'staff',permissions:[]}},
    {...f.context,actorMember:{...f.member,role:'pendingApproval'}},
    {...f.context,actorUid:'other'},
    {...f.context,deviceProofVerified:false},
    {...f.context,enrollment:{...f.context.enrollment,installationId:'f'.repeat(64)}},
    {...f.context,enrollment:{...f.context.enrollment,datasetId:randomUUID()}},
    {...f.context,live:{...f.context.live,checkoutFence:5}},
    {...f.context,authority:{state:'active',authorityEpoch:1,primaryInstallationId:'a'.repeat(64)}},
  ]) assert.throws(()=>createApproval(f.input,context),/approval-(denied|stale)/)
  assert.equal(createApproval(f.input,{...f.context,actorMember:{active:true,role:'staff',permissions:['checkout']}}).status,'PENDING')
})

test('canonical retry must match immutable target, actor, scope and request ID',()=>{
  const f=fixture(), record=createApproval(f.input,f.context)
  assert.equal(assertSameApprovalRequest(record,f.input,'owner'),record)
  for(const input of [{...f.input,reason:'Different'}, {...f.input,requestId:randomUUID()},
    {...f.input,target:{...f.input.target,deviceLabel:'Other'}}, {...f.input,scope:{...f.input.scope,checkoutFence:5}}])
    assert.throws(()=>assertSameApprovalRequest(record,input,'owner'),/approval-conflict/)
  assert.throws(()=>assertSameApprovalRequest(record,f.input,'other'),/approval-conflict/)
  assert.equal(approvalConflictKey(record),approvalConflictKey(createApproval({...f.input,requestId:randomUUID()},f.context)))
})

test('review eligibility is current active admin only, never the requester',()=>{
  const f=fixture(), record=createApproval(f.input,f.context)
  assert.equal(mayReviewApproval(record,'admin',f.admin),true)
  assert.equal(mayReviewApproval(record,'owner',f.admin),false)
  assert.equal(mayReviewApproval(record,'staff',{active:true,role:'staff',permissions:['checkout']}),false)
  assert.equal(mayReviewApproval(record,'admin',{...f.admin,active:false}),false)
  assert.equal(mayReviewApproval({...record,policyVersion:99},'admin',f.admin),false)
})

test('approved decision is a new immutable revision with execution still pending',()=>{
  const f=fixture(), record=createApproval(f.input,f.context)
  const approved=decideApproval(record,{expectedRevision:1,decision:'APPROVED',reason:''},f.reviewer)
  assert.equal(approved.status,'APPROVED')
  assert.equal(approved.revision,2)
  assert.deepEqual(approved.effect,{state:'EXECUTION_PENDING'})
  assert.deepEqual(approved.decision,{byUid:'admin',at:1100,reason:''})
  assert.equal(record.status,'PENDING')
  assert.deepEqual(approved.target,record.target)
  assert.throws(()=>decideApproval(approved,{expectedRevision:2,decision:'APPROVED',reason:''},f.reviewer),/approval-conflict/)
})

test('decision rejects stale revision, self/revoked approver, revoked requester and changed authority',()=>{
  const f=fixture(), record=createApproval(f.input,f.context), command={expectedRevision:1,decision:'APPROVED',reason:''}
  assert.throws(()=>decideApproval(record,{...command,expectedRevision:2},f.reviewer),/approval-conflict/)
  for(const context of [{...f.reviewer,actorUid:'owner'}, {...f.reviewer,actorMember:{...f.admin,active:false}},
    {...f.reviewer,requesterMember:{...f.member,active:false}}, {...f.reviewer,live:{...f.context.live,checkoutFence:5}},
    {...f.reviewer,authority:{state:'active',authorityEpoch:1,primaryInstallationId:'f'.repeat(64)}}])
    assert.throws(()=>decideApproval(record,command,context),/approval-(denied|stale)/)
})

test('reject, cancel, expiry and invalidation never start execution or permit a later approval',()=>{
  const f=fixture(), record=createApproval(f.input,f.context), command={expectedRevision:1,decision:'REJECTED',reason:'Not now'}
  const rejected=decideApproval(record,command,f.reviewer)
  assert.equal(rejected.status,'REJECTED')
  assert.equal(rejected.decision.reason,'Not now')
  const cancelled=cancelApproval(record,1,{...f.context,now:1100})
  const expired=expireApproval(record,record.expiresAt)
  const invalidated=invalidateApproval(record,1,1200)
  for(const result of [rejected,cancelled,expired,invalidated]){
    assert.equal(result.revision,2)
    assert.deepEqual(result.effect,{state:'NOT_STARTED'})
    assert.throws(()=>decideApproval(result,{...command,expectedRevision:2},f.reviewer),/approval-conflict/)
  }
  assert.equal(cancelled.status,'CANCELLED')
  assert.equal(expired.status,'EXPIRED')
  assert.equal(invalidated.status,'INVALIDATED')
  assert.throws(()=>cancelApproval(record,1,f.reviewer),/approval-denied/)
  assert.throws(()=>expireApproval(record,record.expiresAt-1),/approval-conflict/)
  assert.throws(()=>decideApproval(record,command,{...f.reviewer,now:record.expiresAt}),/approval-expired/)
})

test('retired primary selection is bound to exact retired installation and epoch',()=>{
  const f=fixture(), prior={state:'retired',authorityEpoch:4,installationId:'e'.repeat(64)}
  const input={...f.input,target:{...f.input.target,prior}}
  const authority={state:'retired',authorityEpoch:4,primaryInstallationId:prior.installationId,
    datasetId:input.scope.datasetId,liveEpoch:input.scope.liveEpoch}
  const record=createApproval(input,{...f.context,authority})
  assert.equal(decideApproval(record,{expectedRevision:1,decision:'APPROVED',reason:''},{...f.reviewer,authority}).status,'APPROVED')
  for(const current of [{...authority,authorityEpoch:5},{...authority,state:'draining'},{...authority,primaryInstallationId:'d'.repeat(64)}])
    assert.throws(()=>decideApproval(record,{expectedRevision:1,decision:'APPROVED',reason:''},{...f.reviewer,authority:current}),/approval-stale/)
  assert.throws(()=>parseApprovalCreate({...input,target:{...input.target,prior:{...prior,installationId:input.target.installationId}}}),/approval-invalid/)
})

test('descriptive labels cannot contain invisible directional overrides, and malformed records fail review closed',()=>{
  const f=fixture(),record=createApproval(f.input,f.context)
  assert.throws(()=>parseApprovalCreate({...f.input,target:{...f.input.target,deviceLabel:'Counter\u202ephone'}}),/approval-invalid/)
  assert.equal(mayReviewApproval({...record,requesterUid:null},'admin',f.admin),false)
  assert.equal(mayReviewApproval({...record,schemaVersion:2},'admin',f.admin),false)
})
