import assert from 'node:assert/strict'
import {test} from 'node:test'
import {randomUUID as id} from 'node:crypto'
import {db,fixture,until} from './helpers.mjs'
import {processRequest} from '../src/process-request.mjs'
export async function submit(f,r){await f.base.collection('requests').doc(r.operationId).create(r);return until(async()=>(await f.base.collection('results').doc(r.operationId).get()).data(),'schema request')}
const definition=(categoryId,extra={})=>({owner:{categoryId,productId:null},name:'Size',type:'SingleChoice',required:false,unit:'',retired:false,...extra})
test('a product cannot select a definition owned by another category, including history',async()=>{
 const f=await fixture(),a=id(),category=id();const run=r=>processRequest(db,f.shopId,r)
 await run(f.req(`categories-${category}`,{name:'Other'}))
 await run(f.req(`attributes-${a}`,definition(category,{type:'Text'})))
 const r=f.req(undefined,{categoryAttributes:{categoryId:f.categoryId,attributes:{[a]:{text:'wrong owner'}}}})
 assert.equal((await run(r)).code,'attribute-owner-mismatch')
 assert.equal((await f.base.collection('publicHeads').doc(r.changes[0].recordKey).get()).exists,false)
})
test('a new custom definition must use its owning products current category',async()=>{
 const f=await fixture(),p=id(),category=id(),a=id();const run=r=>processRequest(db,f.shopId,r)
 assert.equal((await run(f.req(`products-${p}`))).status,'applied')
 assert.equal((await run(f.req(`categories-${category}`,{name:'Unrelated'}))).status,'applied')
 const revision=(await f.base.collection('head').doc('public').get()).data().revision
 const r=f.req(`attributes-${a}`,definition(category,{owner:{categoryId:category,productId:p},type:'Text'}))
 assert.equal((await run(r)).code,'attribute-owner-mismatch')
 assert.equal((await f.base.collection('results').doc(r.operationId).get()).data().status,'rejected')
 assert.equal((await f.base.collection('publicHeads').doc(`attributes-${a}`).get()).exists,false)
 assert.equal((await f.base.collection('publicRecords').doc(`attributes-${a}`).get()).exists,false)
 assert.equal((await f.base.collection('head').doc('public').get()).data().revision,revision)
 const triggered={...r,operationId:id()}
 assert.equal((await submit(f,triggered)).code,'attribute-owner-mismatch')
 assert.equal((await f.base.collection('publicHeads').doc(`attributes-${a}`).get()).exists,false)
})
test('replacement custom definitions use the moved category while retained definitions keep their owner metadata',async()=>{
 const f=await fixture(),p=id(),a=id(),replacement=id(),category=id();const run=r=>processRequest(db,f.shopId,r)
 assert.equal((await run(f.req(`products-${p}`))).status,'applied')
 assert.equal((await run(f.req(`attributes-${a}`,definition(f.categoryId,{type:'Text',owner:{categoryId:f.categoryId,productId:p}})))).status,'applied')
 assert.equal((await run(f.req(`categories-${category}`,{name:'Moved'}))).status,'applied')
 const moved={categoryId:category,attributes:{[a]:{text:'retained'}},historicalAttributes:[]}
 assert.equal((await run(f.req(`products-${p}`,{categoryAttributes:moved},{kind:'edit',editedAtMillis:String(Date.now())}))).status,'applied')
 assert.equal((await run(f.req(`attributes-${a}`,{unit:'still editable'},{kind:'edit',editedAtMillis:String(Date.now())}))).status,'applied')
 assert.deepEqual((await f.base.collection('publicHeads').doc(`attributes-${a}`).get()).data().fields.owner,{categoryId:f.categoryId,productId:p})
 const wrong=f.req(`attributes-${replacement}`,definition(f.categoryId,{name:'Replacement',type:'Text',owner:{categoryId:f.categoryId,productId:p}}))
 assert.equal((await run(wrong)).code,'attribute-owner-mismatch')
 assert.equal((await f.base.collection('publicHeads').doc(`attributes-${replacement}`).get()).exists,false)
 const r=f.req(`products-${p}`,{categoryAttributes:{categoryId:category,attributes:{[replacement]:{text:'new value'}},historicalAttributes:[]}},{kind:'edit',editedAtMillis:String(Date.now())})
 r.changes.push({audience:'public',recordKey:`attributes-${replacement}`,fields:definition(category,{name:'Replacement',type:'Text',owner:{categoryId:category,productId:p}}),dependencies:[]})
 assert.equal((await submit(f,r)).status,'applied')
 assert.equal((await f.base.collection('publicHeads').doc(`attributes-${replacement}`).get()).data().fields.owner.categoryId,category)
 assert.deepEqual((await f.base.collection('publicHeads').doc(`products-${p}`).get()).data().fields.categoryAttributes,r.changes[0].fields.categoryAttributes)
})
test('choice IDs must belong to their selected definition',async()=>{
 const f=await fixture(),a=id(),b=id(),o=id();const run=r=>processRequest(db,f.shopId,r)
 await run(f.req(`attributes-${a}`,definition(f.categoryId)))
 await run(f.req(`attributes-${b}`,definition(f.categoryId,{name:'Other'})))
 await run(f.req(`options-${o}`,{definitionId:b,name:'Small',retired:false}))
 assert.equal((await run(f.req(undefined,{categoryAttributes:{categoryId:f.categoryId,attributes:{[a]:{choices:[o]}}}}))).code,'option-definition-mismatch')
})
test('a product cannot borrow another products custom field through active or historical values',async()=>{
 const f=await fixture(),a=id(),p=id();const run=r=>processRequest(db,f.shopId,r)
 await run(f.req(`products-${p}`))
 await run(f.req(`attributes-${a}`,definition(f.categoryId,{owner:{categoryId:f.categoryId,productId:p},type:'Text'})))
 for(const group of [{categoryId:f.categoryId,attributes:{[a]:{text:'borrowed'}}},{categoryId:f.categoryId,attributes:{},historicalAttributes:[{id:id(),definitionId:a,value:{text:'borrowed'}}]}])
 assert.equal((await run(f.req(undefined,{categoryAttributes:group}))).code,'attribute-owner-mismatch')
})
test('malformed accepted dependency rejects the entire graph safely',async()=>{
 const f=await fixture(),a=id();const run=r=>processRequest(db,f.shopId,r)
 await f.base.collection('publicHeads').doc(`attributes-${a}`).set({recordKey:`attributes-${a}`,fields:{name:'Broken'},deleted:false,dependencies:[],stamps:{}})
 const r=f.req(undefined,{categoryAttributes:{categoryId:f.categoryId,attributes:{[a]:{text:'value'}}}})
 assert.equal((await run(r)).code,'invalid-parent')
 assert.equal((await f.base.collection('head').doc('public').get()).exists,false)
})
test('transitive schema parents wait without publishing an orphan option',async()=>{
 const f=await fixture(),a=id(),o=id(),category=id();const run=r=>processRequest(db,f.shopId,r)
 await f.base.collection('publicHeads').doc(`attributes-${a}`).set({recordKey:`attributes-${a}`,fields:definition(category),deleted:false,dependencies:[`categories-${category}`],stamps:{}})
 const r=f.req(`options-${o}`,{definitionId:a,name:'Small',retired:false})
 assert.equal((await run(r)).status,'waiting-dependency')
 assert.equal((await f.base.collection('publicHeads').doc(`options-${o}`).get()).exists,false)
 await run(f.req(`categories-${category}`,{name:'Arrived'}))
 assert.equal((await run(r)).status,'applied')
})
test('schema ownership cannot be reassigned to another product or category',async()=>{
 const f=await fixture(),a=id(),p=id(),other=id();const run=r=>processRequest(db,f.shopId,r)
 await run(f.req(`products-${p}`));await run(f.req(`products-${other}`))
 await run(f.req(`attributes-${a}`,definition(f.categoryId,{owner:{categoryId:f.categoryId,productId:p},type:'Text'})))
 assert.equal((await run(f.req(`attributes-${a}`,{owner:{categoryId:f.categoryId,productId:other}},{kind:'edit',editedAtMillis:String(Date.now())}))).code,'immutable-attribute-owner')
 const category=id();await run(f.req(`categories-${category}`,{name:'Moved'}))
 await run(f.req(`products-${p}`,{categoryAttributes:{categoryId:category,attributes:{}}},{kind:'edit',editedAtMillis:String(Date.now())}))
 assert.equal((await run(f.req(`attributes-${a}`,{owner:{categoryId:category,productId:null},name:'Promoted'},{kind:'edit',editedAtMillis:String(Date.now())}))).status,'applied')
})
test('promotion must target the source products current category',async()=>{
 const f=await fixture(),a=id(),p=id(),category=id();const run=r=>processRequest(db,f.shopId,r)
 await run(f.req(`products-${p}`));await run(f.req(`categories-${category}`,{name:'Unrelated'}))
 await run(f.req(`attributes-${a}`,definition(f.categoryId,{owner:{categoryId:f.categoryId,productId:p}})))
 assert.equal((await run(f.req(`attributes-${a}`,{owner:{categoryId:category,productId:null}},{kind:'edit',editedAtMillis:String(Date.now())}))).code,'invalid-promotion')
})
test('schema hard deletion retains retired heads and only Admin explicit restore can reactivate',async()=>{
 const f=await fixture(),a=id();const run=r=>processRequest(db,f.shopId,r)
 await run(f.req(`attributes-${a}`,definition(f.categoryId,{type:'Text'})))
 assert.equal((await run(f.req(`attributes-${a}`,{},{kind:'delete',editedAtMillis:String(Date.now())}))).status,'applied')
 assert.equal((await f.base.collection('publicHeads').doc(`attributes-${a}`).get()).data().fields.retired,true)
 assert.equal((await run(f.req(`attributes-${a}`,{retired:false},{kind:'edit',editedAtMillis:String(Date.now())}))).code,'restore-required')
 await db.doc(`shops/${f.shopId}/members/editor`).set({active:true,role:'staff',permissions:['editProducts']})
 assert.equal((await run(f.req(`attributes-${a}`,{retired:false},{actorUid:'editor',kind:'restore',editedAtMillis:String(Date.now())}))).code,'restore-requires-admin')
 assert.equal((await run(f.req(`attributes-${a}`,{retired:false},{kind:'restore',editedAtMillis:String(Date.now())}))).status,'applied')
})
test('category changes must retain old category values as history without misclassifying product custom values',async()=>{
 const f=await fixture(),a=id(),custom=id(),p=id(),category=id();const run=r=>processRequest(db,f.shopId,r)
 await run(f.req(`attributes-${a}`,definition(f.categoryId,{type:'Text'})))
 await run(f.req(`products-${p}`,{categoryAttributes:{categoryId:f.categoryId,attributes:{[a]:{text:'old'}}}}))
 await run(f.req(`attributes-${custom}`,definition(f.categoryId,{name:'Custom',type:'Text',owner:{categoryId:f.categoryId,productId:p}})))
 await run(f.req(`categories-${category}`,{name:'New'}))
 const group={categoryId:category,attributes:{[custom]:{text:'still mine'}},historicalAttributes:[]}
 assert.equal((await run(f.req(`products-${p}`,{categoryAttributes:group},{kind:'edit',editedAtMillis:String(Date.now())}))).code,'missing-category-history')
 group.historicalAttributes.push({id:id(),definitionId:a,value:{text:'old'}})
 assert.equal((await run(f.req(`products-${p}`,{categoryAttributes:group},{kind:'edit',editedAtMillis:String(Date.now())}))).status,'applied')
})
test('whole-group LWW permits explicit history truncation and clearing but old groups cannot resurrect it',async()=>{
 const f=await fixture(),a=id(),b=id(),p=id(),category=id(),h1=id(),h2=id(),time=Date.now()-1000
 await submit(f,f.req(`attributes-${a}`,definition(f.categoryId,{name:'Historical A',type:'Text'})))
 await submit(f,f.req(`attributes-${b}`,definition(f.categoryId,{name:'Historical B',type:'Text'})))
 await submit(f,f.req(`categories-${category}`,{name:'History destination'}))
 await submit(f,f.req(`products-${p}`,{categoryAttributes:{categoryId:f.categoryId,attributes:{[a]:{text:'old A'},[b]:{text:'old B'}},historicalAttributes:[]}},{editedAtMillis:String(time)}))
 const history=[{id:h1,definitionId:a,value:{text:'old A'}},{id:h2,definitionId:b,value:{text:'old B'}}]
 const group={categoryId:category,attributes:{},historicalAttributes:history}
 assert.equal((await submit(f,f.req(`products-${p}`,{categoryAttributes:group},{kind:'edit',editedAtMillis:String(time+1)}))).status,'applied')
 const truncated={...group,historicalAttributes:[history[0]]}
 assert.equal((await submit(f,f.req(`products-${p}`,{categoryAttributes:truncated},{kind:'edit',editedAtMillis:String(time+2)}))).status,'applied')
 const head=()=>f.base.collection('publicHeads').doc(`products-${p}`).get().then(s=>s.data())
 assert.deepEqual((await head()).fields.categoryAttributes.historicalAttributes,[history[0]])
 assert.equal((await submit(f,f.req(`products-${p}`,{categoryAttributes:group},{kind:'edit',editedAtMillis:String(time+1)}))).status,'superseded')
 assert.deepEqual((await head()).fields.categoryAttributes.historicalAttributes,[history[0]])
 const cleared={...group,historicalAttributes:[]}
 assert.equal((await submit(f,f.req(`products-${p}`,{categoryAttributes:cleared},{kind:'edit',editedAtMillis:String(time+3)}))).status,'applied')
 assert.deepEqual((await head()).fields.categoryAttributes.historicalAttributes,[])
 assert.equal((await submit(f,f.req(`products-${p}`,{categoryAttributes:group},{kind:'edit',editedAtMillis:String(time+1)}))).status,'superseded')
 assert.deepEqual((await head()).fields.categoryAttributes.historicalAttributes,[])
})
test('new options require an active choice definition',async()=>{
 const f=await fixture(),a=id();const run=r=>processRequest(db,f.shopId,r)
 await run(f.req(`attributes-${a}`,definition(f.categoryId,{type:'Text'})))
 assert.equal((await run(f.req(`options-${id()}`,{definitionId:a,name:'Bad',retired:false}))).code,'invalid-option-parent')
})
test('custom name uniqueness is scoped to product identity not its old category',async()=>{
 const f=await fixture(),a=id(),p=id(),category=id();const run=r=>processRequest(db,f.shopId,r)
 await run(f.req(`products-${p}`));await run(f.req(`categories-${category}`,{name:'Moved'}))
 await run(f.req(`attributes-${a}`,definition(f.categoryId,{owner:{categoryId:f.categoryId,productId:p}})))
 await run(f.req(`products-${p}`,{categoryAttributes:{categoryId:category,attributes:{}}},{kind:'edit',editedAtMillis:String(Date.now())}))
 assert.equal((await run(f.req(`attributes-${id()}`,definition(category,{owner:{categoryId:category,productId:p}})))).code,'duplicate-normalized-name')
})
test('opening stock and product owned typed schema publish as one real-trigger graph',async()=>{
 const f=await fixture(),a=id(),o=id(),p=id(),r=f.req(`products-${p}`)
 r.kind='create-product';r.changes[0].fields.openingStock={quantity:'3',recordedAtMillis:'0'}
 r.changes[0].fields.categoryAttributes={categoryId:f.categoryId,attributes:{[a]:{choices:[o]}}}
 r.changes.push({audience:'public',recordKey:`attributes-${a}`,fields:definition(f.categoryId,{owner:{categoryId:f.categoryId,productId:p}}),dependencies:[]},{audience:'public',recordKey:`options-${o}`,fields:{definitionId:a,name:'Small',retired:false},dependencies:[]})
 assert.equal((await submit(f,r)).status,'applied')
 assert.equal((await db.doc(`shops/${f.shopId}/stockBalances/${p}`).get()).data().onHand,3)
 const commits=await f.base.collection('publicCommits').get()
 assert.equal(commits.size,1);assert.equal(commits.docs[0].data().chunks[0].changes.length,3)
})
test('inferred dependencies exceeding the decoder budget reject before any graph writes',async()=>{
 const f=await fixture(),fields={};for(let i=0;i<16;i++)fields[id()]={text:'value'}
 const r=f.req(undefined,{categoryAttributes:{categoryId:f.categoryId,attributes:fields,historicalAttributes:[]}})
 assert.equal((await processRequest(db,f.shopId,r)).code,'dependency-budget')
 assert.equal((await f.base.collection('head').doc('public').get()).exists,false)
})
test('opening stock command rejects unrelated schema records',async()=>{
 const f=await fixture(),a=id(),p=id(),category=id();const run=r=>processRequest(db,f.shopId,r)
 await run(f.req(`categories-${category}`,{name:'Unrelated'}))
 const r=f.req(`products-${p}`);r.kind='create-product';r.changes[0].fields.openingStock={quantity:'3',recordedAtMillis:'0'}
 r.changes.push({audience:'public',recordKey:`attributes-${a}`,fields:definition(category),dependencies:[]})
 await assert.rejects(()=>run(r),/invalid-create-product/)
 assert.equal((await db.doc(`shops/${f.shopId}/stockBalances/${p}`).get()).exists,false)
})
test('atomic typed attribute and option graph accepts Unicode and inferred dependencies',async()=>{
 const f=await fixture(), a=id(),o=id();const r=f.req(`attributes-${a}`,definition(f.categoryId,{name:'Straße'}))
 r.changes.push({audience:'public',recordKey:`options-${o}`,fields:{definitionId:a,name:'தமிழ்',retired:false},dependencies:[]})
 assert.equal((await submit(f,r)).status,'applied')
 const h=(await f.base.collection('publicHeads').doc(`attributes-${a}`).get()).data()
 assert.deepEqual(h.dependencies,[`categories-${f.categoryId}`])
 assert.deepEqual((await f.base.collection('publicHeads').doc(`options-${o}`).get()).data().dependencies,[`attributes-${a}`])
})
test('product coherent typed history preserves exact decimal and rejects erasing history by omission',async()=>{
 const f=await fixture(), a=id(),p=id(),h=id()
 assert.equal((await submit(f,f.req(`attributes-${a}`,definition(f.categoryId,{type:'Decimal'})))).status,'applied')
 const group={categoryId:f.categoryId,attributes:{[a]:{decimal:'-0001.2300'}},historicalAttributes:[{id:h,definitionId:a,value:{decimal:'+123456789012345678.123456789012'}}]}
 assert.equal((await submit(f,f.req(`products-${p}`,{categoryAttributes:group}))).status,'applied')
 assert.deepEqual((await f.base.collection('publicHeads').doc(`products-${p}`).get()).data().fields.categoryAttributes,group)
 const r=f.req(`products-${p}`,{categoryAttributes:{categoryId:f.categoryId,attributes:{}}},{kind:'edit',editedAtMillis:String(Date.now())})
 assert.equal((await submit(f,r)).code,'missing-history')
})
test('typed graph rejects wrong definition type before publishing product',async()=>{
 const f=await fixture(),a=id();const run=r=>processRequest(db,f.shopId,r)
 assert.equal((await run(f.req(`attributes-${a}`,definition(f.categoryId,{type:'Text'})))).status,'applied')
 const r=f.req(undefined,{categoryAttributes:{categoryId:f.categoryId,attributes:{[a]:{decimal:'1'}},historicalAttributes:[]}})
 assert.equal((await run(r)).code,'attribute-value-type')
 assert.equal((await f.base.collection('publicHeads').doc(r.changes[0].recordKey).get()).exists,false)
})
test('schema identity type and option parent are immutable',async()=>{
 const f=await fixture(),a=id(),b=id(),o=id();const run=r=>processRequest(db,f.shopId,r)
 await run(f.req(`attributes-${a}`,definition(f.categoryId)))
 await run(f.req(`attributes-${b}`,definition(f.categoryId,{name:'Other'})))
 await run(f.req(`options-${o}`,{definitionId:a,name:'Small',retired:false}))
 assert.equal((await run(f.req(`attributes-${a}`,{type:'Text'},{kind:'edit',editedAtMillis:String(Date.now())}))).code,'immutable-attribute-type')
 assert.equal((await run(f.req(`options-${o}`,{definitionId:b},{kind:'edit',editedAtMillis:String(Date.now())}))).code,'immutable-option-definition')
})
test('normalized names are unique per schema owner including retired identities',async()=>{
 const f=await fixture(),a=id(),b=id(),o=id();const run=r=>processRequest(db,f.shopId,r)
 assert.equal((await run(f.req(`attributes-${a}`,definition(f.categoryId,{name:'Straße',retired:true})))).status,'applied')
 assert.equal((await run(f.req(`attributes-${b}`,definition(f.categoryId,{name:'ＳＴＲＡＳＳＥ'})))).code,'duplicate-normalized-name')
 const choice=id();await run(f.req(`attributes-${choice}`,definition(f.categoryId,{name:'Choices'})))
 await run(f.req(`options-${o}`,{definitionId:choice,name:'Σς',retired:true}))
 assert.equal((await run(f.req(`options-${id()}`,{definitionId:choice,name:'σσ',retired:false}))).code,'duplicate-normalized-name')
 assert.equal((await run(f.req(`attributes-${a}`,{name:'Renamed'},{kind:'edit',editedAtMillis:String(Date.now())}))).status,'applied')
 assert.equal((await run(f.req(`attributes-${b}`,definition(f.categoryId,{name:'strasse'})))).status,'applied')
})
test('retired selections retain prior values but cannot be selected on a new product',async()=>{
 const f=await fixture(),a=id(),o=id();const run=r=>processRequest(db,f.shopId,r)
 await run(f.req(`attributes-${a}`,definition(f.categoryId)))
 await run(f.req(`options-${o}`,{definitionId:a,name:'Small',retired:false}))
 const group={categoryId:f.categoryId,attributes:{[a]:{choices:[o]}},historicalAttributes:[]}
 const product=f.req(undefined,{categoryAttributes:group});await run(product)
 await run(f.req(`options-${o}`,{retired:true},{kind:'edit',editedAtMillis:String(Date.now())}))
 assert.equal((await run(f.req(undefined,{categoryAttributes:group}))).code,'retired-selection')
 assert.equal((await run(f.req(product.changes[0].recordKey,{categoryAttributes:group},{kind:'edit',editedAtMillis:String(Date.now())}))).status,'applied')
})
test('tombstoned category permits retained product edits but forbids new product and schema dependencies',async()=>{
 const f=await fixture();const run=r=>processRequest(db,f.shopId,r)
 const product=f.req();assert.equal((await run(product)).status,'applied')
 // The seed head needs its editable projection; absence intentionally waits for console evidence.
 await f.base.collection('publicRecords').doc(`categories-${f.categoryId}`).set({name:'Synthetic category'})
 assert.equal((await run(f.req(`categories-${f.categoryId}`,{},{kind:'delete',editedAtMillis:String(Date.now())}))).status,'applied')
 assert.equal((await run(f.req())).code,'deleted-parent')
 assert.equal((await run(f.req(`attributes-${id()}`,definition(f.categoryId)))).code,'deleted-parent')
 assert.equal((await run(f.req(product.changes[0].recordKey,{title:'Retained'},{kind:'edit',editedAtMillis:String(Date.now())}))).status,'applied')
 assert.equal((await db.doc(`shops/${f.shopId}/sync/live`).get()).data().checkoutFence,undefined)
})
