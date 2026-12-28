import test from 'node:test'
import assert from 'node:assert/strict'
import {mkdtemp,writeFile,rm,readFile} from 'node:fs/promises'
import {tmpdir} from 'node:os'
import {join} from 'node:path'
import {inspectPortableBusinessSubset} from '../src/portable-backup-subset.mjs'
import contract from '../src/portable-backup-room-contract.json' with {type:'json'}
import {fixture,datasetId,captureId,productId,templateId,ref,ref2} from './portable-subset-fixture.mjs'
async function inspect(bytes){const directory=await mkdtemp(join(tmpdir(),'portable-subset-test-')),file=join(directory,'subset.zip');try{await writeFile(file,bytes,{mode:0o600});return await inspectPortableBusinessSubset(file)}finally{await rm(directory,{recursive:true,force:true})}}
test('actual ZIP/CSV wire derives ordered product and template refs from independent trusted tables',async()=>{
  const result=await inspect(fixture());assert.deepEqual(result,{datasetId,capture:{captureId,revision:'5',capturedAt:'123',archiveVersion:3,roomVersion:1,roomIdentity:contract.roomIdentity},photoSets:[{kind:'product',id:productId,references:[ref,ref2]},{kind:'template',id:templateId,references:[ref]}]})
})
test('rejects missing, extra and inconsistent manifest dependencies even with internally hashed CSV',async()=>{
  for(const alteration of [m=>m.dependencies.pop(),m=>m.dependencies.push({sha256:'c'.repeat(64),size:10}),m=>m.dependencies[0].size++])await assert.rejects(inspect(fixture(undefined,alteration)),/backup-dependency-mismatch|invalid-portable-backup/)
  await assert.rejects(inspect(fixture(rows=>{rows.product_photos[1].position='4'})),/invalid-portable-backup|backup-dependency-mismatch/)
  await assert.rejects(inspect(fixture(rows=>{rows.product_templates[0].catalog='{"version":1,"photo":false}'})),/invalid-portable-backup/)
})
test('rejects malformed schema, duplicate files, blob entries, complete archives and corrupt hashes',async()=>{
  for(const alteration of [m=>m.complete=true,m=>m.roomVersion=2,m=>m.files[0].sha256='f'.repeat(64),(m,e)=>e.push(e[0]),(m,e)=>e.push(['blobs/'+ref.sha256,Buffer.from('bad')]),(m,e)=>e.push(['../evil',Buffer.from('bad')])])await assert.rejects(inspect(fixture(undefined,alteration)),/invalid-portable-backup/)
})
test('trusted room contract stays aligned with checked-in Room database schema',async()=>{
  const room=JSON.parse(await readFile(new URL('../../app/schemas/com.nadim.bikepart.shop.ShopDatabase/1.json',import.meta.url),'utf8')).database
  assert.equal(room.identityHash,contract.roomIdentity);assert.equal(room.version,contract.roomVersion)
  for(const t of contract.tables){const e=room.entities.find(e=>e.tableName===t.name);assert.deepEqual(t.columns,e.fields.map(f=>({name:f.columnName,type:f.affinity,notNull:Number(f.notNull??false),primaryKey:e.primaryKey.columnNames.indexOf(f.columnName)+1})))}
})
