import { authorizeManagedPhoto,verifyManagedPhotoToken } from './managed-photo-auth.mjs'
import { accountDestination } from './managed-photo-registry.mjs'
import { makeManagedPhotoMoveJobs } from './managed-photo-move-jobs.mjs'
import { makeManagedPhotoCapacityOperations } from './managed-photo-capacity-registry.mjs'
import { publishManagedPhotoHead,readManagedPhotoHead,readManagedPhotoBlob,readManagedPhotoChanges } from './managed-photo-heads.mjs'
import { beginManagedPhotoEnrollment,finishManagedPhotoEnrollment,listManagedPhotoAccounts } from './managed-photo-enrollment.mjs'
import { exchangeManagedDriveCode,refreshManagedDriveToken } from './managed-photo-oauth.mjs'
import { makeManagedDriveAdapter,makeManagedDriveFolderBinder } from './managed-photo-drive.mjs'
import { validateManagedPhotoImage } from './managed-photo-image.mjs'

function deny(){throw new Error('denied')}
function changed(){throw new Error('session-changed')}
const token=value=>typeof value==='string'&&/^[A-Za-z0-9_-]{1,128}$/.test(value)

/** Internal server service composition. Configuration, secret store, fetch and
 * provider factory are trusted server dependencies, never callable data. The
 * default adapter is Drive. Synthetic provider factories are injected only by
 * tests, not an environment switch in a deployed endpoint.
 */
