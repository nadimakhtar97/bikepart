// NOT the normal live-sync Functions index. A separate, generated Staging-only
// source package may point to this entry after explicit rollout approval.
import { defineJsonSecret, defineString } from 'firebase-functions/params'
import { onCall } from 'firebase-functions/v2/https'
import { managedPhotoCallableHandler } from './managed-photo-callable.mjs'
import { portableBackupCallableHandler } from './portable-backup-callable.mjs'
import { makeManagedPhotoStagingRuntime,makePortableBackupStagingOptions } from './managed-photo-staging-runtime.mjs'
const oauth=defineJsonSecret('BIKEPART_MANAGED_PHOTO_OAUTH')
const enabled=defineString('BIKEPART_MANAGED_PHOTO_ENABLED',{default:'false'})
const serviceAccount=defineString('BIKEPART_MANAGED_PHOTO_SERVICE_ACCOUNT')
const headroom=defineString('BIKEPART_MANAGED_PHOTO_HEADROOM_BYTES')
const budget=defineString('BIKEPART_MANAGED_PHOTO_BUDGET_BYTES')
const backupOauth=defineJsonSecret('BIKEPART_PORTABLE_BACKUP_OAUTH')
const backupEnabled=defineString('BIKEPART_PORTABLE_BACKUP_ENABLED',{default:'false'})
const backupServiceAccount=defineString('BIKEPART_PORTABLE_BACKUP_SERVICE_ACCOUNT')
function runtime() {
  if(!/^[a-z][a-z0-9-]{3,62}@bikepart-staging-97\.iam\.gserviceaccount\.com$/.test(serviceAccount.value()))throw new Error('session-changed')
  return makeManagedPhotoStagingRuntime({env:{...process.env,BIKEPART_MANAGED_PHOTO_ENABLED:enabled.value(),BIKEPART_MANAGED_PHOTO_HEADROOM_BYTES:headroom.value(),BIKEPART_MANAGED_PHOTO_BUDGET_BYTES:budget.value()},secret:oauth.value()})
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

export const managedPhotoMove=endpoint('move')
export const managedPhotoReconcile=endpoint('reconcile')
export const managedPhotoReconcileBytes=endpoint('reconcileBytes')
export const managedPhotoPreviewMove=endpoint('previewMove')
export const managedPhotoConfirmMove=endpoint('confirmMove')
export const managedPhotoReadMove=endpoint('readMove')
export const managedPhotoRunMove=endpoint('runMove')
export const managedPhotoPauseMove=endpoint('pauseMove')
export const managedPhotoResumeMove=endpoint('resumeMove')
export const managedPhotoListMoveJobs=endpoint('listMoveJobs')
export const managedPhotoListAssets=endpoint('listAssets')

function backupEndpoint(action) {
  // The getter is invoked by object spread only after auth and exact input
  // checks in the wrapper. Options are initialized once, never at discovery.
  return onCall({region:'asia-south2',memory:'512MiB',timeoutSeconds:['sealSnapshot','sealPhoto','completeCapture','openRestore','cancelCapture'].includes(action)?540:60,maxInstances:2,concurrency:1,
    serviceAccount:backupServiceAccount,secrets:[backupOauth]},async request=>{
    let options
    const lazy={}
    const runtime=()=>{
      if(!options){
        if(!/^[a-z][a-z0-9-]{3,62}@bikepart-staging-97\.iam\.gserviceaccount\.com$/.test(backupServiceAccount.value()))throw Error('session-changed')
        options=makePortableBackupStagingOptions({env:{...process.env,BIKEPART_PORTABLE_BACKUP_ENABLED:backupEnabled.value()},secret:backupOauth.value()})
      }
      return options
    }
    for(const key of ['config','projectNumber','oauthConfig','db','auth','workloadCredential','fetch','backupFolderLabel'])
      Object.defineProperty(lazy,key,{enumerable:true,get:()=>runtime()[key]})
    return portableBackupCallableHandler(lazy,action)(request)
  })
}
export const portableBackupBeginEnrollment=backupEndpoint('beginEnrollment')
export const portableBackupFinishEnrollment=backupEndpoint('finishEnrollment')
export const portableBackupListAccounts=backupEndpoint('listAccounts')
export const portableBackupDisableAccount=backupEndpoint('disableAccount')
export const portableBackupBeginCapture=backupEndpoint('beginCapture')
export const portableBackupAppendChunk=backupEndpoint('appendChunk')
export const portableBackupSealSnapshot=backupEndpoint('sealSnapshot')
export const portableBackupBeginPhoto=backupEndpoint('beginPhoto')
export const portableBackupSealPhoto=backupEndpoint('sealPhoto')
export const portableBackupListDependencies=backupEndpoint('listDependencies')
export const portableBackupCompleteCapture=backupEndpoint('completeCapture')
export const portableBackupCancelCapture=backupEndpoint('cancelCapture')
export const portableBackupListPendingCaptures=backupEndpoint('listPendingCaptures')
export const portableBackupListCompletedCaptures=backupEndpoint('listCompletedCaptures')
export const portableBackupOpenRestore=backupEndpoint('openRestore')
export const portableBackupListRestoreDependencies=backupEndpoint('listRestoreDependencies')
export const portableBackupReadRestoreChunk=backupEndpoint('readRestoreChunk')
