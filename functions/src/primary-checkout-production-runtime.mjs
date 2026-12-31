import { applicationDefault,getApps,initializeApp } from 'firebase-admin/app'
import { getAuth } from 'firebase-admin/auth'
import { getFirestore } from 'firebase-admin/firestore'

const PROJECT='bikepart-e0528',SHOP='bikepart-shop',APP='bikepart-primary-checkout-production-v1'
export const PRODUCTION_PRIMARY_ACCOUNT='bikepart-primary-checkout@bikepart-e0528.iam.gserviceaccount.com'
function blocked(){throw new Error('authority-session-changed')}

// Deployment parameters are trusted operator configuration, never request data.
// Reject accidental Staging, emulator and local key-file setups before ADC.
// These checks are not proof of a deployed service identity; IAM is separately reviewed.
export function checkedPrimaryCheckoutProductionRuntime(env,serviceAccount) {
  if(env?.GCLOUD_PROJECT!==PROJECT||
    ['GOOGLE_CLOUD_PROJECT','GCP_PROJECT'].some(key=>env[key]!==undefined&&env[key]!==PROJECT)||
    env.FUNCTIONS_EMULATOR==='true'||env.FIRESTORE_EMULATOR_HOST||env.FIREBASE_AUTH_EMULATOR_HOST||
    env.FIRESTORE_HOST||env.FIREBASE_AUTH_HOST||env.GOOGLE_CLOUD_UNIVERSE_DOMAIN||
    env.GOOGLE_APPLICATION_CREDENTIALS||env.BIKEPART_PRIMARY_CHECKOUT_PRODUCTION_ENABLED!=='true'||
    typeof env.K_SERVICE!=='string'||!env.K_SERVICE||typeof env.K_REVISION!=='string'||!env.K_REVISION||
    env.K_REVISION.startsWith('dev-')||serviceAccount!==PRODUCTION_PRIMARY_ACCOUNT)blocked()
  try{if(JSON.parse(env.FIREBASE_CONFIG).projectId!==PROJECT)blocked()}catch{blocked()}
  return {config:{projectId:PROJECT,shopId:SHOP}}
}

export function makePrimaryCheckoutProductionOptions({env=process.env,serviceAccount}) {
  const checked=checkedPrimaryCheckoutProductionRuntime(env,serviceAccount)
  const app=getApps().find(app=>app.name===APP)??initializeApp({projectId:PROJECT,credential:applicationDefault()},APP)
  if(app.options.projectId!==PROJECT)blocked()
  return {...checked,db:getFirestore(app),auth:getAuth(app)}
}
