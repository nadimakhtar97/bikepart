import test from 'node:test'
import assert from 'node:assert/strict'
import { checkedPrimaryCheckoutStagingRuntime,makePrimaryCheckoutStagingOptions } from '../src/primary-checkout-staging-runtime.mjs'
import { primaryCheckoutCallableHandler } from '../src/primary-checkout-callable.mjs'

const valid={GCLOUD_PROJECT:'bikepart-staging-97',GOOGLE_CLOUD_PROJECT:'bikepart-staging-97',BIKEPART_PRIMARY_CHECKOUT_ENABLED:'true'}
const account='bikepart-primary-checkout@bikepart-staging-97.iam.gserviceaccount.com'
test('strict source package has only fixed Staging shop and explicit activation parameters',()=>{
  assert.deepEqual(checkedPrimaryCheckoutStagingRuntime(valid,account),{config:{projectId:'bikepart-staging-97',shopId:'bikepart-shop'}})
  for(const env of [{},{...valid,GCLOUD_PROJECT:'bikepart-e0528'},{...valid,GOOGLE_CLOUD_PROJECT:'bikepart-e0528'},
    {...valid,BIKEPART_PRIMARY_CHECKOUT_ENABLED:'false'},{...valid,BIKEPART_PRIMARY_CHECKOUT_ENABLED:undefined},
    {...valid,FUNCTIONS_EMULATOR:'true'},{...valid,FIRESTORE_EMULATOR_HOST:'localhost:8080'},
    {...valid,FIREBASE_AUTH_EMULATOR_HOST:'localhost:9099'},{...valid,GOOGLE_APPLICATION_CREDENTIALS:'/tmp/forbidden.json'},
    {...valid,GCP_PROJECT:'bikepart-e0528'},{...valid,FIRESTORE_HOST:'bad'},{...valid,FIREBASE_AUTH_HOST:'bad'},
    {...valid,GOOGLE_CLOUD_UNIVERSE_DOMAIN:'bad'},{...valid,FIREBASE_CONFIG:'{"projectId":"bikepart-e0528"}'}]){
    assert.throws(()=>checkedPrimaryCheckoutStagingRuntime(env,account),/authority-session-changed/)
    assert.throws(()=>makePrimaryCheckoutStagingOptions({env,serviceAccount:account}),/authority-session-changed/)
  }
  for(const serviceAccount of [null,'default','bikepart-primary-checkout@bikepart-e0528.iam.gserviceaccount.com'])
    assert.throws(()=>checkedPrimaryCheckoutStagingRuntime(valid,serviceAccount),/authority-session-changed/)
})
test('untrusted callable requests never invoke lazy runtime factory',async()=>{
  let created=0
  const handler=primaryCheckoutCallableHandler(()=>{created++;throw Error('unexpected-runtime')},'authorityStatus')
  await assert.rejects(()=>handler({data:{}}),error=>error.code==='permission-denied')
  await assert.rejects(()=>handler({auth:{uid:'test'},rawRequest:{headers:{authorization:'Bearer synthetic'}},data:{}}),error=>error.code==='invalid-argument')
  assert.equal(created,0)
})
test('well-shaped request invokes trusted factory exactly once after auth boundary',async()=>{
  let created=0
  const handler=primaryCheckoutCallableHandler(()=>{created++;throw Error('authority-session-changed')},'authorityStatus')
  await assert.rejects(()=>handler({auth:{uid:'test'},rawRequest:{headers:{authorization:'Bearer synthetic'}},data:{scope:{
    projectId:'bikepart-staging-97',shopId:'bikepart-shop',datasetId:'synthetic',liveEpoch:'synthetic',checkoutFence:0
  }}}),error=>error.code==='failed-precondition')
  assert.equal(created,1)
})

test('separate Staging discovery exports exactly the signed callable names without SDK initialization',async()=>{
  const {getApps}=await import('firebase-admin/app')
  const before=getApps().length
  const entry=await import('../src/primary-checkout-staging-entry.mjs')
  const {makePrimaryCheckoutCallables}=await import('../src/primary-checkout-callable.mjs')
  assert.deepEqual(Object.keys(entry).sort(),Object.keys(makePrimaryCheckoutCallables({})).sort())
  assert.equal(getApps().length,before)
})
