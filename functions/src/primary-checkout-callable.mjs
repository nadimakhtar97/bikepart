import { HttpsError,onCall } from 'firebase-functions/v2/https'
import { logger } from 'firebase-functions'
import { beginPrimaryEnrollment, finishPrimaryEnrollment, preparePrimaryAuthority,
  readPrimaryAuthorityStatus, primaryAuthorityStatus, requestPrimaryDrain, beginPrimarySeal, finishPrimarySeal, declarePrimaryLost, readLostRecoveryStatus, resolveLostRecoveryRequests, recordLostRecoveryCounts, readLostRecoveryCountPage, beginLostRecoveryVerification, verifyLostRecoveryPage, beginPrimaryActivation, finishPrimaryActivation, publishPrimarySale, publishPrimaryMovement, publishPrimaryCatalog, processSecondaryCheckoutRequest, processSecondaryStockRequest, readPrimaryProjectionPage, readPrimaryStockSnapshotPage, readPrimaryHistoryPage } from './primary-checkout-authority.mjs'

const actions={
  beginEnrollment:{keys:['scope','publicKeySpki'],run:beginPrimaryEnrollment},
  finishEnrollment:{keys:['scope','challengeId','signature'],run:finishPrimaryEnrollment},
  prepareAuthority:{keys:['scope','installationId'],run:async(options,data)=>
    primaryAuthorityStatus(await preparePrimaryAuthority(options,data))},
  requestDrain:{keys:['scope','authorityEpoch','installationId'],run:requestPrimaryDrain},
  beginSeal:{keys:['scope'],run:beginPrimarySeal},
  finishSeal:{keys:['scope','challenge','signature'],run:finishPrimarySeal},
  declareLost:{keys:['scope','authorityEpoch','installationId','physicalRetirementAcknowledged','unsyncedSalesAcknowledged'],run:declarePrimaryLost},
  lostRecoveryStatus:{keys:['scope','authorityEpoch','recoveryId'],run:readLostRecoveryStatus},
  resolveLostRequests:{keys:['scope','authorityEpoch','recoveryId'],run:resolveLostRecoveryRequests},
  recordLostCounts:{keys:['scope','authorityEpoch','recoveryId','counts'],run:recordLostRecoveryCounts},
  lostCountPage:{keys:['scope','authorityEpoch','recoveryId','afterProductId','limit'],run:readLostRecoveryCountPage},
  beginLostVerification:{keys:['scope','authorityEpoch','recoveryId'],run:beginLostRecoveryVerification},
  verifyLostPage:{keys:['scope','authorityEpoch','recoveryId'],run:verifyLostRecoveryPage},
  beginActivation:{keys:['scope'],run:beginPrimaryActivation},
  finishActivation:{keys:['scope','challengeId','signature'],run:finishPrimaryActivation},
  publishSale:{keys:['envelope','payload','signature'],run:publishPrimarySale},
  publishMovement:{keys:['envelope','payload','signature'],run:publishPrimaryMovement},
  publishCatalog:{keys:['envelope','payload','signature'],run:publishPrimaryCatalog},
  secondaryRequest:{keys:['envelope','payload','signature'],run:processSecondaryCheckoutRequest},
  secondaryStockRequest:{keys:['envelope','payload','signature'],run:processSecondaryStockRequest},
  projectionPage:{keys:['scope','authorityEpoch','afterSequence','limit'],run:readPrimaryProjectionPage},
  stockSnapshotPage:{keys:['scope','authorityEpoch','snapshotSequence','afterProductId','limit'],run:readPrimaryStockSnapshotPage},
  historyPage:{keys:['scope','authorityEpoch','afterSequence','limit','audienceKey'],run:readPrimaryHistoryPage},
  // Name this endpoint primaryCheckoutAuthorityStatus to avoid exposing raw records.
  authorityStatus:{keys:['scope'],run:readPrimaryAuthorityStatus},
}
function shape(value,keys){
  if(!value||typeof value!=='object'||Array.isArray(value)||Object.keys(value).length!==keys.length||
    keys.some(key=>!Object.hasOwn(value,key)))throw new Error('invalid-authority-request')
}
function parse(action,data){
  shape(data,actions[action].keys)
  if(['publishSale','publishMovement','publishCatalog','secondaryRequest','secondaryStockRequest'].includes(action)){
    if(typeof data.payload!=='string'||Buffer.byteLength(data.payload,'utf8')>(action==='publishSale'?480000:(action==='publishCatalog'||action==='secondaryStockRequest')?120000:action==='secondaryRequest'?64000:12000)||
      typeof data.signature!=='string'||data.signature.length>144)throw new Error('invalid-authority-request')
    return data // Strict signed envelope and complete receipt validation occurs in the transaction service.
  }
  shape(data.scope,['projectId','shopId','datasetId','liveEpoch','checkoutFence'])
  if(Object.entries(data.scope).some(([key,value])=>key==='checkoutFence'?!Number.isSafeInteger(value):
    typeof value!=='string'||value.length<1||value.length>128))throw new Error('invalid-authority-request')
  if(action==='requestDrain'){
    if(!Number.isSafeInteger(data.authorityEpoch)||typeof data.installationId!=='string'||data.installationId.length!==64)throw new Error('invalid-authority-request')
    return {...data,scope:{...data.scope}}
  }
  if(action==='finishSeal'){
    if(typeof data.signature!=='string'||data.signature.length>144||!data.challenge||
      Buffer.byteLength(JSON.stringify(data.challenge),'utf8')>2048)throw new Error('invalid-authority-request')
    return {...data,scope:{...data.scope}}
  }
  if(action==='declareLost'){
    if(!Number.isSafeInteger(data.authorityEpoch)||typeof data.installationId!=='string'||data.installationId.length!==64||
      data.physicalRetirementAcknowledged!==true||data.unsyncedSalesAcknowledged!==true)throw new Error('invalid-authority-request')
    return {...data,scope:{...data.scope}}
  }
  if(['lostRecoveryStatus','resolveLostRequests','recordLostCounts','lostCountPage','beginLostVerification','verifyLostPage'].includes(action)){
    if(!Number.isSafeInteger(data.authorityEpoch)||((typeof data.recoveryId!=='string'||data.recoveryId.length!==36)&&!(action==='lostRecoveryStatus'&&data.recoveryId===null)))throw new Error('invalid-authority-request')
    if(action==='recordLostCounts'&&(!Array.isArray(data.counts)||data.counts.length>40||Buffer.byteLength(JSON.stringify(data.counts),'utf8')>16384))throw new Error('invalid-authority-request')
    if(action==='lostCountPage'&&(!Number.isSafeInteger(data.limit)||(data.afterProductId!==null&&(typeof data.afterProductId!=='string'||data.afterProductId.length!==36))))throw new Error('invalid-authority-request')
    return {...data,scope:{...data.scope}}
  }
  if(action==='projectionPage'){
    if(!['authorityEpoch','afterSequence','limit'].every(key=>Number.isSafeInteger(data[key])))throw new Error('invalid-authority-request')
    return {...data,scope:{...data.scope}}
  }
  if(action==='stockSnapshotPage'){
    if(!Number.isSafeInteger(data.authorityEpoch)||!Number.isSafeInteger(data.limit)||
      (data.snapshotSequence!==null&&!Number.isSafeInteger(data.snapshotSequence))||
      (data.afterProductId!==null&&(typeof data.afterProductId!=='string'||data.afterProductId.length>36)))throw new Error('invalid-authority-request')
    return {...data,scope:{...data.scope}}
  }
  if(action==='historyPage'){
    if(!['authorityEpoch','afterSequence','limit'].every(key=>Number.isSafeInteger(data[key]))||
      (data.audienceKey!==null&&(typeof data.audienceKey!=='string'||data.audienceKey.length!==64)))throw new Error('invalid-authority-request')
    return {...data,scope:{...data.scope}}
  }
  for(const key of actions[action].keys.filter(key=>key!=='scope')){
    const max=key==='publicKeySpki'?512:key==='signature'?144:128
    if(typeof data[key]!=='string'||data[key].length<1||data[key].length>max)throw new Error('invalid-authority-request')
  }
  return {...data,scope:{...data.scope}}
}
function authToken(request){
  const header=request.rawRequest?.headers?.authorization
  if(typeof request.auth?.uid!=='string'||!request.auth.uid||
    typeof header!=='string'||header.length>8200||!/^Bearer [^\s]+$/.test(header))throw new Error('authority-denied')
  return header.slice(7)
}
const errorMap={
  'authority-denied':['permission-denied','authority-denied'],
  'authority-catalog-waiting':['failed-precondition','authority-catalog-waiting'],
  'authority-baseline-not-empty':['failed-precondition','authority-baseline-not-empty'],
  'authority-drain-pending':['failed-precondition','authority-drain-pending'],
  'authority-session-changed':['failed-precondition','authority-session-changed'],
  'invalid-authority-request':['invalid-argument','invalid-authority-request'],
}

