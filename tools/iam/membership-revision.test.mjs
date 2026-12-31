import test from 'node:test'
import assert from 'node:assert/strict'
import { classifyMembershipRevision, planMembershipRevision, initializeMembershipRevision } from '../../functions/src/membership-revision.mjs'

const staff={role:'staff',active:true,permissions:['readSales','checkout'],displayName:'Synthetic'}
const owner={role:'owner',active:false,permissions:[],phone:'synthetic'}
const expectedOptions={protocol:1,rulesCutoverVerified:true}
const stamp={seconds:100,nanoseconds:42}
function fixture(data=staff){
  const docs=new Map([['shops/shop/members/member',{data:structuredClone(data),stamp}]])
  const writes=[]
  const snapshot=(ref)=>({id:ref.path.split('/').at(-1),ref,exists:docs.has(ref.path),
    updateTime:docs.get(ref.path)?.stamp,data:()=>structuredClone(docs.get(ref.path)?.data)})
  const shop={path:'shops/shop',collection:name=>({doc:id=>({path:`shops/shop/${name}/${id}`})})}
  const ref=shop.collection('members').doc('member')
  const tx={getAll:async(...refs)=>refs.map(snapshot),update:(target,patch)=>{
    writes.push(['update',target.path,structuredClone(patch)])
    docs.set(target.path,{data:{...docs.get(target.path).data,...patch},stamp:{seconds:101,nanoseconds:1}})
  },create:(target,data)=>{assert(!docs.has(target.path)); writes.push(['create',target.path]);docs.set(target.path,{data:structuredClone(data),stamp})}}
  return {docs,writes,shop,ref,snapshot,tx,plan:()=>planMembershipRevision(snapshot(ref))}
}

test('dry-run classifies exact legacy grants without normalizing or exposing profile fields',()=>{
  for(const value of [staff,owner])assert.equal(classifyMembershipRevision(value),'INITIALIZE')
  assert.equal(classifyMembershipRevision({...staff,grantRevision:2}),'CURRENT')
  assert.equal(classifyMembershipRevision({role:'admin',active:true,permissions:[]}),'PROTECTED_ADMIN')
  assert.equal(classifyMembershipRevision({role:'pendingApproval',active:false,permissions:[]}), 'PENDING')
  for(const value of [null,{}, {...staff,permissions:['checkout','checkout']},{...staff,permissions:['future']},
    {...staff,role:'future'},{...staff,active:'true'},{...staff,grantRevision:null},{...staff,grantRevision:0},
    {...staff,grantRevision:Number.MAX_SAFE_INTEGER},{role:'pendingApproval',active:true,permissions:[]},
    {role:'pendingApproval',active:false,permissions:['checkout']},{role:'pendingApproval',active:false,permissions:[],grantRevision:1}])
    assert.equal(classifyMembershipRevision(value),'BLOCKED')
  const f=fixture();const plan=f.plan()
  assert.deepEqual(plan.before,{role:staff.role,active:staff.active,permissions:staff.permissions})
  assert.equal(JSON.stringify(plan).includes('Synthetic'),false)
  assert.deepEqual(plan.readVersion,stamp)
  assert.equal(f.writes.length,0)
  assert.throws(()=>fixture({...staff,grantRevision:1}).plan(),/not-initializable/)
})

test('explicit reviewed CAS initializes only revision and audit; exact replay never reapplies',async()=>{
  const f=fixture();const plan=f.plan()
  const result=await initializeMembershipRevision(f.tx,f.shop,plan,expectedOptions)
  assert.deepEqual(result,{grantRevision:1,replayed:false})
  assert.deepEqual(f.docs.get(f.ref.path).data,{...staff,grantRevision:1})
  assert.deepEqual(f.writes[0],['update',f.ref.path,{grantRevision:1}])
  const audit=f.docs.get('shops/shop/memberGrantRevisionInitializations/member').data
  assert.equal(audit.planDigest.length,64);assert.equal(audit.grantRevision,1)
  assert.deepEqual(await initializeMembershipRevision(f.tx,f.shop,plan,expectedOptions),{grantRevision:1,replayed:true})
  assert.equal(f.writes.length,2)
})

test('gate absent, wrong shop, changed snapshot, malformed or tampered plan all fail before writes',async()=>{
  for(const options of [undefined,{}, {protocol:1}, {protocol:1,rulesCutoverVerified:false},{protocol:2,rulesCutoverVerified:true}]){
    const f=fixture();await assert.rejects(initializeMembershipRevision(f.tx,f.shop,f.plan(),options),/transition-denied/);assert.equal(f.writes.length,0)
  }
  for(const modify of [p=>({...p,memberPath:'shops/other/members/member'}),p=>({...p,readVersion:{seconds:1,nanoseconds:0}}),p=>({...p,before:{...p.before,active:false}}),p=>({...p,grantRevision:2})]){
    const f=fixture();await assert.rejects(initializeMembershipRevision(f.tx,f.shop,modify(f.plan()),expectedOptions));assert.equal(f.writes.length,0)
  }
  const f=fixture();const plan=f.plan();f.docs.set(f.ref.path,{data:{...staff,displayName:'Changed'},stamp:{seconds:102,nanoseconds:1}})
  await assert.rejects(initializeMembershipRevision(f.tx,f.shop,plan,expectedOptions),/stale-review/)
  assert.equal(f.writes.length,0)
})
