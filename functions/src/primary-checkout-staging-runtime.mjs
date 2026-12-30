import { applicationDefault, getApps, initializeApp } from 'firebase-admin/app'
import { getAuth } from 'firebase-admin/auth'
import { getFirestore } from 'firebase-admin/firestore'

const PROJECT='bikepart-staging-97',SHOP='bikepart-shop',APP='bikepart-primary-checkout-staging-v1'
const ACCOUNT=/^[a-z][a-z0-9-]{3,62}@bikepart-staging-97\.iam\.gserviceaccount\.com$/
function blocked(){throw new Error('authority-session-changed')}

// Validate every trusted runtime parameter before SDK/ADC or any network use.
// The public request cannot choose a shop, project, account, or feature flag.
export function checkedPrimaryCheckoutStagingRuntime(env,serviceAccount) {
  if(env?.GCLOUD_PROJECT!==PROJECT||
    ['GOOGLE_CLOUD_PROJECT','GCP_PROJECT'].some(key=>env[key]!==undefined&&env[key]!==PROJECT)||
    env.FUNCTIONS_EMULATOR==='true'||env.FIRESTORE_EMULATOR_HOST||env.FIREBASE_AUTH_EMULATOR_HOST||
    env.FIRESTORE_HOST||env.FIREBASE_AUTH_HOST||env.GOOGLE_CLOUD_UNIVERSE_DOMAIN||
    env.GOOGLE_APPLICATION_CREDENTIALS||env.BIKEPART_PRIMARY_CHECKOUT_ENABLED!=='true'||
    typeof serviceAccount!=='string'||!ACCOUNT.test(serviceAccount))blocked()
  if(env.FIREBASE_CONFIG!==undefined){
    try{if(JSON.parse(env.FIREBASE_CONFIG).projectId!==PROJECT)blocked()}catch{blocked()}
  }
  return {config:{projectId:PROJECT,shopId:SHOP}}
}

export function makePrimaryCheckoutStagingOptions({env=process.env,serviceAccount}) {
  const checked=checkedPrimaryCheckoutStagingRuntime(env,serviceAccount)
  const app=getApps().find(app=>app.name===APP)??initializeApp({projectId:PROJECT,credential:applicationDefault()},APP)
  if(app.options.projectId!==PROJECT)blocked()
  return {...checked,db:getFirestore(app),auth:getAuth(app)}
}
