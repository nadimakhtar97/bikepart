import { applicationDefault, getApps, initializeApp } from 'firebase-admin/app'
import { getAuth } from 'firebase-admin/auth'
import { getFirestore } from 'firebase-admin/firestore'
import { makeManagedPhotoSecretStore } from './managed-photo-secrets.mjs'
import { makeManagedPhotoService } from './managed-photo-service.mjs'

const PROJECT='bikepart-staging-97',SHOP='bikepart-shop',APP='bikepart-managed-photo-staging-v1'
function blocked(){throw new Error('session-changed')}
const credential=value=>typeof value==='string'&&value.length>0&&value.length<=8192&&!/\s/.test(value)
/** Validate before creating any SDK credential/network client. Runtime config is
 * supplied by trusted deployment parameters, never Android/request JSON. No
 * default production project, emulator fallback or service-account key files. */
function checkedStaging(env,secret,flag) {
  if(env?.GCLOUD_PROJECT!==PROJECT||(env.GOOGLE_CLOUD_PROJECT!==undefined&&env.GOOGLE_CLOUD_PROJECT!==PROJECT)||
      env.FUNCTIONS_EMULATOR==='true'||env.FIRESTORE_EMULATOR_HOST||env.FIREBASE_AUTH_EMULATOR_HOST||
      env.GOOGLE_APPLICATION_CREDENTIALS||env[flag]!=='true')blocked()
  if(!secret||Object.getPrototypeOf(secret)!==Object.prototype||
      Object.keys(secret).sort().join(',')!=='clientId,clientSecret,projectNumber,redirectUri'||
      typeof secret.projectNumber!=='string'||!/^\d{1,20}$/.test(secret.projectNumber)||
      typeof secret.clientId!=='string'||!/^[A-Za-z0-9_-]{10,200}\.apps\.googleusercontent\.com$/.test(secret.clientId)||
      !credential(secret.clientSecret)||typeof secret.redirectUri!=='string'||secret.redirectUri.length>2048)blocked()
  return {config:{projectId:PROJECT,shopId:SHOP},projectNumber:secret.projectNumber,
    oauthConfig:{clientId:secret.clientId,clientSecret:secret.clientSecret,redirectUri:secret.redirectUri}}
}

/** Capacity is an explicitly trusted per-account byte policy, not a client
 * request nor a promise of provider quota/billing limits. */
export function checkedManagedPhotoStagingRuntime(env,secret) {
  const checked=checkedStaging(env,secret,'BIKEPART_MANAGED_PHOTO_ENABLED')
  const value=name=>{
    const raw=env[name]
    if(typeof raw!=='string'||!/^([1-9][0-9]{0,18})$/.test(raw)||BigInt(raw)>9223372036854775807n)blocked()
    return raw
  }
  const headroomBytes=value('BIKEPART_MANAGED_PHOTO_HEADROOM_BYTES'),budgetBytes=value('BIKEPART_MANAGED_PHOTO_BUDGET_BYTES')
  if(BigInt(headroomBytes)>=BigInt(budgetBytes))blocked()
  return {...checked,capacityPolicy:{headroomBytes,budgetBytes}}
}
export function checkedPortableBackupStagingRuntime(env,secret) {
  return checkedStaging(env,secret,'BIKEPART_PORTABLE_BACKUP_ENABLED')
}
function sdk(name) {
  const adc=applicationDefault()
  const prior=getApps().find(app=>app.name===name)
  const app=prior??initializeApp({projectId:PROJECT,credential:adc},name)
  if(app.options.projectId!==PROJECT)blocked()
  return {db:getFirestore(app),auth:getAuth(app),workloadCredential:async()=>{const token=await adc.getAccessToken();return token.access_token}}
}
/** Inactive runtime factory. The ordinary Functions index never imports it.
 * Dedicated workload ADC only; no key file or caller credential accepted. */
export function makeManagedPhotoStagingRuntime({env=process.env,secret,fetch=globalThis.fetch}) {
  const checked=checkedManagedPhotoStagingRuntime(env,secret),services=sdk(APP)
  const secretStore=makeManagedPhotoSecretStore({projectId:PROJECT,projectNumber:checked.projectNumber,fetch,credential:services.workloadCredential})
  return makeManagedPhotoService({db:services.db,auth:services.auth,config:checked.config,
    oauthConfig:checked.oauthConfig,secretStore,fetch,capacityPolicy:checked.capacityPolicy,folderLabel:'BikePart Staging managed product photos'})
}
export function makePortableBackupStagingOptions({env=process.env,secret,fetch=globalThis.fetch}) {
  const checked=checkedPortableBackupStagingRuntime(env,secret)
  return {...checked,...sdk('bikepart-portable-backup-staging-v1'),fetch,backupFolderLabel:'BikePart Staging portable backups'}
}
