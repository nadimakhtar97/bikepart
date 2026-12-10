// Unit transaction adapter only: runs the real processor, validators and commit
// builder. No Firestore concurrency/rules/trigger claims; emulator tests own those.
import assert from 'node:assert/strict'
export function memoryStore() {
 const rows=new Map()
 const doc=path=>({path,collection:name=>({doc:key=>doc(`${path}/${name}/${key}`)})})
 const snapshot=ref=>({ref,exists:rows.has(ref.path),data:()=>structuredClone(rows.get(ref.path))})
 return {doc,rows,async runTransaction(action) {
  const writes=[]
  const read=ref=>{assert.equal(writes.length,0,'all reads must precede writes');return snapshot(ref)}
  const result=await action({get:async ref=>read(ref),getAll:async(...refs)=>refs.map(read),
   set:(ref,data)=>writes.push(()=>rows.set(ref.path,structuredClone(data))),
   create:(ref,data)=>writes.push(()=>{assert.equal(rows.has(ref.path),false);rows.set(ref.path,structuredClone(data))}),
   update:(ref,data)=>writes.push(()=>{assert.ok(rows.has(ref.path));rows.set(ref.path,{...rows.get(ref.path),...structuredClone(data)})}),
   delete:ref=>writes.push(()=>rows.delete(ref.path))})
  for(const write of writes)write()
  return result
 }}
}
