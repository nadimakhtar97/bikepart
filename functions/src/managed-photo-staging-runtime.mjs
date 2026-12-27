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
export function checkedManagedPhotoStagingRuntime(env,secret) {
  if(env?.GCLOUD_PROJECT!==PROJECT||(env.GOOGLE_CLOUD_PROJECT!==undefined&&env.GOOGLE_CLOUD_PROJECT!==PROJECT)||
      env.FUNCTIONS_EMULATOR==='true'||env.FIRESTORE_EMULATOR_HOST||env.FIREBASE_AUTH_EMULATOR_HOST||
      env.GOOGLE_APPLICATION_CREDENTIALS||env.BIKEPART_MANAGED_PHOTO_ENABLED!=='true')blocked()
  if(!secret||Object.getPrototypeOf(secret)!==Object.prototype||
      Object.keys(secret).sort().join(',')!=='clientId,clientSecret,projectNumber,redirectUri'||
      typeof secret.projectNumber!=='string'||!/^\d{1,20}$/.test(secret.projectNumber)||
      typeof secret.clientId!=='string'||!/^[A-Za-z0-9_-]{10,200}\.apps\.googleusercontent\.com$/.test(secret.clientId)||
      !credential(secret.clientSecret)||typeof secret.redirectUri!=='string'||secret.redirectUri.length>2048)blocked()
  return {config:{projectId:PROJECT,shopId:SHOP},projectNumber:secret.projectNumber,
    oauthConfig:{clientId:secret.clientId,clientSecret:secret.clientSecret,redirectUri:secret.redirectUri}}
}

/** Inactive runtime factory. Only a separately reviewed Staging-specific entry
 * point may call this using a bound Secret Manager JSON parameter. The ordinary
 * Functions index never imports/exports it. ADC is the dedicated workload
 * identity; no private service-account key or caller token is accepted. */
export function makeManagedPhotoStagingRuntime({env=process.env,secret,fetch=globalThis.fetch}) {
  const checked=checkedManagedPhotoStagingRuntime(env,secret)
  const adc=applicationDefault()
  const prior=getApps().find(app=>app.name===APP)
  const app=prior??initializeApp({projectId:PROJECT,credential:adc},APP)
  if(app.options.projectId!==PROJECT)blocked()
  const secretStore=makeManagedPhotoSecretStore({projectId:PROJECT,projectNumber:checked.projectNumber,fetch,
    credential:async()=>{const token=await adc.getAccessToken();return token.access_token}})
  return makeManagedPhotoService({db:getFirestore(app),auth:getAuth(app),config:checked.config,
    oauthConfig:checked.oauthConfig,secretStore,fetch,folderLabel:'BikePart Staging managed product photos'})
}