/** Actual callable transport, deliberately NOT exported from deployed index.mjs.
 * This API permits empty first activation and ordered signed sale publication.
 * No deployed export or live client uses it yet. Only trusted config provides project/shop.
 */
export function primaryCheckoutCallableHandler(options,action){
  if(!Object.hasOwn(actions,action))throw new Error('invalid-authority-request')
  const step='primary_checkout_'+action.replace(/[A-Z]/g,letter=>'_'+letter.toLowerCase())
  return async request=>{
    try{
      const idToken=authToken(request),data=parse(action,request.data)
      const trustedOptions=typeof options==='function'?options():options
      const result=await actions[action].run({...trustedOptions,idToken,expectedAuthenticatedUid:request.auth.uid},data)
      logger.info('step='+step+' outcome=verified')
      return result
    }catch(error){
      const [code,reason]=errorMap[error?.message]??['internal','retry']
      logger.warn('step='+step+' outcome=failed reason='+reason)
      throw new HttpsError(code,reason)
    }
  }
}
export function makePrimaryCheckoutCallables(options,{serviceAccount}={}){
  return Object.fromEntries(Object.keys(actions).map(action=>[
    'primaryCheckout'+action[0].toUpperCase()+action.slice(1),
    onCall({region:'asia-south2',memory:'256MiB',timeoutSeconds:30,maxInstances:4,concurrency:4,...(serviceAccount?{serviceAccount}:{})},
      primaryCheckoutCallableHandler(options,action))
  ]))
}
