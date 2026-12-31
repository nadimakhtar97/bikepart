import test from 'node:test'
import assert from 'node:assert/strict'
import {getApps} from 'firebase-admin/app'
import {declaredParams} from 'firebase-functions/params'
import {checkedApprovalHubStagingRuntime,makeApprovalHubStagingOptions,makeApprovalNotificationStagingOptions,makeIamGrantStagingOptions,checkedIamGrantStagingRuntime,
  APPROVAL_HUB_STAGING_ACCOUNT,APPROVAL_NOTIFY_STAGING_ACCOUNT} from '../src/approval-hub-staging-runtime.mjs'
const project='bikepart-staging-97'
const good={GCLOUD_PROJECT:project,GOOGLE_CLOUD_PROJECT:project,FIREBASE_CONFIG:JSON.stringify({projectId:project}),
  K_SERVICE:'approvalhub',K_REVISION:'approvalhub-00001-test',BIKEPART_APPROVAL_HUB_ENABLED:'true',
  BIKEPART_APPROVAL_NOTIFICATIONS_ENABLED:'true'}

test('approval source rejects disabled, wrong project, emulator, key-file and cross-purpose identity before SDK init',()=>{
  const cfg={config:{projectId:project,shopId:'bikepart-shop'}}
  assert.deepEqual(checkedApprovalHubStagingRuntime(good,APPROVAL_HUB_STAGING_ACCOUNT),cfg)
  assert.deepEqual(checkedApprovalHubStagingRuntime(good,APPROVAL_NOTIFY_STAGING_ACCOUNT,true),cfg)
  assert.deepEqual(checkedIamGrantStagingRuntime(good,APPROVAL_HUB_STAGING_ACCOUNT),
    {config:{...cfg.config,grantWriterProtocol:1,allowRevisionlessTransition:false}})
  const before=getApps().length
  for(const env of [{}, {...good,GCLOUD_PROJECT:'bikepart-e0528'}, {...good,GCP_PROJECT:'demo-bikepart-ci'},
    {...good,BIKEPART_APPROVAL_HUB_ENABLED:'false'}, {...good,FIREBASE_CONFIG:'{}'}, {...good,FIREBASE_CONFIG:undefined},
    {...good,FIRESTORE_EMULATOR_HOST:'localhost:8080'}, {...good,FIREBASE_AUTH_EMULATOR_HOST:'localhost:9099'},
    {...good,FUNCTIONS_EMULATOR:'true'}, {...good,GOOGLE_APPLICATION_CREDENTIALS:'/tmp/key.json'},
    {...good,K_SERVICE:''}, {...good,K_REVISION:'dev-local'}]){
    assert.throws(()=>makeApprovalHubStagingOptions({env,serviceAccount:APPROVAL_HUB_STAGING_ACCOUNT}),/approval-denied/)
    assert.throws(()=>makeApprovalNotificationStagingOptions({env,serviceAccount:APPROVAL_NOTIFY_STAGING_ACCOUNT}),/approval-denied/)
    assert.throws(()=>makeIamGrantStagingOptions({env,serviceAccount:APPROVAL_HUB_STAGING_ACCOUNT}),/approval-denied/)
  }
  assert.throws(()=>checkedApprovalHubStagingRuntime(good,APPROVAL_NOTIFY_STAGING_ACCOUNT),/approval-denied/)
  assert.throws(()=>makeIamGrantStagingOptions({env:good,serviceAccount:APPROVAL_NOTIFY_STAGING_ACCOUNT}),/approval-denied/)
  assert.throws(()=>checkedApprovalHubStagingRuntime(good,APPROVAL_HUB_STAGING_ACCOUNT,true),/approval-denied/)
  assert.throws(()=>makeApprovalNotificationStagingOptions({env:{...good,BIKEPART_APPROVAL_NOTIFICATIONS_ENABLED:'false'},serviceAccount:APPROVAL_NOTIFY_STAGING_ACCOUNT}),/approval-denied/)
  assert.equal(getApps().length,before)
})

test('separate Staging entry discovers nine Approval callables, one IAM callable and two gated notification triggers without SDK initialization',async()=>{
  const before=getApps().length
  const entry=await import('../src/approval-hub-staging-entry.mjs')
  const actions=['Create','CreatePermissionChange','CreateShopAccess','Decision','Cancel','Detail','List','BindNotificationBegin','BindNotificationFinish'].map(x=>'approvalHub'+x)
  actions.push('iamUpdateGrant')
  const triggers=['approvalNotificationCreated','approvalNotificationRetry']
  assert.deepEqual(Object.keys(entry).sort(),[...actions,...triggers].sort())
  for(const name of actions)assert.equal(entry[name].__endpoint.serviceAccountEmail,APPROVAL_HUB_STAGING_ACCOUNT)
  for(const name of triggers)assert.equal(entry[name].__endpoint.serviceAccountEmail,APPROVAL_NOTIFY_STAGING_ACCOUNT)
  // This pins the actual scheduler metadata, not a comment or a mock string.
  assert.equal(entry.approvalNotificationRetry.__endpoint.scheduleTrigger.schedule,'every 5 minutes')
  assert.equal(entry.approvalNotificationRetry.__endpoint.scheduleTrigger.timeZone,'UTC')
  // New outbox events are still handled by their immediate creation trigger.
  assert.equal(entry.approvalNotificationCreated.__endpoint.eventTrigger.eventType,'google.cloud.firestore.document.v1.created')
  assert.equal(entry.approvalNotificationCreated.__endpoint.eventTrigger.eventFilterPathPatterns.document,
    'shops/bikepart-shop/approvalNotificationOutbox/{eventId}')
  for(const name of ['BIKEPART_APPROVAL_HUB_ENABLED','BIKEPART_APPROVAL_NOTIFICATIONS_ENABLED'])
    assert.equal(declaredParams.find(p=>p.name===name).options.default,'false')
  assert.equal(getApps().length,before)
})
