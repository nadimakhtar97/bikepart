import {createHash} from 'node:crypto'
import {crc32} from 'node:zlib'
import {open,lstat} from 'node:fs/promises'
import {TextDecoder} from 'node:util'
import yauzl from 'yauzl'
import contract from './portable-backup-room-contract.json' with {type:'json'}
import {PORTABLE_PHOTO_MAX_BYTES} from './portable-backup.mjs'
export const MAX_BUSINESS_SUBSET_BYTES=64*1024*1024
export const MAX_SUBSET_MANIFEST_BYTES=2*1024*1024
const MAX_REFS=10000,MAX_ROWS=500000,MAX_FIELD=2*1024*1024
const ZIP_NAMES=['schema.json',...contract.tables.map(t=>'tables/'+t.name+'.csv'),'manifest.json']
const CSV='RFC4180; all non-null fields quoted; unquoted \\N is null; integers base10; decimals exact text'
const UUID=/^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/
const SHA=/^[a-f0-9]{64}$/
const fail=()=>{throw Error('invalid-portable-backup')},mismatch=()=>{throw Error('backup-dependency-mismatch')}
const integer=(v,min=0,max=Number.MAX_SAFE_INTEGER)=>Number.isSafeInteger(v)&&v>=min&&v<=max
const long=v=>typeof v==='string'&&/^(0|-?[1-9][0-9]{0,18})$/.test(v)&&BigInt(v)>=-9223372036854775808n&&BigInt(v)<=9223372036854775807n
const same=(a,b)=>JSON.stringify(a)===JSON.stringify(b)
function shape(v,keys){if(!v||typeof v!=='object'||Array.isArray(v)||Object.keys(v).length!==keys.length||keys.some(k=>!Object.hasOwn(v,k)))fail()}
function utf8(bytes){try{return new TextDecoder('utf-8',{fatal:true,ignoreBOM:true}).decode(bytes)}catch{fail()}}
/** JSON.parse accepts repeated keys; reject them to avoid divergent parsers
 * hiding a photo reference or capture identity. Bound nesting and token count. */
