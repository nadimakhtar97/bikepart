// Unit transaction adapter only: runs the real processor, validators and commit
// builder. No Firestore concurrency/rules/trigger claims; emulator tests own those.
import assert from 'node:assert/strict'
export function memoryStore() {
 const rows=new Map()
 const collection=path=>({doc:key=>doc(`${path}/${key}`),
  limit:size=>({query:true,path,size}),
  where:(field,op,values)=>{assert.equal(op,'in');assert.ok(Array.isArray(values)&&values.length);return {limit:size=>({query:true,path,size,filter:{field,values}})}},
  orderBy:field=>{assert.equal(field,'__name__');return {limit:size=>({query:true,path,size}),startAfter:after=>({limit:size=>({query:true,path,size,after}),endBefore:end=>({limit:size=>({query:true,path,size,after,end})})}),startAt:start=>({endBefore:end=>({limit:size=>({query:true,path,size,start,end})})})}}})
 const doc=path=>({path,collection:name=>collection(`${path}/${name}`)})
 const snapshot=ref=>({ref,exists:rows.has(ref.path),data:()=>structuredClone(rows.get(ref.path))})
 return {doc,rows,async runTransaction(action) {
  const writes=[]
  const read=ref=>{assert.equal(writes.length,0,'all reads must precede writes');if(ref.query){
    const keys=[...rows.keys()].filter(key=>key.startsWith(ref.path+'/') && !key.slice(ref.path.length+1).includes('/'))
      .filter(key=>ref.start===undefined || key.slice(ref.path.length+1)>=ref.start)
      .filter(key=>ref.end===undefined || key.slice(ref.path.length+1)<ref.end)
      .filter(key=>ref.after===undefined || key.slice(ref.path.length+1)>ref.after)
      .filter(key=>!ref.filter || ref.filter.values.includes(rows.get(key)?.[ref.filter.field]))
      .sort().slice(0,ref.size)
    return {empty:keys.length===0,docs:keys.map(key=>snapshot(doc(key)))}
   }return snapshot(ref)}
  const result=await action({get:async ref=>read(ref),getAll:async(...refs)=>refs.map(read),
   set:(ref,data)=>writes.push(()=>rows.set(ref.path,structuredClone(data))),
   create:(ref,data)=>writes.push(()=>{assert.equal(rows.has(ref.path),false);rows.set(ref.path,structuredClone(data))}),
   update:(ref,data)=>writes.push(()=>{assert.ok(rows.has(ref.path));rows.set(ref.path,{...rows.get(ref.path),...structuredClone(data)})}),
   delete:ref=>writes.push(()=>rows.delete(ref.path))})
  for(const write of writes)write()
  return result
 }}
}
