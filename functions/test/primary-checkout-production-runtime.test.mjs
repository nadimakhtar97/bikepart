import test from 'node:test'
import assert from 'node:assert/strict'
import { checkedPrimaryCheckoutProductionRuntime,makePrimaryCheckoutProductionOptions } from '../src/primary-checkout-production-runtime.mjs'
import { getApps } from 'firebase-admin/app'
import { declaredParams } from 'firebase-functions/params'
import { makePrimaryCheckoutCallables } from '../src/primary-checkout-callable.mjs'
const project='bikepart-e0528'
const account='bikepart-primary-checkout@bikepart-e0528.iam.gserviceaccount.com'
const accepted={GCLOUD_PROJECT:project,GOOGLE_CLOUD_PROJECT:project,
  FIREBASE_CONFIG:JSON.stringify({projectId:project}),
  K_SERVICE:'primarycheckoutauthoritystatus',K_REVISION:'primarycheckoutauthoritystatus-00001-test',
  BIKEPART_PRIMARY_CHECKOUT_PRODUCTION_ENABLED:'true'}

test('production source requires separate explicit activation, fixed project, managed runtime and dedicated identity',()=>{
  assert.deepEqual(checkedPrimaryCheckoutProductionRuntime(accepted,account),{config:{projectId:project,shopId:'bikepart-shop'}})
  const invalid=[{}, {...accepted,GCLOUD_PROJECT:'bikepart-staging-97'},
    {...accepted,GOOGLE_CLOUD_PROJECT:'bikepart-staging-97'},
    {...accepted,GCP_PROJECT:'demo-bikepart-ci'},
    {...accepted,BIKEPART_PRIMARY_CHECKOUT_PRODUCTION_ENABLED:'false'},
    {...accepted,BIKEPART_PRIMARY_CHECKOUT_PRODUCTION_ENABLED:undefined,BIKEPART_PRIMARY_CHECKOUT_ENABLED:'true'},
    {...accepted,FIREBASE_CONFIG:undefined}, {...accepted,FIREBASE_CONFIG:'not json'},
    {...accepted,FIREBASE_CONFIG:JSON.stringify({projectId:'bikepart-staging-97'})},
    {...accepted,K_SERVICE:''},{...accepted,K_REVISION:''},{...accepted,K_REVISION:'dev-local'},
    {...accepted,FUNCTIONS_EMULATOR:'true'},
    {...accepted,FIRESTORE_EMULATOR_HOST:'localhost:8080'},
    {...accepted,FIREBASE_AUTH_EMULATOR_HOST:'localhost:9099'},
    {...accepted,FIRESTORE_HOST:'other'},
    {...accepted,FIREBASE_AUTH_HOST:'other'},
    {...accepted,GOOGLE_CLOUD_UNIVERSE_DOMAIN:'other'},
    {...accepted,GOOGLE_APPLICATION_CREDENTIALS:'/tmp/forbidden.json'}]
  const before=getApps().length
  for(const env of invalid){
    assert.throws(()=>checkedPrimaryCheckoutProductionRuntime(env,account),/authority-session-changed/)
    assert.throws(()=>makePrimaryCheckoutProductionOptions({env,serviceAccount:account}),/authority-session-changed/)
  }
  for(const serviceAccount of [null,'default','bikepart-primary-checkout@bikepart-staging-97.iam.gserviceaccount.com',
    'other@bikepart-e0528.iam.gserviceaccount.com']){
    assert.throws(()=>checkedPrimaryCheckoutProductionRuntime(accepted,serviceAccount),/authority-session-changed/)
    assert.throws(()=>makePrimaryCheckoutProductionOptions({env:accepted,serviceAccount}),/authority-session-changed/)
  }
  assert.equal(getApps().length,before)
})

test('production and staging entries expose exact same signed callable API with isolated identity and no SDK initialization',async()=>{
  const before=getApps().length
  const production=await import('../src/primary-checkout-production-entry.mjs')
  const staging=await import('../src/primary-checkout-staging-entry.mjs')
  const expected=Object.keys(makePrimaryCheckoutCallables({})).sort()
  assert.deepEqual(Object.keys(production).sort(),expected)
  assert.deepEqual(Object.keys(staging).sort(),expected)
  for(const name of expected)assert.equal(production[name].__endpoint.serviceAccountEmail,account)
  assert.equal(declaredParams.find(param=>param.name==='BIKEPART_PRIMARY_CHECKOUT_PRODUCTION_ENABLED').options.default,false)
  assert.equal(getApps().length,before)
})
