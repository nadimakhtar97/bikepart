import {createHash} from 'node:crypto'
import {crc32,deflateRawSync} from 'node:zlib'
import contract from '../src/portable-backup-room-contract.json' with {type:'json'}
const datasetId='11111111-1111-4111-8111-111111111111',captureId='22222222-2222-4222-8222-222222222222',productId='33333333-3333-4333-8333-333333333333',templateId='44444444-4444-4444-8444-444444444444'
const ref={sha256:'a'.repeat(64),sizeBytes:500},ref2={sha256:'b'.repeat(64),sizeBytes:700}
const DEFAULTS={datasetId,captureId,productId,templateId,ref,ref2}
export {datasetId,captureId,productId,templateId,ref,ref2}
const hash=b=>createHash('sha256').update(b).digest('hex')
const csv=rows=>Buffer.from(rows.map(row=>row.map(v=>v===null?'\\N':'"'+String(v).replaceAll('"','""')+'"').join(',')+'\r\n').join(''))
function zip(entries){
  let offset=0;const data=[],central=[]
  for(const [name,raw] of entries){const bytes=Buffer.from(raw),compressed=deflateRawSync(bytes),filename=Buffer.from(name),checksum=crc32(bytes),local=Buffer.alloc(30),head=Buffer.alloc(46),descriptor=Buffer.alloc(16)
    local.writeUInt32LE(0x04034b50);local.writeUInt16LE(20,4);local.writeUInt16LE(0x808,6);local.writeUInt16LE(8,8);local.writeUInt16LE(filename.length,26)
    descriptor.writeUInt32LE(0x08074b50);descriptor.writeUInt32LE(checksum,4);descriptor.writeUInt32LE(compressed.length,8);descriptor.writeUInt32LE(bytes.length,12)
    head.writeUInt32LE(0x02014b50);head.writeUInt16LE(20,4);head.writeUInt16LE(20,6);head.writeUInt16LE(0x808,8);head.writeUInt16LE(8,10);head.writeUInt32LE(checksum,16);head.writeUInt32LE(compressed.length,20);head.writeUInt32LE(bytes.length,24);head.writeUInt16LE(filename.length,28);head.writeUInt32LE(offset,42)
    data.push(local,filename,compressed,descriptor);central.push(head,filename);offset+=local.length+filename.length+compressed.length+descriptor.length
  }
  const directory=Buffer.concat(central),end=Buffer.alloc(22);end.writeUInt32LE(0x06054b50);end.writeUInt16LE(entries.length,8);end.writeUInt16LE(entries.length,10);end.writeUInt32LE(directory.length,12);end.writeUInt32LE(offset,16);return Buffer.concat([...data,directory,end])
}
export function fixture(mutate=()=>{},after=()=>{},options={}){
  const datasetId=options.datasetId??DEFAULTS.datasetId,captureId=options.captureId??DEFAULTS.captureId,productId=options.productId??DEFAULTS.productId,templateId=options.templateId??DEFAULTS.templateId,ref=options.ref??DEFAULTS.ref,ref2=options.ref2??DEFAULTS.ref2
  const tableRows=new Map(),metadata=[]
  const catalog=JSON.stringify({version:1,title:'Test, title',category:productId,description:'multi\r\nline',models:[],history:[],fields:[],values:{},photo:{hash:ref.sha256,size:ref.sizeBytes}})
  const records={shop_state:[{id:'1',datasetId,revision:'5'}],products:[{id:productId,title:'Quoted "product"\r\nrow'}],product_photos:[{productId,sha256:ref.sha256,sizeBytes:String(ref.sizeBytes),position:'0'},{productId,sha256:ref2.sha256,sizeBytes:String(ref2.sizeBytes),position:'1'}],product_templates:[{id:templateId,catalog}]}
  mutate(records)
  for(const t of contract.tables){const columns=t.columns.map(c=>({...c,default:null}));const rows=(records[t.name]??[]).map(row=>columns.map(c=>Object.hasOwn(row,c.name)?row[c.name]:c.notNull?(c.type==='INTEGER'?'0':'synthetic'):null));metadata.push({...t,columns,rowCount:rows.length});tableRows.set(t.name,csv([columns.map(c=>c.name),...rows]))}
  const schema={roomVersion:contract.roomVersion,roomIdentity:contract.roomIdentity,sqliteSchema:['CREATE TABLE trusted'],tables:metadata,numberingOriginDeviceId:null}
  const entries=[['schema.json',Buffer.from(JSON.stringify(schema))],...Array.from(tableRows,([name,bytes])=>['tables/'+name+'.csv',bytes])]
  const manifest={exportVersion:3,roomVersion:1,captureId,datasetId,revision:'5',capturedAt:'123',encoding:'UTF-8',csv:'RFC4180; all non-null fields quoted; unquoted \\N is null; integers base10; decimals exact text',complete:false,managedSubsetVersion:1,files:entries.map(([path,b])=>({path,size:b.length,sha256:hash(b)})),dependencies:[{sha256:ref.sha256,size:ref.sizeBytes},{sha256:ref2.sha256,size:ref2.sizeBytes}],tables:metadata}
  after(manifest,entries,schema);entries.push(['manifest.json',Buffer.from(JSON.stringify(manifest))]);return zip(entries)
}
