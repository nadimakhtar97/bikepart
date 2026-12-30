import { compareStamp } from './lww.mjs'
import { validateRequest, validateHead, dependencies, canWrite, fail, Rejection, recordType, categoryNameKey, CART_FIELDS, CART_IDENTITY_FIELDS, CART_GROUP_FIELDS, cartGroups } from './validate.mjs'
import { digest, canonical, canMirror, buildCommit, snapshotIdentity } from './commit.mjs'
export async function processRequest(db, shopId, request, options = {}) {
  // No activation is performed here. Only an explicitly provisioned active marker admits work.
  validateRequest(request, options.receivedAt ?? Date.now())
  return db.runTransaction(tx=>processCatalogTransaction(tx,db,shopId,request,options,false))
}

/** Internal-only composition point. The signed primary service has already
 * authenticated the exact catalog request and locked the authority sequence
 * in THIS transaction. It alone writes the primary stock/receipt/sequence.
 * Do not pass client data as this option to the ordinary request processor. */
export async function processAuthorizedPrimaryCatalog(tx,db,shopId,request,privateOpeningCost){
  validateRequest(request)
  if(privateOpeningCost!==undefined){
    if(request.kind!=='create-product')fail('invalid-primary-opening-cost')
    const product=request.changes.find(c=>recordType(c.recordKey)==='products')
    validateHead('productCosts-'+product.recordKey.slice('products-'.length),'private',{buyingPrice:privateOpeningCost})
  }
  return processCatalogTransaction(tx,db,shopId,request,{privateOpeningCost},true)
}

/** Internal-only composition for the exact signed Admin arrival cost. The
 * authority publisher derives this one-field private edit from the original
 * requester; the primary executor never receives or supplies the amount. */
export async function processAuthorizedPrimaryArrivalCost(tx,db,shopId,request){
  validateRequest(request)
  const c=request.changes[0]
  if(request.kind!=='edit'||request.changes.length!==1||c.audience!=='private'||recordType(c.recordKey)!=='productCosts'||
    Object.keys(c.fields).length!==1||!Object.hasOwn(c.fields,'buyingPrice')||
    c.dependencies.length!==1||c.dependencies[0]!==`products-${c.recordKey.slice('productCosts-'.length)}`)fail('invalid-primary-arrival-cost')
  return processCatalogTransaction(tx,db,shopId,request,{},'arrival-cost')
}

