import test from 'node:test'
import assert from 'node:assert/strict'
import {generateKeyPairSync,randomUUID} from 'node:crypto'
import {readDeviceKey} from '../src/primary-checkout-authority.mjs'
import {policyFor} from '../src/approval-policy.mjs'
import {parseReplacementCandidate,requireReplacementContext,mayReviewReplacement} from '../src/approval-primary-replacement-policy.mjs'

function fixture(){
  const scope={projectId:'demo-bikepart-ci',shopId:'shop',datasetId:randomUUID(),liveEpoch:randomUUID(),checkoutFence:4}
  const key=generateKeyPairSync('ec',{namedCurve:'prime256v1'}).publicKey.export({type:'spki',format:'der'}).toString('base64url')
  const {installationId}=readDeviceKey(key)
  const oldId='b'.repeat(64)
  const input={requestId:randomUUID(),type:'PRIMARY_DEVICE_REPLACEMENT',policyVersion:1,scope,
    target:{installationId,deviceLabel:'Replacement phone',prior:{state:'active',authorityEpoch:7,installationId:oldId}},reason:'Replace counter'}
  const member={active:true,role:'owner',permissions:[]}
  const context={config:{projectId:scope.projectId,shopId:scope.shopId},
    live:{state:'active',schemaVersion:2,minimumClientProtocol:2,datasetId:scope.datasetId,epoch:scope.liveEpoch,checkoutFence:scope.checkoutFence},
    enrollment:{schemaVersion:1,installationId,enrolledUid:'owner',publicKeySpki:key,datasetId:scope.datasetId,liveEpoch:scope.liveEpoch},
    authority:{schemaVersion:1,state:'active',authorityEpoch:7,primaryInstallationId:oldId,datasetId:scope.datasetId,liveEpoch:scope.liveEpoch,lastConfirmedSequence:15},
    deviceProofVerified:true}
  return {scope,input,member,context}
}

test('replacement candidate is exact and not registered as an active approval type',()=>{
  const f=fixture()
  assert.deepEqual(parseReplacementCandidate(f.input),f.input)
  assert.throws(()=>policyFor(f.input.type,1),/approval-invalid/)
  for(const changed of [
    {...f.input,policyVersion:2},{...f.input,requesterUid:'forged'},{...f.input,reason:'x'.repeat(501)},
    {...f.input,target:{...f.input.target,lostPhoneRecovery:true}},
    {...f.input,target:{...f.input.target,prior:{...f.input.target.prior,state:'retired'}}},
    {...f.input,target:{...f.input.target,prior:{...f.input.target.prior,authorityEpoch:0}}},
    {...f.input,target:{...f.input.target,prior:{...f.input.target.prior,installationId:f.input.target.installationId}}},
  ])assert.throws(()=>parseReplacementCandidate(changed),/approval-invalid/)
})

test('own target enrollment, verified proof and active checkout user required',()=>{
  const f=fixture()
  assert.doesNotThrow(()=>requireReplacementContext(f.input,f.context,'owner',f.member,{requireProof:true}))
  assert.doesNotThrow(()=>requireReplacementContext(f.input,{...f.context,deviceProofVerified:false},'owner',f.member,{requireProof:false}))
  for(const [context,uid,member] of [
    [{...f.context,deviceProofVerified:false},'owner',f.member],
    [f.context,'other',f.member],
    [f.context,'owner',{...f.member,active:false}],
    [f.context,'owner',{active:true,role:'staff',permissions:[]}],
    [{...f.context,enrollment:{...f.context.enrollment,publicKeySpki:'invalid'}},'owner',f.member],
    [{...f.context,enrollment:{...f.context.enrollment,liveEpoch:randomUUID()}},'owner',f.member],
  ])assert.throws(()=>requireReplacementContext(f.input,context,uid,member,{requireProof:true}),/approval-denied/)
})

test('expected old primary and live fence must still match; draining/recovery cannot bypass',()=>{
  const f=fixture()
  for(const patch of [
    {state:'draining'},{state:'retired'},{state:'recovery-required'},{state:'preparing'},
    {authorityEpoch:8},{primaryInstallationId:'c'.repeat(64)},{datasetId:randomUUID()},
    {liveEpoch:randomUUID()},{lastConfirmedSequence:-1},{schemaVersion:2},
  ])assert.throws(()=>requireReplacementContext(f.input,{...f.context,authority:{...f.context.authority,...patch}},'owner',f.member,{requireProof:false}),/approval-stale/)
  assert.throws(()=>requireReplacementContext(f.input,{...f.context,live:{...f.context.live,checkoutFence:5}},'owner',f.member,{requireProof:false}),/approval-stale/)
  assert.equal(mayReviewReplacement('owner','admin',{active:true,role:'admin',permissions:[]}),true)
  assert.equal(mayReviewReplacement('admin','admin',{active:true,role:'admin',permissions:[]}),false)
  assert.equal(mayReviewReplacement('owner','staff',{active:true,role:'staff',permissions:['checkout']}),false)
})
