import test from 'node:test'
import assert from 'node:assert/strict'
import {portableBackupCallableHandler} from '../src/portable-backup-callable.mjs'
const fakeToken='synthetic-firebase-token',captureId='11111111-1111-4111-8111-111111111111',uploadId='22222222-2222-4222-8222-222222222222'
const req=data=>({auth:{uid:'admin'},rawRequest:{headers:{authorization:'Bearer '+fakeToken}},data})
test('bounded callable authenticates first, rejects extra fields, oversized payloads and missing token before service',async()=>{
  let calls=0;const options={ingressFactory:o=>({appendChunk:async data=>{assert.equal(o.idToken,fakeToken);calls++;return {nextOffset:3}}})}
  const handler=portableBackupCallableHandler(options,'appendChunk'),data={captureId,uploadId,offset:0,chunkSha256:'a'.repeat(64),bytesBase64:'YWJj'}
  await assert.rejects(handler({data}),e=>e.code==='permission-denied');await assert.rejects(handler(req({...data,secret:'bad'})),e=>e.code==='invalid-argument');await assert.rejects(handler(req({...data,bytesBase64:'a'.repeat(100000)})),e=>e.code==='invalid-argument');assert.equal(calls,0)
  assert.deepEqual(await handler(req(data)),{nextOffset:3});assert.equal(calls,1)
})
test('callable returns sanitized known error code and does not disclose provider details',async()=>{
  const handler=portableBackupCallableHandler({egressFactory:()=>({openRestore:async()=>{throw Error('secret-provider-URL')}})},'openRestore')
  await assert.rejects(handler(req({accountKey:'account',captureId})),e=>e.code==='internal'&&e.message==='retry')
})