async function processCatalogTransaction(tx,db,shopId,request,options,primary) {
  const base=db.doc(`shops/${shopId}/liveGenerations/${request.epoch}`)
  const resultRef=base.collection('results').doc(request.operationId), bodyDigest=digest(request)
    const [marker,member,result]=await tx.getAll(db.doc(`shops/${shopId}/sync/live`),db.doc(`shops/${shopId}/members/${request.actorUid}`),resultRef)
    // An ordinary metadata write may not steal a reserved stock request ID.
    // Do not write a result on its behalf: the signed movement owns that ID.
    if(!primary&&!result.exists&&(await tx.get(db.doc(`shops/${shopId}/primaryStockRequests/${request.operationId}`))).exists)
      return {status:'rejected',code:'primary-stock-request-reserved'}
    if (result.exists && result.data().requestDigest !== bodyDigest) return {status:'rejected',code:'identity-reuse'}
    if (result.exists && !['waiting-dependency','waiting-console-deletion'].includes(result.data().status)) return result.data()
    const outcome=(status,code,extra={})=>({operationId:request.operationId,actorUid:request.actorUid,requestDigest:bodyDigest,status,...(code?{code}:{}),...extra})
    const reject=code=>{const value=outcome('rejected',code);tx.set(resultRef,value);return value}
    const active=marker.data()
    if (!active || active.state!=='active' || active.schemaVersion!==2 || active.minimumClientProtocol!==2 || active.epoch!==request.epoch || active.datasetId!==request.datasetId) return reject('inactive-protocol')
    if (!options.source && request.changes.some(c=>!canWrite(member.data(),c.audience))) return reject('permission-denied')
    if(options.privateOpeningCost!==undefined&&(!primary||member.data()?.role!=='admin'))return reject('permission-denied')
    if (request.kind==='restore' && !options.source && member.data()?.role!=='admin') return reject('restore-requires-admin')
    // One photo authority per generation. The new server-owned marker is absent
    // on existing datasets; only an explicitly active marker fences new legacy
    // photo mutations, including console edits. Prior terminal results stay immutable.
    if (request.changes.some(c=>recordType(c.recordKey)==='productPhotos')) {
      const [photoProtocol,photoCursor]=await tx.getAll(base.collection('managedPhotoProtocol').doc('current'),
        base.collection('managedPhotoCursor').doc('current'))
      if (photoProtocol.data()?.state==='active' || photoCursor.exists) return reject('managed-photo-active')
    }
    // The future server-owned authority record freezes old product stock and
    // lifecycle writers even in the preparing or retired state. Existing terminal
    // results above remain replayable without effects. Pure metadata can continue.
    const stockAffecting=request.changes.some(c=>recordType(c.recordKey)==='products' &&
      (['create','create-product','delete','restore'].includes(request.kind) || Object.hasOwn(c.fields,'archived')))
    if(stockAffecting && !primary && (await tx.get(db.doc(`shops/${shopId}/checkoutAuthority/current`))).exists)
      return reject('primary-authority-required')
    if(primary===true && !stockAffecting)return reject('primary-catalog-operation-required')
    if(primary==='arrival-cost' && stockAffecting)return reject('primary-cost-operation-required')
    // Once checkout is requested or committed, an older shared cart edit
    // must not reopen or change that exact immutable checkout snapshot.
    const cartChanges=request.changes.filter(c=>recordType(c.recordKey)==='carts')
    if(cartChanges.length && (await tx.get(db.doc(`shops/${shopId}/checkoutAuthority/current`))).exists){
      for(const c of cartChanges){
        const cartId=c.recordKey.slice('carts-'.length)
        const [terminal,pointer]=await tx.getAll(db.doc(`shops/${shopId}/primaryCartTerminals/${cartId}`),
          db.doc(`shops/${shopId}/primaryCheckoutCartRequests/${cartId}`))
        if(terminal.exists)return reject('cart-terminal')
        if(pointer.exists){
          const {requestId}=pointer.data()
          if(typeof requestId!=='string')return reject('cart-checkout-pending')
          const checkout=(await tx.get(db.doc(`shops/${shopId}/primaryCheckoutRequests/${requestId}`))).data()
          if(!checkout||['pending','claimed','confirmed'].includes(checkout.state))return reject('cart-checkout-pending')
        }
      }
    }
    const openingChange=request.kind==='create-product' ? request.changes.find(c=>recordType(c.recordKey)==='products') : null
    const opening=openingChange ? {productId:openingChange.recordKey.slice('products-'.length),...openingChange.fields.openingStock} : null
    const changes=request.changes.map(c=> {
      if(c!==openingChange)return c
      const {openingStock,...fields}=c.fields
      return {...c,fields}
    })
    // Internal signed opening composition only. Admin private evidence is
    // derived by the authority publisher from the original immutable request.
    if(options.privateOpeningCost!==undefined){
      if(!primary||!opening)return reject('invalid-primary-opening-cost')
      const dependency=[`products-${opening.productId}`]
      changes.push({audience:'private',recordKey:`productCosts-${opening.productId}`,
        fields:{buyingPrice:options.privateOpeningCost},dependencies:dependency})
      if(BigInt(opening.quantity)>0n)changes.push({audience:'private',recordKey:`openingCosts-${opening.productId}`,
        fields:{openingOperationId:request.operationId,buyingPrice:options.privateOpeningCost},dependencies:dependency})
    }
    changes.sort((a,b)=>a.recordKey < b.recordKey ? -1:1)
    const headRefs=changes.map(c=>base.collection(`${c.audience}Heads`).doc(c.recordKey))
    const recordRefs=changes.map(c=>base.collection(`${c.audience}Records`).doc(c.recordKey))
    const headSnaps=await tx.getAll(...headRefs), recordSnaps=await tx.getAll(...recordRefs)
    if(opening) {
      const existingStock=await tx.getAll(db.doc(`shops/${shopId}/stockBalances/${opening.productId}`),db.doc(`shops/${shopId}/stockOperations/${request.operationId}`))
      if(existingStock.some(s=>s.exists))return reject('stock-identity-exists')
    }
    const stamp={editedAtMillis:request.editedAtMillis,counter:request.counter,actorId:request.actorUid,operationId:request.operationId}
    const planned=[], superseded=[]
    try {
      for (let i=0;i<changes.length;i++) {
        const c=changes[i], prior=headSnaps[i].data(), recordKind=recordType(c.recordKey)
        if(recordKind==='openingCosts') {
          // Historical opening cost is one-time evidence submitted by the Admin
          // who created this exact opening. Console edits cannot manufacture it.
          if(options.source)fail('opening-cost-console-denied')
          if(prior) {
            if(prior.deleted || canonical(prior.fields)!==canonical(c.fields))fail('immutable-opening-cost')
            // A later exact repeat is a no-op; do not assign new stamps or revisions.
            planned.push({c,prior,next:prior,changed:false,snapshot:recordSnaps[i],ref:headRefs[i]})
            for(const field of Object.keys(c.fields))superseded.push(`${c.recordKey}:${field}`)
            continue
          }
          const productId=c.recordKey.slice('openingCosts-'.length)
          if(primary&&opening&&options.privateOpeningCost!==undefined){
            // The same transaction will create the signed opening evidence;
            // never allow this path for ordinary client/console requests.
            if(productId!==opening.productId||c.fields.openingOperationId!==request.operationId||
              c.fields.buyingPrice!==options.privateOpeningCost||BigInt(opening.quantity)<=0n)fail('invalid-opening-cost-evidence')
          }else{
            const evidence=(await tx.get(db.doc(`shops/${shopId}/stockOperations/${c.fields.openingOperationId}`))).data()
            let original
            try { original=JSON.parse(evidence?.payloadJson??'null') } catch { fail('invalid-opening-cost-evidence') }
            if(!evidence || evidence.operationId!==c.fields.openingOperationId || evidence.actorUid!==request.actorUid ||
               evidence.datasetId!==request.datasetId || evidence.productId!==productId || evidence.kind!=='opening' ||
               evidence.outcome!=='confirmed' || original?.kind!=='opening' || typeof original.quantity!=='string' ||
               !/^[1-9][0-9]*$/.test(original.quantity))fail('invalid-opening-cost-evidence')
          }
        }
        if(recordKind==='carts') {
          const groups=cartGroups(c)
          if(prior) {
            for(const field of CART_IDENTITY_FIELDS) if(Object.hasOwn(c.fields,field) && canonical(c.fields[field])!==canonical(prior.fields[field])) fail('immutable-cart-identity')
            if(prior.deleted && (request.kind==='create'||request.kind==='edit')) fail('cart-terminal')
          }
          if(request.kind!=='delete' && c.fields.terminal===true) fail('cart-terminal')
          if(groups && groups.has('terminal') && request.kind!=='delete') fail('invalid-cart-group')
          if(groups && request.kind==='delete' && !groups.has('terminal')) fail('invalid-cart-group')
        }
        if(prior && recordType(c.recordKey)==='attributes' && c.fields.type!==undefined && c.fields.type!==prior.fields.type)fail('immutable-attribute-type')
        if(prior && recordType(c.recordKey)==='attributes' && c.fields.owner && canonical(c.fields.owner)!==canonical(prior.fields.owner) && !(prior.fields.owner.productId!==null && c.fields.owner.productId===null))fail('immutable-attribute-owner')
        if(prior && recordType(c.recordKey)==='options' && c.fields.definitionId!==undefined && c.fields.definitionId!==prior.fields.definitionId)fail('immutable-option-definition')
        if(prior && recordType(c.recordKey)==='models' && c.fields.makeId!==undefined && c.fields.makeId!==prior.fields.makeId)fail('immutable-model-make')
        if (opening && c.recordKey===openingChange.recordKey && prior) fail('product-identity-exists')
        if (request.kind==='edit' && recordType(c.recordKey)==='products') {
          // Edit is not enrollment or restoration, even with a complete payload.
          if (!prior) fail('missing-existing-product')
          if (prior.deleted) fail('product-deleted')
        }
        if(Object.hasOwn(c.fields,'sku') && c.fields.sku!==`BP-${c.recordKey.slice('products-'.length).toUpperCase()}`) fail('immutable-sku')
        if (!options.source && prior && !prior.deleted && !recordSnaps[i].exists) {
          // Absence is not occurrence-time evidence, even for unmirrored/seed heads.
          // Retain the request until a preserved console event establishes deletion.
          const value=outcome('waiting-console-deletion','pending-console-delete',{reconciliationStatus:'awaiting-console-event-evidence'});tx.set(resultRef,value);return value
        }
        if(c.fields.categoryAttributes && prior?.fields.categoryAttributes?.historicalAttributes?.length && !Object.hasOwn(c.fields.categoryAttributes,'historicalAttributes'))fail('missing-history')
        const next=prior ? structuredClone(prior) : {recordKey:c.recordKey,fields:{},stamps:{},deleted:false,dependencies:[]}
        let changed=false
        const schema=['attributes','options','makes','models','locations'].includes(recordType(c.recordKey))
        if(schema && prior && (prior.deleted || prior.fields.retired) && c.fields.retired===false && request.kind!=='restore')fail('restore-required')
        let patch
        if(recordKind==='carts') {
          const groups=cartGroups(c)
          const allowed=groups===null ? new Set(CART_FIELDS) : new Set([...groups].flatMap(group=>CART_GROUP_FIELDS[group]))
          patch={}
          for(const field of CART_FIELDS) if(allowed.has(field) && Object.hasOwn(c.fields,field)) patch[field]=c.fields[field]
          if(request.kind==='delete'){patch.terminal=true;patch.$deleted=true}
        } else {
          patch={...c.fields,...(request.kind==='delete'?{$deleted:true,...(schema && prior && Object.keys(prior.fields).length?{retired:true}:{})}:request.kind==='restore'?{$deleted:false}:{})}
        }
        for (const [field,value] of Object.entries(patch)) {
          const currentStamp=next.stamps[field], order=currentStamp ? compareStamp(stamp,currentStamp) : 1
          const old=field==='$deleted'? next.deleted:next.fields[field]
          if (order===0 && canonical(old)!==canonical(value)) fail('identity-reuse')
          if (order<=0) {superseded.push(`${c.recordKey}:${field}`);continue}
          if (field==='$deleted') next.deleted=value; else next.fields[field]=value
          next.stamps[field]=stamp;changed=true
        }
        // A delete of an unseen identity is retained without inventing required business values.
        if (!next.deleted || Object.keys(next.fields).length) validateHead(c.recordKey,c.audience,next.fields)
        next.dependencies=dependencies(c,next.fields)
        if(next.dependencies.length>16)fail('dependency-budget')
        planned.push({c,prior,next,changed,snapshot:recordSnaps[i],ref:headRefs[i]})
      }
    } catch (e) { if(e instanceof Rejection || e instanceof TypeError || e instanceof RangeError) return reject(e.code??e.message);throw e }
    const promotions=planned.filter(p=>p.prior?.fields.owner?.productId && p.next.fields.owner?.productId===null)
    const categoryMoves=planned.filter(p=>p.prior?.fields.categoryAttributes && p.next.fields.categoryAttributes?.categoryId!==p.prior.fields.categoryAttributes.categoryId)
    const depKeys=[...new Set([...planned.flatMap(p=>p.next.dependencies),...promotions.map(p=>`products-${p.prior.fields.owner.productId}`),...categoryMoves.flatMap(p=>dependencies({recordKey:p.c.recordKey,dependencies:[]},p.prior.fields))])].sort()
    const depSnaps=depKeys.length ? await tx.getAll(...depKeys.map(key=>base.collection('publicHeads').doc(key))) : []
    const local=new Map(planned.map(p=>[p.c.recordKey,p.next]))
    const missing=depKeys.filter((key,i)=>!local.has(key) && !depSnaps[i].exists)
    if (missing.length) {const value=outcome('waiting-dependency','missing-dependency',{dependencies:missing});tx.set(resultRef,value);return value}
    const graph=new Map(depKeys.map((key,i)=>[key,depSnaps[i].data()]))
    for(const [key,head] of local)graph.set(key,head)
    // Resolve the complete inferred graph, including schema owner/option parents.
    // All reads and deferrable failures precede business writes.
    for(let depth=0;;depth++) {
      let keys
      try {keys=[...new Set([...graph].flatMap(([recordKey,head])=>dependencies({recordKey,dependencies:[]},head.fields)))].filter(key=>!graph.has(key)).sort()}
      catch(e) {if(e instanceof Rejection || e instanceof TypeError || e instanceof RangeError)return reject('invalid-parent');throw e}
      if(!keys.length)break
      if(depth>=16 || graph.size+keys.length>1000)return reject('dependency-graph-budget')
      const snaps=await tx.getAll(...keys.map(key=>base.collection('publicHeads').doc(key)))
      const absent=keys.filter((key,i)=>!snaps[i].exists)
      if(absent.length){const value=outcome('waiting-dependency','missing-dependency',{dependencies:absent});tx.set(resultRef,value);return value}
      for(let i=0;i<keys.length;i++)graph.set(keys[i],snaps[i].data())
    }
    try {
      for(const [key,head] of graph) {
        if(local.has(key) || head.deleted && Object.keys(head.fields??{}).length===0)continue
        try {validateHead(key,'public',head.fields)} catch(e) {if(e instanceof Rejection || e instanceof TypeError || e instanceof RangeError)fail('invalid-parent');throw e}
      }
      for(const p of categoryMoves) {
        for(const [id,value] of Object.entries(p.prior.fields.categoryAttributes.attributes)) {
          const owner=graph.get(`attributes-${id}`).fields.owner
          if(owner.productId===null && !(p.next.fields.categoryAttributes.historicalAttributes??[]).some(h=>h.definitionId===id && canonical(h.value)===canonical(value)))fail('missing-category-history')
        }
      }
      for(const p of promotions) {
        const product=graph.get(`products-${p.prior.fields.owner.productId}`)
        if(p.prior.deleted || p.prior.fields.retired || product.deleted || product.fields.categoryAttributes.categoryId!==p.next.fields.owner.categoryId)fail('invalid-promotion')
      }
      for(const p of planned) {
        for(const key of p.next.dependencies)if(graph.get(key)?.deleted && !(p.prior?.dependencies??[]).includes(key))fail('deleted-parent')
        // Category metadata is fixed at custom-definition creation, not on later product moves.
        if(recordType(p.c.recordKey)==='attributes' && !p.prior && p.next.fields.owner?.productId) {
          const product=graph.get(`products-${p.next.fields.owner.productId}`)
          if(product.fields.categoryAttributes.categoryId!==p.next.fields.owner.categoryId)fail('attribute-owner-mismatch')
        }
        if(recordType(p.c.recordKey)==='options' && p.next.fields.definitionId) {
          const def=graph.get(`attributes-${p.next.fields.definitionId}`)
          if(!['SingleChoice','MultipleChoice'].includes(def.fields.type) || !p.prior && (def.deleted || def.fields.retired))fail('invalid-option-parent')
        }
        // Retirement is selection admission, not FK destruction. A retained model
        // remains usable as a reference even after its make retires.
        const unavailable=head=>head?.deleted || head?.fields.retired
        if(recordType(p.c.recordKey)==='models' && p.next.fields.makeId && !p.prior && unavailable(graph.get(`makes-${p.next.fields.makeId}`)))fail('retired-selection')
        if(recordType(p.c.recordKey)==='products') {
          for(const modelId of p.next.fields.fitments??[]) {
            const model=graph.get(`models-${modelId}`),make=graph.get(`makes-${model?.fields.makeId}`)
            if((unavailable(model)||unavailable(make)) && !(p.prior?.fields.fitments??[]).includes(modelId))fail('retired-selection')
          }
          for(const locationId of p.next.fields.locations??[])if(unavailable(graph.get(`locations-${locationId}`)) && !(p.prior?.fields.locations??[]).includes(locationId))fail('retired-selection')
        }
        const group=p.next.fields.categoryAttributes
        if(!group)continue
        for(const [id,v] of [...Object.entries(group.attributes),...(group.historicalAttributes??[]).map(h=>[h.definitionId,h.value])]) {
          const head=graph.get(`attributes-${id}`),def=head.fields
          const retained=[...Object.entries(p.prior?.fields.categoryAttributes?.attributes??{}),...(p.prior?.fields.categoryAttributes?.historicalAttributes??[]).map(h=>[h.definitionId,h.value])].filter(([key])=>key===id).map(([,value])=>value)
          const historical=(group.historicalAttributes??[]).some(h=>h.definitionId===id && h.value===v)
          if(def.owner.productId!==null ? `products-${def.owner.productId}`!==p.c.recordKey : def.owner.categoryId!==group.categoryId && !(historical && retained.some(old=>canonical(old)===canonical(v))))fail('attribute-owner-mismatch')
          if((head.deleted||def.retired) && !retained.some(old=>canonical(old)===canonical(v)))fail('retired-selection')
          for(const option of v.choices??[]) {
            const h=graph.get(`options-${option}`)
            if(h.fields.definitionId!==id)fail('option-definition-mismatch')
            if((h.deleted||h.fields.retired) && !retained.some(old=>(old.choices??[]).includes(option)))fail('retired-selection')
          }
          const expected=def.type==='Text'?'text':def.type==='Decimal'?'decimal':'choices'
          if(!Object.hasOwn(v,expected) || def.type==='SingleChoice' && v.choices.length>1)fail('attribute-value-type')
        }
      }
    }catch(e){if(e instanceof Rejection)return reject(e.code);throw e}
    // References to tombstoned parents remain valid for retained history.
    const namePlans=planned.filter(p=>['categories','attributes','options','makes','models','locations'].includes(recordType(p.c.recordKey)) && p.next.fields.name)
    const claimRef=(key,fields)=> {
      const type=recordType(key),name=categoryNameKey(fields.name)
      const namespace=type==='attributes' ? (fields.owner.productId?`product:${fields.owner.productId}`:`category:${fields.owner.categoryId}`) : type==='models' ? fields.makeId : fields.definitionId
      return base.collection('uniqueNames').doc(digest(['categories','makes','locations'].includes(type)?[type,name]:[type,namespace,name]))
    }
    let claims, oldClaims
    try {
      claims=namePlans.map(p=>claimRef(p.c.recordKey,p.next.fields))
      oldClaims=namePlans.map(p=>p.prior?.fields.name ? claimRef(p.c.recordKey,p.prior.fields) : null)
    } catch(e) {if(e instanceof Rejection)return reject(e.code);throw e}
    const claimSnaps=claims.length?await tx.getAll(...claims):[]
    const releases=oldClaims.flatMap((ref,i)=>ref && ref.path!==claims[i].path ? [{ref,recordKey:namePlans[i].c.recordKey}] : [])
    const releaseSnaps=releases.length?await tx.getAll(...releases.map(p=>p.ref)):[]
    if (new Set(claims.map(ref=>ref.path)).size!==claims.length || claimSnaps.some((s,i)=>s.exists && s.data().recordKey!==namePlans[i].c.recordKey)) return reject('duplicate-normalized-name')
    const audiences=[...new Set(planned.filter(p=>p.changed).map(p=>p.c.audience))].sort()
    const cursorRefs=audiences.map(a=>base.collection('head').doc(a)), cursors=cursorRefs.length?await tx.getAll(...cursorRefs):[]
    const commits=[]
    try {
      for (let i=0;i<audiences.length;i++) {
        const audience=audiences[i], revision=(cursors[i].data()?.revision??0)+1
        commits.push(buildCommit(request,audience,revision,planned.filter(p=>p.changed&&p.c.audience===audience).map(p=>p.next)))
      }
    } catch(e) {return reject(e.message)}
    // Shop-wide lifecycle revision, not money. Only accepted live -> deleted
    // product transitions invalidate online preparations, once per atomic request.
    // Check before any business writes so overflow cannot publish an unfenced head.
    const invalidatesCheckout=planned.some(p=>recordType(p.c.recordKey)==='products' && p.prior?.deleted===false && p.next.deleted===true)
    const checkoutFence=Object.hasOwn(active,'checkoutFence') ? active.checkoutFence : 0
    if(invalidatesCheckout && !primary && (!Number.isSafeInteger(checkoutFence) || checkoutFence<0 || checkoutFence===Number.MAX_SAFE_INTEGER)) return reject('checkout-fence-overflow')
    const value=outcome(commits.length?'applied':'superseded',null,{superseded,revisions:Object.fromEntries(commits.map(c=>[c.audience,c.revision]))})
    if(invalidatesCheckout && !primary)tx.update(marker.ref,{checkoutFence:checkoutFence+1})
    if(opening && !primary) {
      const quantity=BigInt(opening.quantity)
      tx.create(db.doc(`shops/${shopId}/stockBalances/${opening.productId}`),{datasetId:request.datasetId,onHand:quantity,revision:0,operationId:request.operationId,allocationDesignationId:'',allocatedQuantity:0n})
      tx.create(db.doc(`shops/${shopId}/stockOperations/${request.operationId}`),{
        actorUid:request.actorUid,datasetId:request.datasetId,productId:opening.productId,kind:'opening',
        payloadJson:canonical({kind:'opening',quantity:opening.quantity,recordedAtMillis:opening.recordedAtMillis}),
        operationId:request.operationId,quantity,expectedBefore:0,beforeBalance:0,correctionKind:'',reason:'',saleId:'',designationId:'',
        outcome:'confirmed',conflict:'',resultBalance:quantity,resultRevision:0
      })
    }
    // Release only a claim still owned by this identity, in the head/result transaction.
    for (let i=0;i<releases.length;i++) if(releaseSnaps[i].data()?.recordKey===releases[i].recordKey) tx.delete(releases[i].ref)
    for (let i=0;i<namePlans.length;i++) tx.set(claims[i],{recordKey:namePlans[i].c.recordKey})
    for (const p of planned) {
      if (!p.changed) continue
      if (canMirror(p.snapshot,p.prior,options.source)) {
        if (p.next.deleted) {
          if(p.snapshot.exists) {
            tx.set(base.collection('mirrorDeletes').doc(digest([p.snapshot.ref.path,snapshotIdentity(p.snapshot)])),{digest:digest(p.snapshot.data())})
            tx.delete(p.snapshot.ref)
          }
          p.next.mirror=null
        }
        else {
          const mirror={token:digest([request.operationId,p.c.recordKey,digest(p.next.fields)]),digest:digest(p.next.fields)}
          p.next.mirror=mirror;tx.set(p.snapshot.ref,{...p.next.fields,_mirror:mirror})
          tx.set(base.collection('mirrorTokens').doc(mirror.token),{digest:mirror.digest,recordKey:p.c.recordKey,audience:p.c.audience})
        }
      }
      tx.set(p.ref,p.next)
    }
    for (const commit of commits) {
      tx.create(base.collection(`${commit.audience}Commits`).doc(String(commit.revision).padStart(16,'0')),commit)
      tx.set(base.collection('head').doc(commit.audience),{revision:commit.revision,operationId:request.operationId})
    }
    tx.set(resultRef,value)
    return value
}
export async function retryWaiting(db,shopId,epoch,limit=50) {
  const base=db.doc(`shops/${shopId}/liveGenerations/${epoch}`)
  const results=await base.collection('results').where('status','in',['waiting-dependency','waiting-console-deletion']).limit(limit).get()
  for (const snapshot of results.docs) {
    const request=await base.collection('requests').doc(snapshot.id).get()
    if (request.exists) await processRequest(db,shopId,request.data())
  }
}
