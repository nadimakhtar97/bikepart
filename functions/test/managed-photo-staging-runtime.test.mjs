import test from 'node:test'
import assert from 'node:assert/strict'
import { checkedManagedPhotoStagingRuntime,makeManagedPhotoStagingRuntime,checkedPortableBackupStagingRuntime,makePortableBackupStagingOptions } from '../src/managed-photo-staging-runtime.mjs'
const env={GCLOUD_PROJECT:'bikepart-staging-97',BIKEPART_MANAGED_PHOTO_ENABLED:'true',BIKEPART_MANAGED_PHOTO_HEADROOM_BYTES:'50000000',BIKEPART_MANAGED_PHOTO_BUDGET_BYTES:'1000000000'}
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

test('photo capacity requires explicit bounded positive trusted configuration',()=>{
  assert.deepEqual(checkedManagedPhotoStagingRuntime(env,secret).capacityPolicy,{headroomBytes:'50000000',budgetBytes:'1000000000'})
  for(const patch of [{BIKEPART_MANAGED_PHOTO_HEADROOM_BYTES:undefined},{BIKEPART_MANAGED_PHOTO_BUDGET_BYTES:'9223372036854775808'},{BIKEPART_MANAGED_PHOTO_BUDGET_BYTES:'50000000'},{BIKEPART_MANAGED_PHOTO_HEADROOM_BYTES:'0'}])
    assert.throws(()=>checkedManagedPhotoStagingRuntime({...env,...patch},secret),/session-changed/)
})
test('independent backup flag and same fixed Staging boundary',()=>{
  assert.throws(()=>makePortableBackupStagingOptions({env,secret}),/session-changed/)
  const backupEnv={...env,BIKEPART_MANAGED_PHOTO_ENABLED:'false',BIKEPART_PORTABLE_BACKUP_ENABLED:'true'}
  assert.deepEqual(checkedPortableBackupStagingRuntime(backupEnv,secret).config,{projectId:'bikepart-staging-97',shopId:'bikepart-shop'})
  for(const patch of [{GCLOUD_PROJECT:'bikepart-e0528'},{FIREBASE_AUTH_EMULATOR_HOST:'127.0.0.1:9099'},{GOOGLE_APPLICATION_CREDENTIALS:'synthetic'}])
    assert.throws(()=>makePortableBackupStagingOptions({env:{...backupEnv,...patch},secret}),/session-changed/)
})
test('inactive discovery exports every reviewed endpoint without credentials',async()=>{
  const entry=await import('../src/managed-photo-staging-entry.mjs')
  const photo=['Mode','ListAccounts','BeginEnrollment','FinishEnrollment','Upload','Publish','ReadHead','ReadChanges','ReadBlob','Move','Reconcile','ReconcileBytes','PreviewMove','ConfirmMove','ReadMove','RunMove','PauseMove','ResumeMove','ListMoveJobs','ListAssets']
  const backup=['BeginEnrollment','FinishEnrollment','ListAccounts','DisableAccount','BeginCapture','AppendChunk','SealSnapshot','BeginPhoto','SealPhoto','ListDependencies','CompleteCapture','CancelCapture','ListPendingCaptures','ListCompletedCaptures','OpenRestore','ListRestoreDependencies','ReadRestoreChunk']
  assert.deepEqual(Object.keys(entry).sort(),[...photo.map(x=>'managedPhoto'+x),...backup.map(x=>'portableBackup'+x)].sort())
})