export function makeManagedPhotoService({db,auth,config,oauthConfig,secretStore,fetch,folderLabel,providerFactory,capacityPolicy}) {
  if(typeof fetch!=='function'||typeof secretStore?.store!=='function'||typeof secretStore?.read!=='function'||
      !config?.projectId||!config?.shopId||!oauthConfig?.clientId) throw new Error('session-changed')
  function context(idToken) {return {db,auth,config,idToken}}
  async function session(tx,ctx,scope,uid,productId,action) {
    return (await authorizeManagedPhoto(tx,db,config,{scope,uid,productId,action})).base
  }
  async function verifiedActor(ctx) {return verifyManagedPhotoToken(auth,config,ctx.idToken)}
  function enrollment(ctx) {
    const bound=(input)=>makeManagedDriveFolderBinder({scope:input.scope,accountKey:input.accountKey,
      subject:input.subject,folderLabel,fetch,credential:async()=>({subject:input.subject,accessToken:input.accessToken})})
    return {...ctx,serverClientId:oauthConfig.clientId,
      exchange:({code,expectedSubject})=>exchangeManagedDriveCode({config:oauthConfig,fetch,code,expectedSubject}),
      allocateFolderKey:input=>bound(input).allocateFolderKey(),
      bindFolder:input=>bound(input).bindFolder(input.folderKey,input.existing),
      storeSecret:input=>secretStore.store(input),
    }
  }

  /** Per request adapter and short-lived access token. Every credential request
   * rechecks current Firebase membership + exact configured account. A rotated
   * refresh token creates a new Secret Manager version; CAS account reference
   * before using it. No token in Firestore or response.
   */
  async function adapterFor(ctx,scope,uid,productId,action,accountKey,account) {
    const destination=accountDestination(account,scope,accountKey,account?.provider)
    if(providerFactory) {
      const provided=await providerFactory({scope,destination})
      if(provided?.provider!==destination.provider)deny()
      return provided
    }
    if(destination.provider!=='drive'||typeof account.subject!=='string'||!account.subject||
        typeof account.secretRef!=='string'||!account.secretRef) deny()
    let expectedRef=account.secretRef,cached=null
    async function current(tx) {
      const base=await session(tx,ctx,scope,uid,productId,action),ref=base.collection('managedPhotoAccounts').doc(accountKey)
      const data=(await tx.get(ref)).data()
      const actual=accountDestination(data,scope,accountKey,destination.provider)
      if(actual.folderKey!==destination.folderKey||data.subject!==account.subject||data.secretRef!==expectedRef)changed()
      return ref
    }
    async function recheck() {
      if(await verifiedActor(ctx)!==uid) deny()
      await db.runTransaction(current)
    }
    async function credential() {
      await recheck()
      if(cached&&cached.until>Date.now()+30000)return cached.value
      const previous=await secretStore.read({scope,accountKey,subject:account.subject,secretRef:expectedRef})
      await recheck()
      const grant=await refreshManagedDriveToken({config:oauthConfig,fetch,refreshToken:previous,expectedSubject:account.subject})
      await recheck()
      if(grant.refreshToken!==previous) {
        const nextRef=await secretStore.store({scope,accountKey,subject:account.subject,refreshToken:grant.refreshToken})
        if(typeof nextRef!=='string'||!nextRef)changed()
        if(await verifiedActor(ctx)!==uid)deny()
        await db.runTransaction(async tx=>{const ref=await current(tx);tx.update(ref,{secretRef:nextRef})})
        expectedRef=nextRef
      }
      await recheck()
      cached={until:Date.now()+grant.expiresIn*1000,value:{subject:grant.subject,accessToken:grant.accessToken}}
      return cached.value
    }
    return makeManagedDriveAdapter({scope,destination,subject:account.subject,credential,fetch})
  }
  async function upload(ctx,request) {
    const scope={...request.scope},uid=await verifiedActor(ctx),{productId}=request
    // Reject unauthenticated or unauthorized work before native image decode.
    await db.runTransaction(tx=>session(tx,ctx,scope,uid,productId,'write'))
    await validateManagedPhotoImage(request.reference,request.bytes)
    if(await verifiedActor(ctx)!==uid)deny()
    return capacity.upload(ctx,request,uid)
  }
  const capacity=makeManagedPhotoCapacityOperations({db,auth,config,adapterFor,capacityPolicy})
  const jobs=makeManagedPhotoMoveJobs({db,auth,config,capacity})
  async function relocate(ctx,request,kind) {
    const uid=await verifiedActor(ctx)
    return capacity[kind](ctx,request,uid)
  }
  async function readBlob(ctx,request) {
    const uid=await verifiedActor(ctx)
    return readManagedPhotoBlob({...ctx,resolveAdapter:(scope,key,account)=>
      adapterFor(ctx,scope,uid,request.productId,'read',key,account)},request)
  }
  return {
    mode:async(idToken,request)=>{
      const ctx=context(idToken),uid=await verifiedActor(ctx)
      const result=await db.runTransaction(tx=>authorizeManagedPhoto(tx,db,config,{scope:request.scope,uid,productId:null,action:'probe'}))
      return {mode:result.mode}
    },
    listAccounts:(idToken,request)=>listManagedPhotoAccounts(enrollment(context(idToken)),request),
    beginEnrollment:(idToken,request)=>beginManagedPhotoEnrollment(enrollment(context(idToken)),request),
    finishEnrollment:(idToken,request)=>finishManagedPhotoEnrollment(enrollment(context(idToken)),request),
    upload:(idToken,request)=>upload(context(idToken),request),
    move:(idToken,request)=>relocate(context(idToken),request,'move'),
    reconcile:(idToken,request)=>relocate(context(idToken),request,'reconcile'),
    reconcileBytes:(idToken,request)=>relocate(context(idToken),request,'reconcileBytes'),
    previewMove:(idToken,request)=>jobs.preview(context(idToken),request),
    confirmMove:(idToken,request)=>jobs.confirm(context(idToken),request),
    readMove:(idToken,request)=>jobs.read(context(idToken),request),
    runMove:(idToken,request)=>jobs.run(context(idToken),request),
    pauseMove:(idToken,request)=>jobs.pause(context(idToken),request),
    resumeMove:(idToken,request)=>jobs.resume(context(idToken),request),
    listAssets:(idToken,request)=>jobs.listAssets(context(idToken),request),
    listMoveJobs:(idToken,request)=>jobs.list(context(idToken),request),
    publish:(idToken,request)=>publishManagedPhotoHead(context(idToken),request),
    readHead:(idToken,request)=>readManagedPhotoHead(context(idToken),request),
    readChanges:(idToken,request)=>readManagedPhotoChanges(context(idToken),request),
    readBlob:(idToken,request)=>readBlob(context(idToken),request),
  }
}
