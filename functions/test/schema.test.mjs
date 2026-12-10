import assert from 'node:assert/strict'
import {test} from 'node:test'
import {categoryNameKey} from '../src/validate.mjs'
import {execFileSync} from 'node:child_process'
import {existsSync,readFileSync} from 'node:fs'
import {homedir} from 'node:os'
import {fileURLToPath} from 'node:url'
test('normalization agrees with the actual pinned ICU4J jar including all fold mappings',()=>{
 const jar=process.env.ICU4J76_JAR ?? `${homedir()}/.gradle/caches/modules-2/files-2.1/com.ibm.icu/icu4j/76.1/215f3a8e936d4069344bd75f2b1368fd58112894/icu4j-76.1.jar`
 assert.ok(existsSync(jar),'ICU4J76_JAR must point to the real pinned 76.1 jar')
 const reference=JSON.parse(execFileSync('java',['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','--class-path',jar,fileURLToPath(new URL('./GenerateUnicode.java',import.meta.url))],{encoding:'utf8',maxBuffer:4*1024*1024}))
 const pinned=JSON.parse(readFileSync(new URL('../src/unicode16-fold.json',import.meta.url),'utf8'))
 assert.deepEqual(pinned.fold,reference.fold)
 for(const [name,key] of reference.cases)assert.equal(categoryNameKey(name),key,JSON.stringify(name))
})
test('Unicode default folding recognizes compatibility and multilingual category names',()=>{
 for(const [name,key] of [['Straße','strasse'],['Σς','σσ'],['İIı','i\u0307iı'],[' ﬀ\u00a0Ａ ','ff a'],['தமிழ்','தமிழ்'],['हिन्दी','हिन्दी'],['Cafe\u0301','café']])assert.equal(categoryNameKey(name),key)
})
