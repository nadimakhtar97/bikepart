import {beginPortableBackupEnrollment,finishPortableBackupEnrollment,listPortableBackupAccounts,disablePortableBackupAccount,resolvePortableBackupCredential} from './portable-backup-enrollment.mjs'
import {makePortableDriveAdapter,makePortableDriveFolderBinder} from './portable-backup-drive.mjs'
import {exchangeManagedDriveCode,refreshManagedDriveToken} from './managed-photo-oauth.mjs'
import {makePortableBackupSecretStore} from './managed-photo-secrets.mjs'
import {validatePortableBackupPlan,normalizePortableRestoreSelection,PORTABLE_PHOTO_MAX_BYTES} from './portable-backup.mjs'
import {reservePortableBackup,findPortableBackupObject,registerPortableBackupPin,uploadPortableBackupObject,uploadPortableBackupManifest,prepareStoredPortableRestore,inspectStoredRestoreSnapshot,readStoredRestoreRange} from './portable-backup-store.mjs'

/** Inactive internal job API. Construct once per authenticated request, with
 * trusted environment and producer; never deserialize these callbacks from a
 * client request. The Android ingress must stage bounded immutable objects and
 * verify capture provenance, not pass a large base64 callable payload. */
export function makePortableBackupService(options){
  const {limits,fetch,oauthConfig,backupFolderLabel}=options
  if(!limits||!['maxSnapshotBytes','maxPhotoReferences','maxManifestBytes'].every(key=>Number.isSafeInteger(limits[key])&&limits[key]>0))throw Error('invalid-portable-backup')
  const settings={...options,
    serverClientId:options.serverClientId??oauthConfig?.clientId,
    secretStore:options.secretStore??makePortableBackupSecretStore({projectId:options.config?.projectId,projectNumber:options.projectNumber,credential:options.workloadCredential,fetch}),
    exchange:options.exchange??(request=>exchangeManagedDriveCode({config:oauthConfig,fetch,...request})),
    refresh:options.refresh??(request=>refreshManagedDriveToken({config:oauthConfig,fetch,...request})),
    allocateFolderKey:options.allocateFolderKey??(request=>binder(request).allocateFolderKey()),
    bindFolder:options.bindFolder??(request=>binder(request).bindFolder(request.folderKey,request.existing)),
  }
  function binder(request){return makePortableDriveFolderBinder({scope:request.scope,accountKey:request.accountKey,subject:request.subject,folderLabel:backupFolderLabel,credential:async()=>({subject:request.subject,accessToken:request.accessToken}),fetch})}
  const factory=options.adapterFactory??(resolved=>makePortableDriveAdapter({...resolved,fetch,maxObjectBytes:Math.max(limits.maxSnapshotBytes,limits.maxManifestBytes,PORTABLE_PHOTO_MAX_BYTES)}))
  async function resolved(selection){
    const {source,destination}=selection
    const credential=await resolvePortableBackupCredential(settings,{scope:{projectId:source.projectId,shopId:source.shopId},accountKey:destination.accountKey})
    if(['provider','accountKey','folderKey'].some(key=>destination[key]!==credential.backupScope[key]))throw Error('denied')
    if(options.expectedBackupAccountRevision!==undefined&&credential.authorizationRevision!==options.expectedBackupAccountRevision)throw Error('session-changed')
    return credential
  }
  async function writer(plan){
    const credential=await resolved(plan),adapter=await factory(credential)
    return {...settings,adapter,expectedBackupAccountRevision:credential.authorizationRevision,openRead:context=>adapter.openRead(context)}
  }
  return {
    beginEnrollment:request=>beginPortableBackupEnrollment(settings,request),
    finishEnrollment:request=>finishPortableBackupEnrollment(settings,request),
    listAccounts:request=>listPortableBackupAccounts(settings,request),
    disableAccount:request=>disablePortableBackupAccount(settings,request),
    async reserve(value){const plan=validatePortableBackupPlan(value,limits),credential=await resolved(plan);return reservePortableBackup({...settings,expectedBackupAccountRevision:credential.authorizationRevision},plan,limits)},
    async reuse(value,request){
      const plan=validatePortableBackupPlan(value,limits),configured=await writer(plan),prior=await findPortableBackupObject(configured,plan,request,limits)
      if(!prior)return null
      const pin=await registerPortableBackupPin(configured,plan,prior,limits);return {status:'verified',kind:pin.kind,reference:pin.reference}
    },
    async upload(value,request,openSource){
      const plan=validatePortableBackupPlan(value,limits),pin=await uploadPortableBackupObject(await writer(plan),plan,request,openSource,limits)
      return {status:'verified',kind:pin.kind,reference:pin.reference}
    },
    async complete(value){
      const plan=validatePortableBackupPlan(value,limits),marker=await uploadPortableBackupManifest(await writer(plan),plan,limits)
      return {status:'complete',captureId:marker.captureId,planDigest:marker.planDigest}
    },
    async inspectRestore(value,staging){const selection=normalizePortableRestoreSelection(value);return inspectStoredRestoreSnapshot(await writer(selection),selection,staging,limits)},
    async readRestoreRange(value,request){const selection=normalizePortableRestoreSelection(value);return readStoredRestoreRange(await writer(selection),selection,request,limits)},
    async prepareRestore(value,staging){
      const selection=normalizePortableRestoreSelection(value)
      return prepareStoredPortableRestore(await writer(selection),selection,staging,limits)
    },
  }
}
