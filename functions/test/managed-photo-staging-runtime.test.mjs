import test from 'node:test'
import assert from 'node:assert/strict'
import { checkedManagedPhotoStagingRuntime,makeManagedPhotoStagingRuntime } from '../src/managed-photo-staging-runtime.mjs'
const env={GCLOUD_PROJECT:'bikepart-staging-97',BIKEPART_MANAGED_PHOTO_ENABLED:'true'}
const secret={projectNumber:'123456789',clientId:'1234567890-synthetic.apps.googleusercontent.com',clientSecret:'fake-server-only',redirectUri:''}
test('trusted Staging config exact environment and fixed project/shop',()=>{
  const result=checkedManagedPhotoStagingRuntime(env,secret)
  assert.deepEqual(result.config,{projectId:'bikepart-staging-97',shopId:'bikepart-shop'})
  for(const extra of [{GCLOUD_PROJECT:'bikepart-e0528'},{GOOGLE_CLOUD_PROJECT:'demo-bikepart-permissions'},
    {FUNCTIONS_EMULATOR:'true'},{FIRESTORE_EMULATOR_HOST:'127.0.0.1:8080'},
    {FIREBASE_AUTH_EMULATOR_HOST:'127.0.0.1:9099'},{GOOGLE_APPLICATION_CREDENTIALS:'synthetic-key'},
    {BIKEPART_MANAGED_PHOTO_ENABLED:'false'}]) assert.throws(()=>makeManagedPhotoStagingRuntime({env:{...env,...extra},secret}),/session-changed/)
  for(const changed of [{clientId:'bad'},{clientSecret:''},{projectNumber:123},{projectNumber:'not-number'},{provider:'fake'}])
    assert.throws(()=>checkedManagedPhotoStagingRuntime(env,{...secret,...changed}),/session-changed/)
})