function strictJson(text){
  let result;try{result=JSON.parse(text)}catch{fail()}
  let i=0,tokens=0
  const ws=()=>{while(/[ \t\r\n]/.test(text[i]??'x'))i++}
  function string(){const start=i++;while(i<text.length){const c=text[i++];if(c==='\\'){i++;continue}if(c==='"')return JSON.parse(text.slice(start,i))}fail()}
  function scan(depth=0){if(depth>64||++tokens>2000000)fail();ws();const c=text[i]
    if(c==='{'){i++;ws();const keys=new Set();if(text[i]==='}'){i++;return}while(true){ws();if(text[i]!=='"')fail();const key=string();if(keys.has(key))fail();keys.add(key);ws();if(text[i++]!==':')fail();scan(depth+1);ws();const end=text[i++];if(end==='}')return;if(end!==',')fail()}}
    else if(c==='['){i++;ws();if(text[i]===']'){i++;return}while(true){scan(depth+1);ws();const end=text[i++];if(end===']')return;if(end!==',')fail()}}
    else if(c==='"')string();else{const start=i;while(i<text.length&&!/[\s,}\]]/.test(text[i]))i++;if(i===start)fail()}
  }
  scan();ws();if(i!==text.length)fail();return result
}
async function exactRead(handle,offset,count){const b=Buffer.alloc(count),r=await handle.read(b,0,count,offset);if(r.bytesRead!==count)fail();return b}
async function zipEntries(file,handle,zip,size){
  // Only canonical small ZIP32 layout written by Android ZipOutputStream.
  // Reject extra/duplicate, traversal, encrypted, overlapping and hidden data.
  const end=await exactRead(handle,size-22,22)
  if(end.readUInt32LE(0)!==0x06054b50||end.readUInt16LE(4)!==0||end.readUInt16LE(6)!==0||end.readUInt16LE(8)!==ZIP_NAMES.length||end.readUInt16LE(10)!==ZIP_NAMES.length||end.readUInt16LE(20)!==0)fail()
  const directory=end.readUInt32LE(16)
  if(directory+end.readUInt32LE(12)+22!==size||zip.entryCount!==ZIP_NAMES.length)fail()
  const entries=new Map();let offset=0,total=0,index=0
  for await(const entry of zip.eachEntry()){
    if(entry.fileName!==ZIP_NAMES[index++]||entries.has(entry.fileName)||![0,8].includes(entry.compressionMethod)||entry.generalPurposeBitFlag&~0x80e||entry.relativeOffsetOfLocalHeader!==offset||!integer(entry.uncompressedSize,1,MAX_BUSINESS_SUBSET_BYTES)||!integer(entry.compressedSize,1,size))fail()
    // Unix symlinks/directories and nonregular file types are not supported.
    const mode=(entry.externalFileAttributes>>>16)&0xf000;if(mode!==0&&mode!==0x8000)fail()
    const local=await zip.readLocalFileHeaderPromise(entry)
    if(local.generalPurposeBitFlag!==entry.generalPurposeBitFlag||local.compressionMethod!==entry.compressionMethod||!local.fileName.equals(Buffer.from(entry.fileName)))fail()
    offset=local.fileDataStart+entry.compressedSize
    if(entry.generalPurposeBitFlag&8){const descriptor=await exactRead(handle,offset,16);if(descriptor.readUInt32LE(0)!==0x08074b50||descriptor.readUInt32LE(4)!==entry.crc32||descriptor.readUInt32LE(8)!==entry.compressedSize||descriptor.readUInt32LE(12)!==entry.uncompressedSize)fail();offset+=16}
    else if(local.crc32!==entry.crc32||local.compressedSize!==entry.compressedSize||local.uncompressedSize!==entry.uncompressedSize)fail()
    if(offset>directory)fail()
    if(entry.fileName==='manifest.json'){if(entry.uncompressedSize>MAX_SUBSET_MANIFEST_BYTES)fail()}
    else{total+=entry.uncompressedSize;if(total>MAX_BUSINESS_SUBSET_BYTES)fail()}
    entries.set(entry.fileName,entry)
  }
  if(index!==ZIP_NAMES.length||offset!==directory)fail();return entries
}
async function exactEntry(zip,entry,expected,consume){
  if(expected&&(expected.size!==entry.uncompressedSize||!SHA.test(expected.sha256)))fail()
  const stream=await zip.openReadStreamPromise(entry);let size=0,crc=0;const digest=createHash('sha256')
  for await(const bytes of stream){size+=bytes.length;if(size>entry.uncompressedSize)fail();crc=crc32(bytes,crc);digest.update(bytes);await consume(bytes)}
  if(size!==entry.uncompressedSize||crc!==entry.crc32||expected&&digest.digest('hex')!==expected.sha256)fail()
}
async function jsonEntry(zip,entry,expected){if(entry.uncompressedSize>MAX_SUBSET_MANIFEST_BYTES)fail();const parts=[];await exactEntry(zip,entry,expected,b=>parts.push(b));return strictJson(utf8(Buffer.concat(parts)))}
function checkMetadata(value,expected){
  shape(value,['name','columns','foreignKeys','rowCount'])
  if(value.name!==expected.name||!integer(value.rowCount,0,MAX_ROWS)||!Array.isArray(value.columns)||value.columns.length!==expected.columns.length||!Array.isArray(value.foreignKeys))fail()
  for(let i=0;i<value.columns.length;i++){const c=value.columns[i],e=expected.columns[i];shape(c,['name','type','notNull','default','primaryKey']);if(['name','type','notNull','primaryKey'].some(k=>c[k]!==e[k])||(c.default!==null&&typeof c.default!=='string'))fail()}
  const key=f=>[f.table,f.from,f.to].join('\0')
  for(const f of value.foreignKeys)shape(f,['table','from','to'])
  if(!same(value.foreignKeys.map(key).sort(),expected.foreignKeys.map(key).sort()))fail()
}
// RFC4180 variant exactly from LocalBackup.csv: every non-null field quoted,
// doubled quotes, escaped unquoted null token and CRLF row delimiters.
function csvDecoder(columns,onRow){
  const decoder=new TextDecoder('utf-8',{fatal:true,ignoreBOM:true});let state='start',field='',row=[],count=0
  const append=c=>{field+=c;if(field.length>MAX_FIELD)fail()}
  const finishField=v=>{row.push(v);if(row.length>columns.length)fail();field=''}
  function consume(text){for(const c of text){switch(state){
    case 'start':if(c==='"'){state='quoted';break}if(c==='\\'){state='nullN';break}fail();break
    case 'nullN':if(c!=='N')fail();state='nullEnd';break
    case 'quoted':if(c==='"')state='quote';else append(c);break
    case 'quote':if(c==='"'){append(c);state='quoted';break}finishField(field);if(c===','){state='start';break}if(c==='\r'){state='cr';break}fail();break
    case 'nullEnd':finishField(null);if(c===','){state='start';break}if(c==='\r'){state='cr';break}fail();break
    case 'cr':if(c!=='\n'||row.length!==columns.length)fail();if(count===0){if(!same(row,columns.map(c=>c.name)))fail()}else{for(let i=0;i<row.length;i++){const col=columns[i],v=row[i];if(v===null?col.notNull===1:col.type==='INTEGER'&&!long(v))fail()}onRow(Object.fromEntries(columns.map((c,i)=>[c.name,row[i]])))}count++;if(count>MAX_ROWS+1)fail();row=[];state='start';break
  }}}
  return {push:b=>consume(decoder.decode(b,{stream:true})),finish:()=>{consume(decoder.decode());if(state!=='start'||field||row.length||count===0)fail();return count-1}}
}
function photoRef(sha,size){if(typeof sha!=='string'||!SHA.test(sha)||!integer(size,1,PORTABLE_PHOTO_MAX_BYTES))mismatch();return {sha256:sha,sizeBytes:size}}
function catalogPhoto(text){
  const v=strictJson(text);const keys=['version','title','category','description','models','fields','values',...(Object.hasOwn(v,'history')?['history']:[]),...(Object.hasOwn(v,'photo')?['photo']:[])];shape(v,keys)
  if(v.version!==1||!['title','category','description'].every(k=>typeof v[k]==='string')||!Array.isArray(v.models)||!Array.isArray(v.fields)||!v.values||typeof v.values!=='object'||Array.isArray(v.values)||Object.hasOwn(v,'history')&&!Array.isArray(v.history))fail()
  if(!Object.hasOwn(v,'photo'))return null
  shape(v.photo,['hash','size']);return photoRef(v.photo.hash,v.photo.size)
}
/** Trusted inspector of an isolated immutable Android managed-subset ZIP.
 * It never extracts arbitrary paths or executes archive DDL; it derives photo
 * dependencies independently and validates every business CSV and entry hash.
 * Full business/relationship restore validation remains Android's separate gate.
 */
