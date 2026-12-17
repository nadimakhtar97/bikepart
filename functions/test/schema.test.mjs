import assert from 'node:assert/strict'
import {test} from 'node:test'
import {categoryNameKey,validateHead,dependencies,canWrite,Rejection} from '../src/validate.mjs'
import {execFileSync} from 'node:child_process'
import {existsSync,readFileSync} from 'node:fs'
import {homedir} from 'node:os'
import {fileURLToPath} from 'node:url'
import {randomUUID} from 'node:crypto'
test('normalization agrees with the actual pinned ICU4J jar including all fold mappings',()=>{
 const jar=process.env.ICU4J76_JAR ?? `${homedir()}/.gradle/caches/modules-2/files-2.1/com.ibm.icu/icu4j/76.1/215f3a8e936d4069344bd75f2b1368fd58112894/icu4j-76.1.jar`
 assert.ok(existsSync(jar),'ICU4J76_JAR must point to the real pinned 76.1 jar')
 const reference=JSON.parse(execFileSync('java',['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','--class-path',jar,fileURLToPath(new URL('./GenerateUnicode.java',import.meta.url))],{encoding:'utf8',maxBuffer:4*1024*1024}))
 const pinned=JSON.parse(readFileSync(new URL('../src/unicode16-fold.json',import.meta.url),'utf8'))
 assert.deepEqual(pinned.fold,reference.fold)
 const generated=execFileSync('java',['--class-path',jar,fileURLToPath(new URL('./GenerateNfkc.java',import.meta.url))],{encoding:'utf8',maxBuffer:1024*1024})
 assert.deepEqual(JSON.parse(generated), JSON.parse(readFileSync(new URL('../src/unicode16-nfkc.json',import.meta.url),'utf8')))
 for(const [name,key] of reference.cases)assert.equal(categoryNameKey(name),key,JSON.stringify(name))
})
function photoHead() {
  const productId = randomUUID()
  return {
    key: `productPhotos-${productId}`,
    productId,
    fields: {
      productId,
      operationId: randomUUID(),
      version: '4',
      photos: [{fileId:'file-1',sha256:'a'.repeat(64),sizeBytes:'1234'}],
    },
  }
}

const rejects = (fn, code) => assert.throws(fn, error => error instanceof Rejection && error.code === code)

test('productPhotos head accepts exactly the four manifest fields',()=>{
  const {key,fields}=photoHead()
  assert.doesNotThrow(()=>validateHead(key,'private',fields))
  assert.doesNotThrow(()=>validateHead(key,'private',{...fields,photos:[]}))
  rejects(()=>validateHead(key,'public',fields),'wrong-audience')
})

test('productPhotos head rejects unknown fields and malformed references',()=>{
  const {key,fields}=photoHead()
  rejects(()=>validateHead(key,'private',{...fields,bytes:'AAAA'}),'invalid-shape')
  rejects(()=>validateHead(key,'private',{...fields,data:'AAAA'}),'invalid-shape')
  rejects(()=>validateHead(key,'private',{...fields,photos:[{...fields.photos[0],sha256:'A'.repeat(64)}]}),'invalid-photo-sha256')
  rejects(()=>validateHead(key,'private',{...fields,photos:[{...fields.photos[0],sizeBytes:'0'}]}),'invalid-photo-size')
  rejects(()=>validateHead(key,'private',{...fields,photos:[{...fields.photos[0],sizeBytes:'20971521'}]}),'invalid-photo-size')
  rejects(()=>validateHead(key,'private',{...fields,version:'9007199254740992'}),'invalid-version')
  const duplicate = {fileId:'file-2',sha256:fields.photos[0].sha256,sizeBytes:'9'}
  rejects(()=>validateHead(key,'private',{...fields,photos:[fields.photos[0],duplicate]}),'duplicate-photo-sha256')
  rejects(()=>validateHead(key,'private',{...fields,photos:[fields.photos[0],{...fields.photos[0],sha256:'b'.repeat(64)}]}),'duplicate-photo-file-id')
})

test('productPhotos head depends only on its public product and stays admin-only private',()=>{
  const {key,productId}=photoHead()
  assert.deepEqual(dependencies({recordKey:key,dependencies:[],fields:{}}),[`products-${productId}`])
  const admin={active:true,role:'admin',permissions:[]}
  const staff={active:true,role:'staff',permissions:['editProducts']}
  assert.equal(canWrite(admin,'private'),true)
  assert.equal(canWrite(staff,'private'),false)
})

test('Unicode default folding recognizes compatibility and multilingual category names',()=>{
 for(const [name,key] of [['Straße','strasse'],['Σς','σσ'],['İIı','i\u0307iı'],[' ﬀ\u00a0Ａ ','ff a'],['தமிழ்','தமிழ்'],['हिन्दी','हिन्दी'],['Cafe\u0301','café']])assert.equal(categoryNameKey(name),key)
})

test('lookup keys survive a different host ICU and never use host normalization', t => {
  const original = Object.getOwnPropertyDescriptor(process.versions, 'icu')
  t.after(() => Object.defineProperty(process.versions, 'icu', original))
  Object.defineProperty(process.versions, 'icu', {value:'77.1'})
  t.mock.method(String.prototype, 'normalize', () => assert.fail('host normalization'))
  assert.equal(categoryNameKey('Ｃafe\u0301 Straße'), 'café strasse')
})
