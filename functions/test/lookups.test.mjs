import assert from 'node:assert/strict'
import {test} from 'node:test'
import {randomUUID as id} from 'node:crypto'
import {validateHead, validateFields, dependencies, validateRequest} from '../src/validate.mjs'

import {memoryStore} from './memory-store.mjs'
import {processRequest,processAuthorizedPrimaryCatalog} from '../src/process-request.mjs'
function fixture() {
 const db=memoryStore(),shopId=`unit-${id()}`,epoch=id(),datasetId=id(),base=`shops/${shopId}/liveGenerations/${epoch}`
 db.rows.set(`shops/${shopId}/sync/live`,{state:'active',schemaVersion:2,minimumClientProtocol:2,epoch,datasetId})
 db.rows.set(`shops/${shopId}/members/admin`,{active:true,role:'admin',permissions:[]})
 let time=1000
 const req=(key,fields,kind='create')=>({schemaVersion:2,epoch,datasetId,operationId:id(),actorUid:'admin',deviceId:'unit',kind,editedAtMillis:String(time++),counter:'0',changes:[{audience:'public',recordKey:key,fields,dependencies:[]}]})
 // Catalog semantics are exercised inside the trusted transaction composition;
 // actual signed publication and stock effects are covered by authority tests.
 const run=r=>r.changes.some(c=>c.recordKey.startsWith('products-')&&(['create','create-product','delete','restore'].includes(r.kind)||Object.hasOwn(c.fields,'archived')))
   ? db.runTransaction(tx=>processAuthorizedPrimaryCatalog(tx,db,shopId,r))
   : processRequest(db,shopId,r), head=key=>db.rows.get(`${base}/publicHeads/${key}`)
 return {db,shopId,base,req,run,head}
}
const make=id(),model=id(),location=id()
test('lookup normalized names reserve global makes and locations and per-make models across retirement and rename',async()=>{
 const f=fixture(),m=id(),other=id(),a=id(),b=id(),l=id()
 assert.equal((await f.run(f.req(`makes-${m}`,{name:'Straße',retired:false}))).status,'applied')
 assert.equal((await f.run(f.req(`makes-${other}`,{name:'STRASSE',retired:false}))).code,'duplicate-normalized-name')
 assert.equal((await f.run(f.req(`makes-${other}`,{name:'Other',retired:false}))).status,'applied')
 assert.equal((await f.run(f.req(`models-${a}`,{makeId:m,name:' CB ',retired:false}))).status,'applied')
 assert.equal((await f.run(f.req(`models-${b}`,{makeId:m,name:'ＣＢ',retired:false}))).code,'duplicate-normalized-name')
 assert.equal((await f.run(f.req(`models-${b}`,{makeId:other,name:'CB',retired:false}))).status,'applied')
 await f.run(f.req(`makes-${m}`,{retired:true},'edit'))
 assert.equal((await f.run(f.req(`makes-${id()}`,{name:'strasse',retired:false}))).code,'duplicate-normalized-name')
 await f.run(f.req(`locations-${l}`,{name:' Shelf A ',retired:false}))
 assert.equal((await f.run(f.req(`locations-${id()}`,{name:'ＳＨＥＬＦ A',retired:false}))).code,'duplicate-normalized-name')
 await f.run(f.req(`locations-${l}`,{name:'Shelf B'},'edit'))
 assert.equal((await f.run(f.req(`locations-${id()}`,{name:'Shelf A',retired:false}))).status,'applied')
})
test('model make identity cannot change even in an older patch',async()=>{
 const f=fixture(),m=id(),other=id(),a=id()
 for(const [key,name] of [[m,'One'],[other,'Two']])await f.run(f.req(`makes-${key}`,{name,retired:false}))
 await f.run(f.req(`models-${a}`,{makeId:m,name:'CB',retired:false}))
 const r=f.req(`models-${a}`,{makeId:other},'edit');r.editedAtMillis='1'
 assert.equal((await f.run(r)).code,'immutable-model-make')
 assert.equal(f.head(`models-${a}`).fields.makeId,m)
})
for(const type of ['makes','models','locations'])test(`${type} hard delete retains retired identity and children and requires explicit restore`,async()=>{
 const f=fixture(),m=id(),a=id(),l=id()
 await f.run(f.req(`makes-${m}`,{name:'Honda',retired:false}))
 await f.run(f.req(`models-${a}`,{makeId:m,name:'CB',retired:false}))
 await f.run(f.req(`locations-${l}`,{name:'Shelf',retired:false}))
 const key=`${type}-${type==='makes'?m:type==='models'?a:l}`
 const child=structuredClone(f.head(`models-${a}`))
 assert.equal((await f.run(f.req(key,{},'delete'))).status,'applied')
 assert.equal(f.head(key).deleted,true)
 assert.equal(f.head(key).fields.retired,true)
 if(type==='makes')assert.deepEqual(f.head(`models-${a}`),child)
 assert.equal((await f.run(f.req(key,{retired:false},'edit'))).code,'restore-required')
 assert.equal((await f.run(f.req(key,{retired:false},'restore'))).status,'applied')
 assert.equal(f.head(key).deleted,false)
 assert.equal(f.head(key).fields.retired,false)
})
const productFields=(p,c,extra={})=>({title:'Pads',description:'',sku:`BP-${p.toUpperCase()}`,priceRupees:'1',threshold:null,archived:false,categoryAttributes:{categoryId:c,attributes:{}},...extra})
for(const type of ['makes','models','locations'])test(`retired ${type} block new selections but retain accepted product references until explicit clear`,async()=>{
 const f=fixture(),m=id(),a=id(),l=id(),c=id(),p=id(),q=id()
 await f.run(f.req(`categories-${c}`,{name:'Parts'}))
 await f.run(f.req(`makes-${m}`,{name:'Honda',retired:false}))
 await f.run(f.req(`models-${a}`,{makeId:m,name:'CB',retired:false}))
 await f.run(f.req(`locations-${l}`,{name:'Shelf',retired:false}))
 assert.equal((await f.run(f.req(`products-${p}`,productFields(p,c,{fitments:[a],locations:[l]})))).status,'applied')
 const key=`${type}-${type==='makes'?m:type==='models'?a:l}`
 await f.run(f.req(key,{retired:true},'edit'))
 assert.equal((await f.run(f.req(`products-${q}`,productFields(q,c,{fitments:[a],locations:[l]})))).code,'retired-selection')
 assert.equal((await f.run(f.req(`products-${p}`,{title:'Retained'},'edit'))).status,'applied')
 assert.equal((await f.run(f.req(`products-${p}`,{fitments:[],locations:[]},'edit'))).status,'applied')
 assert.equal((await f.run(f.req(`products-${p}`,{fitments:[a],locations:[l]},'edit'))).code,'retired-selection')
 if(type==='makes')assert.equal((await f.run(f.req(`models-${id()}`,{makeId:m,name:'New',retired:false}))).code,'retired-selection')
})
test('create-product admits only relevant lookup graph with opening stock and complete optional sets',async()=>{
 const f=fixture(),p=id(),c=id(),m=id(),a=id(),l=id()
 const r=f.req(`products-${p}`,{...productFields(p,c,{fitments:[a],locations:[l]}),openingStock:{quantity:'3',recordedAtMillis:'0'}},'create-product')
 for(const [recordKey,fields] of [[`categories-${c}`,{name:'Parts'}],[`makes-${m}`,{name:'Honda',retired:false}],[`models-${a}`,{makeId:m,name:'CB',retired:false}],[`locations-${l}`,{name:'Shelf',retired:false}]])r.changes.push({audience:'public',recordKey,fields,dependencies:[]})
 assert.doesNotThrow(()=>validateRequest(r))
 assert.equal((await f.run(r)).status,'applied')
 assert.deepEqual(f.head(`products-${p}`).fields.fitments,[a])
 assert.equal(f.db.rows.has(`shops/${f.shopId}/stockBalances/${p}`),false,'only the signed publisher writes stock, not catalog composition')
 for(const extra of [{recordKey:`makes-${id()}`,fields:{name:'Unrelated',retired:false}},{recordKey:`models-${id()}`,fields:{makeId:m,name:'Other',retired:false}},{recordKey:`locations-${id()}`,fields:{name:'Other',retired:false}}])assert.throws(()=>validateRequest({...r,changes:[...r.changes,{...extra,audience:'public',dependencies:[]}]}),/invalid-create-product/)
})
test('complete sets have independent LWW stamps, exact clears, omitted-field retention and retry identity',async()=>{
 const f=fixture(),c=id(),m=id(),a=id(),b=id(),l=id(),p=id()
 for(const [key,fields] of [[`categories-${c}`,{name:'Parts'}],[`makes-${m}`,{name:'Honda',retired:false}],[`models-${a}`,{makeId:m,name:'CB',retired:false}],[`models-${b}`,{makeId:m,name:'CR',retired:false}],[`locations-${l}`,{name:'Shelf',retired:false}]])assert.equal((await f.run(f.req(key,fields))).status,'applied')
 assert.equal((await f.run(f.req(`products-${p}`,productFields(p,c)))).status,'applied')
 assert.equal(Object.hasOwn(f.head(`products-${p}`).fields,'fitments'),false,'old products need not carry sets')
 const older=f.req(`products-${p}`,{fitments:[a],locations:[l]},'edit')
 const newer=f.req(`products-${p}`,{fitments:[b]},'edit')
 await f.run(newer);await f.run(older)
 assert.deepEqual(f.head(`products-${p}`).fields.fitments,[b])
 assert.deepEqual(f.head(`products-${p}`).fields.locations,[l])
 assert.equal(f.head(`products-${p}`).stamps.fitments.operationId,newer.operationId)
 assert.equal(f.head(`products-${p}`).stamps.locations.operationId,older.operationId)
 const clear=f.req(`products-${p}`,{fitments:[]},'edit'),result=await f.run(clear)
 assert.deepEqual(f.head(`products-${p}`).fields.fitments,[])
 assert.deepEqual(f.head(`products-${p}`).fields.locations,[l])
 const before=structuredClone([...f.db.rows]);assert.deepEqual(await f.run(clear),result);assert.deepEqual([...f.db.rows],before)
 await f.run({...older,operationId:id()})
 assert.deepEqual(f.head(`products-${p}`).fields.fitments,[])
})
test('reverse lookup dependencies wait before writes and resume model then product without stock effects',async()=>{
 const f=fixture(),c=id(),m=id(),a=id(),l=id(),p=id()
 await f.run(f.req(`categories-${c}`,{name:'Parts'}))
 const product=f.req(`products-${p}`,productFields(p,c,{fitments:[a],locations:[l]}))
 assert.equal((await f.run(product)).status,'waiting-dependency');assert.equal(f.head(`products-${p}`),undefined)
 const model=f.req(`models-${a}`,{makeId:m,name:'CB',retired:false})
 assert.equal((await f.run(model)).status,'waiting-dependency');assert.equal(f.head(`models-${a}`),undefined)
 await f.run(f.req(`makes-${m}`,{name:'Honda',retired:false}));assert.equal((await f.run(model)).status,'applied')
 await f.run(f.req(`locations-${l}`,{name:'Shelf',retired:false}));assert.equal((await f.run(product)).status,'applied')
 assert.deepEqual(f.head(`products-${p}`).dependencies,[`categories-${c}`,`models-${a}`,`locations-${l}`].sort())
 assert.equal([...f.db.rows.keys()].some(k=>k.includes('/stock')),false)
})
for(const type of ['makes','models','locations'])test(`deleted ${type} retain existing product sets without permitting new references`,async()=>{
 const f=fixture(),c=id(),m=id(),a=id(),l=id(),p=id(),q=id()
 for(const [key,fields] of [[`categories-${c}`,{name:'Parts'}],[`makes-${m}`,{name:'Honda',retired:false}],[`models-${a}`,{makeId:m,name:'CB',retired:false}],[`locations-${l}`,{name:'Shelf',retired:false}]])await f.run(f.req(key,fields))
 await f.run(f.req(`products-${p}`,productFields(p,c,{fitments:[a],locations:[l]})))
 await f.run(f.req(`${type}-${type==='makes'?m:type==='models'?a:l}`,{},'delete'))
 assert.equal((await f.run(f.req(`products-${p}`,{title:'History retained'},'edit'))).status,'applied')
 assert.deepEqual(f.head(`products-${p}`).fields.fitments,[a]);assert.deepEqual(f.head(`products-${p}`).fields.locations,[l])
 assert.equal((await f.run(f.req(`products-${q}`,productFields(q,c,{fitments:[a],locations:[l]})))).status,'rejected')
})
test('sets preserve dependency budget and immutable stock and private-field boundaries',async()=>{
 const f=fixture(),c=id(),p=id()
 const r=f.req(`products-${p}`,productFields(p,c,{fitments:Array.from({length:16},()=>id()).sort()}))
 assert.equal((await f.run(r)).code,'dependency-budget');assert.equal(f.head(`products-${p}`),undefined)
 for(const field of ['onHand','buyingPrice','openingStock'])assert.throws(()=>validateFields(`products-${p}`,'public',{[field]:'1'}),/invalid-shape/)
})
test('product complete fitment and location sets are optional canonical bounded independent groups',()=>{
 const key=`products-${id()}`, models=[id(),id()].sort(), locations=[id(),id()].sort()
 assert.doesNotThrow(()=>validateFields(key,'public',{fitments:models,locations}))
 assert.doesNotThrow(()=>validateFields(key,'public',{fitments:[],locations:[]}))
 assert.deepEqual(dependencies({recordKey:key,fields:{fitments:models,locations},dependencies:[]}),[...models.map(x=>`models-${x}`),...locations.map(x=>`locations-${x}`)].sort())
 for(const field of ['fitments','locations'])for(const value of [null,{},['bad'],[models[0],models[0]],[...models].reverse(),Array.from({length:101},()=>id()).sort()])assert.throws(()=>validateFields(key,'public',{[field]:value}),/invalid-reference-set/)
})
test('embedded template choice options are not external dependencies',()=>{
 const category=id(),model=id(),definition=id(),option=id(),valueOption=id()
 const fields={catalog:{version:1,title:'Template',category,description:'',models:[model],history:[{id:id(),definition,value:{text:'old'}}],fields:[{
  id:definition,name:'Finish',type:'SingleChoice',required:false,unit:'',options:[{id:option,name:'Red'}]
 }],values:{[definition]:{choices:[valueOption]}}}}
 assert.deepEqual(dependencies({recordKey:`templates-${id()}`,fields,dependencies:[]}),[
  `attributes-${definition}`,`categories-${category}`,`models-${model}`
 ].sort())
})
test('lookup heads accept stable makes models and locations and infer the make dependency',()=>{
 assert.doesNotThrow(()=>validateHead(`makes-${make}`,'public',{name:'Honda',retired:false}))
 assert.doesNotThrow(()=>validateHead(`models-${model}`,'public',{makeId:make,name:'CB',retired:false}))
 assert.doesNotThrow(()=>validateHead(`locations-${location}`,'public',{name:'Shelf A',retired:false}))
 assert.deepEqual(dependencies({recordKey:`models-${model}`,fields:{makeId:make},dependencies:[]}),[`makes-${make}`])
 for(const [key,fields] of [[`makes-${make}`,{name:'  ',retired:false}],[`models-${model}`,{makeId:'bad',name:'CB',retired:false}],[`locations-${location}`,{name:'Shelf A'}]])assert.throws(()=>validateHead(key,'public',fields))
 assert.throws(()=>validateHead(`makes-${make}`,'private',{name:'Honda',retired:false}),/wrong-audience/)
})