export async function inspectPortableBusinessSubset(file){
  let zip,handle
  try{
    const stat=await lstat(file);if(!stat.isFile()||!integer(stat.size,22,MAX_BUSINESS_SUBSET_BYTES))fail()
    handle=await open(file,'r');zip=await yauzl.openPromise(file,{autoClose:false,strictFileNames:true,validateEntrySizes:true})
    const entries=await zipEntries(file,handle,zip,stat.size)
    const manifest=await jsonEntry(zip,entries.get('manifest.json'))
    shape(manifest,['exportVersion','roomVersion','captureId','datasetId','revision','capturedAt','encoding','csv','complete','managedSubsetVersion','files','dependencies','tables'])
    if(manifest.exportVersion!==3||manifest.roomVersion!==contract.roomVersion||manifest.managedSubsetVersion!==1||manifest.complete!==false||manifest.encoding!=='UTF-8'||manifest.csv!==CSV||!UUID.test(manifest.captureId)||!UUID.test(manifest.datasetId)||!long(manifest.revision)||BigInt(manifest.revision)<0n||!long(manifest.capturedAt)||BigInt(manifest.capturedAt)<0n||!Array.isArray(manifest.files)||manifest.files.length!==ZIP_NAMES.length-1||!Array.isArray(manifest.tables)||manifest.tables.length!==contract.tables.length||!Array.isArray(manifest.dependencies)||manifest.dependencies.length>MAX_REFS)fail()
    const files=new Map();for(let i=0;i<manifest.files.length;i++){const f=manifest.files[i];shape(f,['path','size','sha256']);if(f.path!==ZIP_NAMES[i]||!integer(f.size,1,MAX_BUSINESS_SUBSET_BYTES)||!SHA.test(f.sha256))fail();files.set(f.path,f)}
    const schema=await jsonEntry(zip,entries.get('schema.json'),files.get('schema.json'))
    shape(schema,['roomVersion','roomIdentity','sqliteSchema','tables','numberingOriginDeviceId'])
    if(schema.roomVersion!==contract.roomVersion||schema.roomIdentity!==contract.roomIdentity||!Array.isArray(schema.sqliteSchema)||schema.sqliteSchema.length>256||schema.sqliteSchema.some(v=>typeof v!=='string')||(schema.numberingOriginDeviceId!==null&&typeof schema.numberingOriginDeviceId!=='string')||!same(schema.tables,manifest.tables))fail()
    const products=new Set(),photos=new Map(),templates=new Set(),sets=[],allRefs=new Map();let count=0,totalRows=0,shopStateCount=0
    const addRef=ref=>{if(++count>MAX_REFS||allRefs.has(ref.sha256)&&allRefs.get(ref.sha256)!==ref.sizeBytes)mismatch();allRefs.set(ref.sha256,ref.sizeBytes)}
    for(let i=0;i<contract.tables.length;i++){
      const t=contract.tables[i],m=manifest.tables[i];checkMetadata(m,t);totalRows+=m.rowCount;if(totalRows>MAX_ROWS)fail()
      const csv=csvDecoder(t.columns,row=>{
        if(t.name==='shop_state'){shopStateCount++;if(shopStateCount!==1||row.datasetId!==manifest.datasetId||row.revision!==manifest.revision)fail()}
        if(t.name==='products'){if(!UUID.test(row.id)||products.has(row.id))fail();products.add(row.id)}
        if(t.name==='product_photos'){
          if(!UUID.test(row.productId)||!long(row.position)||!long(row.sizeBytes))fail();const pos=Number(row.position),ref=photoRef(row.sha256,Number(row.sizeBytes));if(!integer(pos,0,MAX_REFS))fail()
          const list=photos.get(row.productId)??[];list.push({pos,ref});photos.set(row.productId,list);addRef(ref)
        }
        if(t.name==='product_templates'){
          if(!UUID.test(row.id)||templates.has(row.id))fail();templates.add(row.id);const ref=catalogPhoto(row.catalog);if(ref){addRef(ref);sets.push({kind:'template',id:row.id,references:[ref]})}
        }
      })
      const path='tables/'+t.name+'.csv';await exactEntry(zip,entries.get(path),files.get(path),csv.push);if(csv.finish()!==m.rowCount)fail()
    }
    if(shopStateCount!==1)fail()
    for(const [id,list] of photos){if(!products.has(id))mismatch();list.sort((a,b)=>a.pos-b.pos);if(list.some((v,i)=>v.pos!==i)||new Set(list.map(v=>v.ref.sha256)).size!==list.length)mismatch();sets.push({kind:'product',id,references:list.map(v=>v.ref)})}
    sets.sort((a,b)=>(a.kind+':'+a.id).localeCompare(b.kind+':'+b.id,'en'))
    const declared=new Map();for(const d of manifest.dependencies){shape(d,['sha256','size']);const ref=photoRef(d.sha256,d.size);if(declared.has(ref.sha256))mismatch();declared.set(ref.sha256,ref.sizeBytes)}
    if(declared.size!==allRefs.size||[...allRefs].some(([sha,size])=>declared.get(sha)!==size))mismatch()
    return {datasetId:manifest.datasetId,capture:{captureId:manifest.captureId,revision:manifest.revision,capturedAt:manifest.capturedAt,archiveVersion:3,roomVersion:schema.roomVersion,roomIdentity:schema.roomIdentity},photoSets:sets}
  }catch(error){if(error?.message==='backup-dependency-mismatch')throw error;fail()}
  finally{zip?.close();await handle?.close()}
}
