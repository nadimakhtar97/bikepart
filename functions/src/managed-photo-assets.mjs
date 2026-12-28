import { createHash } from 'node:crypto'

// Decimal KB cap for new canonical image bytes, not the legacy photo protocol.
export const MAX_MANAGED_PHOTO_BYTES = 500_000

function invalid() { throw new TypeError('invalid-photo-asset') }
function shape(value, keys) {
  if (!value || typeof value !== 'object' || Array.isArray(value) ||
      Object.keys(value).length !== keys.length || keys.some(key=>!Object.hasOwn(value,key))) invalid()
}
function token(value) {
  if (typeof value !== 'string' || !/^[A-Za-z0-9_-]{1,128}$/.test(value)) invalid()
  return value
}
export function checkedReference(value) {
  shape(value,['sha256','sizeBytes'])
  if (typeof value.sha256 !== 'string' || !/^[0-9a-f]{64}$/.test(value.sha256) ||
      !Number.isSafeInteger(value.sizeBytes) || value.sizeBytes<1 ||
      value.sizeBytes>MAX_MANAGED_PHOTO_BYTES) invalid()
  return Object.freeze({sha256:value.sha256,sizeBytes:value.sizeBytes})
}
function checkedScope(value) {
  shape(value,['projectId','shopId','datasetId','epoch'])
  return Object.freeze({projectId:token(value.projectId),shopId:token(value.shopId),
    datasetId:token(value.datasetId),epoch:token(value.epoch)})
}
function checkedLocation(value, hasObject) {
  shape(value,hasObject?['provider','accountKey','folderKey','objectKey']:['provider','accountKey','folderKey'])
  const destination={provider:token(value.provider),accountKey:token(value.accountKey),folderKey:token(value.folderKey)}
  return Object.freeze(hasObject?{...destination,objectKey:token(value.objectKey)}:destination)
}

/** Identity of already canonical bounded bytes; image decoding/encoding is a separate boundary. */
export function assetReference(bytes) {
  if (!Buffer.isBuffer(bytes) || bytes.length<1 || bytes.length>MAX_MANAGED_PHOTO_BYTES) invalid()
  return Object.freeze({sha256:createHash('sha256').update(bytes).digest('hex'),sizeBytes:bytes.length})
}

export function verifyAssetBytes(reference, bytes) {
  const expected=checkedReference(reference)
  const actual=assetReference(bytes)
  if (expected.sha256!==actual.sha256 || expected.sizeBytes!==actual.sizeBytes) throw new Error('verification-failed')
}

/** Internal only: adapter must enforce trusted scope/account/folder binding and
 * stop reading at maxBytes. Caller separately authorizes membership, product
 * reference and current registry revision before and after provider I/O.
 */
export async function readVerifiedAsset(adapter, scope, location, reference) {
  const trustedScope=checkedScope(scope)
  const expected=checkedReference(reference)
  const target=checkedLocation(location,true)
  if (adapter?.provider!==target.provider || typeof adapter.read!=='function') invalid()
  const bytes=await adapter.read(trustedScope,target,expected.sizeBytes)
  verifyAssetBytes(expected,bytes)
  return Buffer.from(bytes)
}

/** Stage an immutable candidate using a trusted destination and stable operation.
 * A provider must implement put-if-absent and bound readback (never overwrite).
 * This deliberately does not authorize a caller, reserve a registry operation,
 * deduplicate across operations, publish a reference or commit a location CAS.
 */
export async function stageVerifiedAsset(adapter, {scope,destination,reference,operationId,bytes,objectKey}) {
  const trustedScope=checkedScope(scope)
  const expected=checkedReference(reference)
  const target=checkedLocation(destination,false)
  const operation=token(operationId)
  const reservedKey=objectKey===undefined?undefined:token(objectKey)
  if (adapter?.provider!==target.provider || typeof adapter.putIfAbsent!=='function' ||
      typeof adapter.read!=='function') invalid()
  verifyAssetBytes(expected,bytes)
  const location=checkedLocation(await adapter.putIfAbsent(
    trustedScope,target,expected,operation,Buffer.from(bytes),reservedKey),true)
  if (location.provider!==target.provider || location.accountKey!==target.accountKey ||
      location.folderKey!==target.folderKey || (reservedKey!==undefined && location.objectKey!==reservedKey)) throw new Error('verification-failed')
  await readVerifiedAsset(adapter,trustedScope,location,expected)
  return Object.freeze({reference:expected,location})
}
