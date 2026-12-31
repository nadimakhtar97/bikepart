import test from 'node:test'
import assert from 'node:assert/strict'
import { randomUUID,generateKeyPairSync,sign } from 'node:crypto'
import { readDeviceKey } from '../src/primary-checkout-authority.mjs'
import { approvalCreateProofBytes,verifyApprovalCreateProof } from '../src/approval-device-proof.mjs'
import { approvalCallableHandler,makeApprovalCallables } from '../src/approval-callable.mjs'

function fixture(){
  const key=generateKeyPairSync('ec',{namedCurve:'prime256v1'})
  const publicKeySpki=key.publicKey.export({type:'spki',format:'der'}).toString('base64url')
  const {installationId}=readDeviceKey(publicKeySpki)
  const input={requestId:randomUUID(),type:'PRIMARY_DEVICE_SELECTION',policyVersion:1,
    scope:{projectId:'demo-bikepart-ci',shopId:'synthetic-shop',datasetId:randomUUID(),liveEpoch:randomUUID(),checkoutFence:2},
    target:{installationId,deviceLabel:'Synthetic phone',prior:{state:'unconfigured',authorityEpoch:null,installationId:null}},reason:'Counter setup'}
  const uid='owner',enrollment={publicKeySpki,enrolledUid:uid}
  const signature=sign('sha256',approvalCreateProofBytes(input,uid),key.privateKey).toString('base64url')
  return {input,uid,enrollment,signature}
}
test('signed request binds exact requester, type, scope, target and canonical note',()=>{
  const x=fixture()
  assert.equal(verifyApprovalCreateProof(x.input,x.uid,x.enrollment,x.signature),true)
  for(const modified of [{...x.input,requestId:randomUUID()},{...x.input,reason:'Other'},
    {...x.input,policyVersion:2},{...x.input,scope:{...x.input.scope,checkoutFence:3}},
    {...x.input,target:{...x.input.target,deviceLabel:'Different phone'}}])
    assert.equal(verifyApprovalCreateProof(modified,x.uid,x.enrollment,x.signature),false)
  assert.equal(verifyApprovalCreateProof(x.input,'different',x.enrollment,x.signature),false)
  assert.equal(verifyApprovalCreateProof(x.input,x.uid,x.enrollment,x.signature+'='),false)
})
test('invalid transport input never invokes the lazy trusted runtime',async()=>{
  let calls=0
  const options=()=>{calls++;throw Error('unexpected-runtime')}
  const req={auth:{uid:'synthetic'},rawRequest:{headers:{authorization:'Bearer synthetic'}}}
  const invalid=[
    ['create',{request:{},signature:'abc'}],
    ['decision',{requestId:randomUUID(),expectedRevision:0,decision:'APPROVED',reason:''}],
    ['cancel',{requestId:'bad',expectedRevision:1}],
    ['detail',{requestId:randomUUID(),uid:'forged'}],
    ['list',{mode:'review',after:null,limit:51}],
  ]
  for(const [action,data] of invalid)
    await assert.rejects(()=>approvalCallableHandler(options,action)({...req,data}),error=>error.code==='invalid-argument')
  await assert.rejects(()=>approvalCallableHandler(options,'create')({data:{}}),error=>error.code==='permission-denied')
  assert.equal(calls,0)
  assert.deepEqual(Object.keys(makeApprovalCallables({})).sort(),
    ['approvalHubBindNotificationBegin','approvalHubBindNotificationFinish','approvalHubCancel','approvalHubCreate','approvalHubCreatePermissionChange','approvalHubCreateShopAccess','approvalHubDecision','approvalHubDetail','approvalHubList'])
})

test('notification transport rejects caller supplied account, malformed hash and token before runtime initialization',async()=>{
  const x=fixture(),scope=x.input.scope
  let initialized=0
  const opts=()=>{initialized++;throw Error('runtime must not initialize')}
  const req={auth:{uid:x.uid},rawRequest:{headers:{authorization:'Bearer synthetic'}}}
  const begin={scope,publicKeySpki:x.enrollment.publicKeySpki,tokenHash:'a'.repeat(64),operation:'bind'}
  const finish={scope,challengeId:randomUUID(),token:'synthetic-token',signature:x.signature}
  for(const [action,data] of [['bindNotificationBegin',{...begin,uid:'forged'}],['bindNotificationBegin',{...begin,tokenHash:'bad'}],
    ['bindNotificationFinish',{...finish,token:'with spaces'}],['bindNotificationFinish',{...finish,actorUid:'forged'}]])
    await assert.rejects(()=>approvalCallableHandler(opts,action)({...req,data}),error=>error.code==='invalid-argument')
  assert.equal(initialized,0)
})
