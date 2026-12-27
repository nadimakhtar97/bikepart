import test from 'node:test'
import assert from 'node:assert/strict'
import sharp from 'sharp'
import { assetReference } from '../src/managed-photo-assets.mjs'
import { validateManagedPhotoImage,MAX_MANAGED_IMAGE_EDGE } from '../src/managed-photo-image.mjs'

const image=(width,height,progressive=false)=>sharp({create:{width,height,channels:3,background:{r:20,g:120,b:190}}}).jpeg({quality:85,progressive}).toBuffer()
async function valid(bytes){return validateManagedPhotoImage(assetReference(bytes),bytes)}
test('valid bounded baseline JPEG fully decodes and preserves exact byte identity',async()=>{
  const bytes=await image(160,80)
  assert.deepEqual(await valid(bytes),{width:160,height:80})
  assert.deepEqual(await valid(await image(1,1)),{width:1,height:1})
})
test('invalid format, truncated JPEG, trailing data and wrong hash reject',async()=>{
  const bytes=await image(160,80)
  for(const candidate of [Buffer.from('not a JPEG'),bytes.subarray(0,-10),Buffer.concat([bytes,Buffer.from('trailing')])]) await assert.rejects(valid(candidate),/invalid-photo/)
  await assert.rejects(validateManagedPhotoImage({...assetReference(bytes),sha256:'a'.repeat(64)},bytes),/verification-failed/)
})
test('reject progressive, oversized decoded dimensions and embedded application metadata',async()=>{
  await assert.rejects(valid(await image(160,80,true)),/invalid-photo/)
  await assert.rejects(valid(await image(MAX_MANAGED_IMAGE_EDGE+1,1)),/invalid-photo/)
  const bytes=await image(160,80)
  const exif=Buffer.from([0xff,0xe1,0,8,69,120,105,102,0,0])
  await assert.rejects(valid(Buffer.concat([bytes.subarray(0,2),exif,bytes.subarray(2)])),/invalid-photo/)
})
test('plausible headers without valid entropy cannot pass full decode',async()=>{
  const bytes=await image(160,80)
  const start=bytes.indexOf(Buffer.from([0xff,0xda]))
  const scanStart=start+2+bytes.readUInt16BE(start+2)
  const broken=Buffer.concat([bytes.subarray(0,scanStart),Buffer.from([0xff,0xd9])])
  await assert.rejects(valid(broken),/invalid-photo/)
})
