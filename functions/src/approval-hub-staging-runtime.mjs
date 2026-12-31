import {applicationDefault,getApps,initializeApp} from 'firebase-admin/app'
import {getAuth} from 'firebase-admin/auth'
import {getFirestore} from 'firebase-admin/firestore'
import {getMessaging} from 'firebase-admin/messaging'

const PROJECT='bikepart-staging-97',SHOP='bikepart-shop'
export const APPROVAL_HUB_STAGING_ACCOUNT='bikepart-approval-hub@bikepart-staging-97.iam.gserviceaccount.com'
export const APPROVAL_NOTIFY_STAGING_ACCOUNT='bikepart-approval-notify@bikepart-staging-97.iam.gserviceaccount.com'
function blocked(){throw Error('approval-denied')}

/** Trusted deployment parameters only; the caller cannot choose project, shop,
 * identity or activation. This is a guard, not evidence of hosted IAM. */
export function checkedApprovalHubStagingRuntime(env,serviceAccount,notifications=false){
  if(env?.GCLOUD_PROJECT!==PROJECT||['GOOGLE_CLOUD_PROJECT','GCP_PROJECT'].some(k=>env[k]!==undefined&&env[k]!==PROJECT)||
    env.FUNCTIONS_EMULATOR==='true'||env.FIRESTORE_EMULATOR_HOST||env.FIREBASE_AUTH_EMULATOR_HOST||
    env.FIRESTORE_HOST||env.FIREBASE_AUTH_HOST||env.GOOGLE_CLOUD_UNIVERSE_DOMAIN||env.GOOGLE_APPLICATION_CREDENTIALS||
    env.BIKEPART_APPROVAL_HUB_ENABLED!=='true'||(notifications&&env.BIKEPART_APPROVAL_NOTIFICATIONS_ENABLED!=='true')||
    typeof env.K_SERVICE!=='string'||!env.K_SERVICE||typeof env.K_REVISION!=='string'||!env.K_REVISION||env.K_REVISION.startsWith('dev-')||
    serviceAccount!==(notifications?APPROVAL_NOTIFY_STAGING_ACCOUNT:APPROVAL_HUB_STAGING_ACCOUNT))blocked()
  try{if(JSON.parse(env.FIREBASE_CONFIG).projectId!==PROJECT)blocked()}catch{blocked()}
  return {config:{projectId:PROJECT,shopId:SHOP}}
}
function sdk(name){
  const app=getApps().find(a=>a.name===name)??initializeApp({projectId:PROJECT,credential:applicationDefault()},name)
  if(app.options.projectId!==PROJECT)blocked()
  return app
}
export function makeApprovalHubStagingOptions({env=process.env,serviceAccount}){
  const checked=checkedApprovalHubStagingRuntime(env,serviceAccount)
  const app=sdk('bikepart-approval-hub-staging-v1')
  return {...checked,db:getFirestore(app),auth:getAuth(app)}
}
/** Same fixed staged activation as the Approval Hub; existing revisionless
 * records require a separately reviewed preparation, never silent fallback. */
export function checkedIamGrantStagingRuntime(env,serviceAccount){
  const checked=checkedApprovalHubStagingRuntime(env,serviceAccount)
  return {config:{...checked.config,grantWriterProtocol:1,allowRevisionlessTransition:false}}
}
export function makeIamGrantStagingOptions({env=process.env,serviceAccount}){
  const checked=checkedIamGrantStagingRuntime(env,serviceAccount)
  const app=sdk('bikepart-approval-hub-staging-v1')
  return {...checked,db:getFirestore(app),auth:getAuth(app)}
}
export function makeApprovalNotificationStagingOptions({env=process.env,serviceAccount}){
  const checked=checkedApprovalHubStagingRuntime(env,serviceAccount,true)
  const app=sdk('bikepart-approval-notify-staging-v1')
  return {...checked,db:getFirestore(app),messaging:getMessaging(app)}
}
