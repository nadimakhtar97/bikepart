// Isolated source-only entrypoint; no exports from ordinary live-sync index.
import {defineString} from 'firebase-functions/params'
import {onDocumentCreated} from 'firebase-functions/v2/firestore'
import {onSchedule} from 'firebase-functions/v2/scheduler'
import {logger} from 'firebase-functions'
import {makeApprovalCallables} from './approval-callable.mjs'
import {makeAdminGrantCallable} from './admin-grant-callable.mjs'
import {dispatchApprovalNotificationPage,dispatchDueApprovalNotifications} from './approval-notification-outbox.mjs'
import {makeApprovalHubStagingOptions,makeApprovalNotificationStagingOptions,makeIamGrantStagingOptions,
  APPROVAL_HUB_STAGING_ACCOUNT,APPROVAL_NOTIFY_STAGING_ACCOUNT} from './approval-hub-staging-runtime.mjs'

const enabled=defineString('BIKEPART_APPROVAL_HUB_ENABLED',{default:'false'})
const notifyEnabled=defineString('BIKEPART_APPROVAL_NOTIFICATIONS_ENABLED',{default:'false'})
const handlers=makeApprovalCallables(()=>makeApprovalHubStagingOptions({
  env:{...process.env,BIKEPART_APPROVAL_HUB_ENABLED:enabled.value()},serviceAccount:APPROVAL_HUB_STAGING_ACCOUNT
}),{serviceAccount:APPROVAL_HUB_STAGING_ACCOUNT})
export const approvalHubCreate=handlers.approvalHubCreate
export const approvalHubCreateShopAccess=handlers.approvalHubCreateShopAccess
export const approvalHubCreatePermissionChange=handlers.approvalHubCreatePermissionChange
export const approvalHubDecision=handlers.approvalHubDecision
export const approvalHubCancel=handlers.approvalHubCancel
export const approvalHubDetail=handlers.approvalHubDetail
export const approvalHubList=handlers.approvalHubList
export const approvalHubBindNotificationBegin=handlers.approvalHubBindNotificationBegin
export const approvalHubBindNotificationFinish=handlers.approvalHubBindNotificationFinish
// Source packaging only. Deploy verified Rules denial before independently
// approved activation; no revisionless active-member migration is assumed.
export const iamUpdateGrant=makeAdminGrantCallable(()=>makeIamGrantStagingOptions({
  env:{...process.env,BIKEPART_APPROVAL_HUB_ENABLED:enabled.value()},serviceAccount:APPROVAL_HUB_STAGING_ACCOUNT
}),{serviceAccount:APPROVAL_HUB_STAGING_ACCOUNT})

function notificationRuntime(){
  if(enabled.value()!=='true'||notifyEnabled.value()!=='true')return null
  return makeApprovalNotificationStagingOptions({env:{...process.env,BIKEPART_APPROVAL_HUB_ENABLED:enabled.value(),
    BIKEPART_APPROVAL_NOTIFICATIONS_ENABLED:notifyEnabled.value()},serviceAccount:APPROVAL_NOTIFY_STAGING_ACCOUNT})
}
// Initial hint uses only the fixed path/event ID. Leased due polling covers
// failures, abandoned work, subsequent pages and no-recipient retry.
export const approvalNotificationCreated=onDocumentCreated({region:'asia-south2',
  document:'shops/bikepart-shop/approvalNotificationOutbox/{eventId}',memory:'256MiB',timeoutSeconds:60,
  maxInstances:4,concurrency:1,serviceAccount:APPROVAL_NOTIFY_STAGING_ACCOUNT},async event=>{
  const options=notificationRuntime()
  if(!options)return
  await dispatchApprovalNotificationPage(options,event.params.eventId)
})
export const approvalNotificationRetry=onSchedule({region:'asia-south2',schedule:'every 1 minutes',timeZone:'UTC',
  memory:'256MiB',timeoutSeconds:120,maxInstances:1,concurrency:1,serviceAccount:APPROVAL_NOTIFY_STAGING_ACCOUNT},async()=>{
  const options=notificationRuntime()
  if(!options)return
  const result=await dispatchDueApprovalNotifications(options)
  logger.info('step=approval_notification_due outcome=checked',result)
})
