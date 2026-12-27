// NOT the normal live-sync Functions index. A separate, generated Staging-only
// source package may point to this entry after explicit rollout approval.
import { defineJsonSecret, defineString } from 'firebase-functions/params'
import { onCall } from 'firebase-functions/v2/https'
import { managedPhotoCallableHandler } from './managed-photo-callable.mjs'
import { makeManagedPhotoStagingRuntime } from './managed-photo-staging-runtime.mjs'
const oauth=defineJsonSecret('BIKEPART_MANAGED_PHOTO_OAUTH')
const enabled=defineString('BIKEPART_MANAGED_PHOTO_ENABLED',{default:'false'})
const serviceAccount=defineString('BIKEPART_MANAGED_PHOTO_SERVICE_ACCOUNT')
function runtime() {
  if(!/^[a-z][a-z0-9-]{3,62}@bikepart-staging-97\.iam\.gserviceaccount\.com$/.test(serviceAccount.value()))throw new Error('session-changed')
  return makeManagedPhotoStagingRuntime({env:{...process.env,BIKEPART_MANAGED_PHOTO_ENABLED:enabled.value()},secret:oauth.value()})
}
function endpoint(action) {
  // Secret value and ADC never read by deployment discovery, nor before the
  // callable handler's authentication/shape boundary validates the request.
  const service={[action]:async(...args)=>runtime()[action](...args)}
  return onCall({region:'asia-south2',memory:'512MiB',timeoutSeconds:60,maxInstances:4,concurrency:2,
    serviceAccount,secrets:[oauth]},managedPhotoCallableHandler(service,action))
}
export const managedPhotoMode=endpoint('mode')
export const managedPhotoListAccounts=endpoint('listAccounts')
export const managedPhotoBeginEnrollment=endpoint('beginEnrollment')
export const managedPhotoFinishEnrollment=endpoint('finishEnrollment')
export const managedPhotoUpload=endpoint('upload')
export const managedPhotoPublish=endpoint('publish')
export const managedPhotoReadHead=endpoint('readHead')
export const managedPhotoReadChanges=endpoint('readChanges')
export const managedPhotoReadBlob=endpoint('readBlob')
