import sharp from 'sharp'
import { verifyAssetBytes } from './managed-photo-assets.mjs'

export const MAX_MANAGED_IMAGE_EDGE=1600
const MAX_PIXELS=MAX_MANAGED_IMAGE_EDGE**2
function invalid(){throw new Error('invalid-photo')}

/** Canonical encoder emits single-scan baseline JPEG with no arbitrary
 * application data or comments. Validate bounded markers before native decode:
 * no EXIF, GPS, ICC, thumbnails, trailing data or disguised other format.
 * Full decode below independently rejects corrupt entropy/segments.
 */
function baselineDimensions(bytes) {
  if(bytes.length<4||bytes[0]!==0xff||bytes[1]!==0xd8)invalid()
  let i=2,dimensions=null,app0=false
  while(i<bytes.length) {
    if(bytes[i++]!==0xff)invalid()
    while(i<bytes.length&&bytes[i]===0xff)i++
    if(i>=bytes.length)invalid()
    const marker=bytes[i++]
    if(![0xe0,0xdb,0xc4,0xc0,0xdd,0xda].includes(marker)||i+2>bytes.length)invalid()
    const length=bytes.readUInt16BE(i),end=i+length
    if(length<2||end>bytes.length)invalid()
    if(marker===0xe0) {
      // Accept only standard 16-byte JFIF header with no embedded thumbnail.
      if(app0||length!==16||bytes.subarray(i+2,i+7).toString('ascii')!=='JFIF\0'||
          bytes[i+14]!==0||bytes[i+15]!==0)invalid()
      app0=true
    }
    if(marker===0xc0) {
      if(dimensions||length<11||bytes[i+2]!==8)invalid()
      const height=bytes.readUInt16BE(i+3),width=bytes.readUInt16BE(i+5),channels=bytes[i+7]
      if(!width||!height||width>MAX_MANAGED_IMAGE_EDGE||height>MAX_MANAGED_IMAGE_EDGE||
          ![1,3].includes(channels)||length!==8+3*channels)invalid()
      dimensions={width,height}
    }
    i=end
    if(marker===0xda) {
      if(!dimensions)invalid()
      let entropyBytes=0
      while(i<bytes.length) {
        if(bytes[i++]!==0xff){entropyBytes++;continue}
        while(i<bytes.length&&bytes[i]===0xff)i++
        if(i>=bytes.length)invalid()
        const next=bytes[i++]
        if(next===0){entropyBytes++;continue}
        if(next>=0xd0&&next<=0xd7)continue
        if(next===0xd9&&i===bytes.length&&entropyBytes>0)return dimensions
        invalid()
      }
      invalid()
    }
  }
  invalid()
}

/** Validate exact canonical bytes without changing identity. Maximum decoded
 * image is 1600×1600, never an original camera-resolution bitmap. Called by
 * future authorized upload endpoint before provider I/O; native decoder
 * concurrency/rate/deadline also need limits at that boundary.
 */
export async function validateManagedPhotoImage(reference,bytes) {
  verifyAssetBytes(reference,bytes)
  const expected=baselineDimensions(bytes)
  try {
    const options={failOn:'warning',limitInputPixels:MAX_PIXELS,sequentialRead:true}
    const metadata=await sharp(bytes,options).metadata()
    if(metadata.format!=='jpeg'||metadata.width!==expected.width||metadata.height!==expected.height||
        metadata.isProgressive||metadata.hasAlpha||metadata.exif||metadata.iptc||metadata.xmp||
        metadata.icc||metadata.orientation!==undefined&&metadata.orientation!==1)invalid()
    const {data,info}=await sharp(bytes,options).timeout({seconds:5})
      .toColourspace('srgb').removeAlpha().raw().toBuffer({resolveWithObject:true})
    if(info.width!==expected.width||info.height!==expected.height||info.channels!==3||
        data.length!==expected.width*expected.height*3||data.length>MAX_PIXELS*3)invalid()
  } catch {invalid()}
  return expected
}
