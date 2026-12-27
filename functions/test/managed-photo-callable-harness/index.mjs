// Local-only test entry point; root firebase.json excludes functions/test from
// deploy. Fails closed outside exact isolated emulator project and local hosts.
import { initializeApp } from 'firebase-admin/app'
import { getAuth } from 'firebase-admin/auth'
import { getFirestore } from 'firebase-admin/firestore'
import { makeManagedPhotoService } from '../../src/managed-photo-service.mjs'
import { makeManagedPhotoCallables } from '../../src/managed-photo-callable.mjs'
import { digest } from '../../src/commit.mjs'
const projectId='demo-bikepart-permissions',shopId='managed-photo-callable-shop'
if(process.env.FUNCTIONS_EMULATOR!=='true'||process.env.GCLOUD_PROJECT!==projectId||
    !/^(127\.0\.0\.1|localhost):\d+$/.test(process.env.FIRESTORE_EMULATOR_HOST??'')||
    !/^(127\.0\.0\.1|localhost):\d+$/.test(process.env.FIREBASE_AUTH_EMULATOR_HOST??''))throw new Error('local emulator required')
const app=initializeApp({projectId}),db=getFirestore(app),auth=getAuth(app)
const service=makeManagedPhotoService({db,auth,config:{projectId,shopId},oauthConfig:{clientId:'synthetic'},folderLabel:'BikePart Staging managed product photos',
  fetch:async()=>{throw new Error('no external network')},secretStore:{read:async()=>{throw new Error('no secrets')},store:async()=>{throw new Error('no secrets')}},
  providerFactory:async({scope,destination})=>{
    if(destination.provider!=='fake'||scope.projectId!==projectId||scope.shopId!==shopId)throw new Error('denied')
    const key=location=>digest([scope,location])
    const ref=location=>db.doc('shops/'+shopId+'/liveGenerations/'+scope.epoch+'/managedPhotoTestObjects/'+key(location))
    return {provider:'fake',async quota(){return {limitBytes:'15000000000',usageBytes:'0'}},async putIfAbsent(scopeAgain,target,reference,operationId,bytes){
      if(digest(scopeAgain)!==digest(scope)||digest(target)!==digest(destination))throw new Error('denied')
      const location={...destination,objectKey:operationId}
      await ref(location).create({bytes:bytes.toString('base64')}).catch(e=>{if(e.code!==6)throw e})
      return location
    },async read(scopeAgain,location,maxBytes){
      if(digest(scopeAgain)!==digest(scope)||location.provider!==destination.provider||
          location.accountKey!==destination.accountKey||location.folderKey!==destination.folderKey)throw new Error('denied')
      const value=(await ref(location).get()).data()
      if(typeof value?.bytes!=='string'||value.bytes.length>4*Math.ceil(maxBytes/3))throw new Error('verification-failed')
      return Buffer.from(value.bytes,'base64')
    }}
  },
})
const callables=makeManagedPhotoCallables(service)
export const managedPhotoMode=callables.managedPhotoMode
export const managedPhotoUpload=callables.managedPhotoUpload
export const managedPhotoPublish=callables.managedPhotoPublish
export const managedPhotoReadHead=callables.managedPhotoReadHead
export const managedPhotoReadChanges=callables.managedPhotoReadChanges
export const managedPhotoReadBlob=callables.managedPhotoReadBlob

export const managedPhotoPreviewMove=callables.managedPhotoPreviewMove
export const managedPhotoConfirmMove=callables.managedPhotoConfirmMove
export const managedPhotoReadMove=callables.managedPhotoReadMove
export const managedPhotoRunMove=callables.managedPhotoRunMove
export const managedPhotoPauseMove=callables.managedPhotoPauseMove
export const managedPhotoResumeMove=callables.managedPhotoResumeMove
export const managedPhotoListMoveJobs=callables.managedPhotoListMoveJobs
export const managedPhotoListAssets=callables.managedPhotoListAssets
export const managedPhotoReconcileBytes=callables.managedPhotoReconcileBytes
