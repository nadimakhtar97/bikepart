import { MAX_MANAGED_PHOTO_BYTES } from './managed-photo-assets.mjs'
const MAX_LONG=9223372036854775807n
const MAX_SAMPLE_AGE=5*60*1000
function amount(value) {
  if(typeof value!=='string'||value.length>19||! /^(0|[1-9]\d*)$/.test(value))throw new Error('invalid-capacity')
  const number=BigInt(value)
  if(number>MAX_LONG)throw new Error('invalid-capacity')
  return number
}

/** about.get supports drive.file. Missing/unbounded/invalid quota is unknown,
 * not an instruction to upload against unlimited storage.
 */
export function readDriveQuota(value) {
  try {
    const limitBytes=amount(value?.storageQuota?.limit).toString()
    const usageBytes=amount(value?.storageQuota?.usage).toString()
    return {limitBytes,usageBytes}
  } catch {return null}
}

/** Deterministic first approved account by trusted configured ordering.
 * A transaction must reserve bytes against the same sample/ledger before I/O.
 * Provider quota may lag or outside writes may change usage; headroom and
 * post-sample committed bytes are conservative, not a provider guarantee.
 * No account creation, payment, deletion, or unapproved fallback.
 */
export function selectManagedPhotoAccount(accounts,byteSize,now=Date.now()) {
  if(!Array.isArray(accounts)||accounts.length>5||!Number.isSafeInteger(byteSize)||byteSize<1||byteSize>MAX_MANAGED_PHOTO_BYTES||
      !Number.isSafeInteger(now)||now<0)throw new Error('invalid-capacity')
  const keys=new Set();let reconnect=false,considered=false
  for(const account of accounts) {
    if(typeof account?.accountKey!=='string'||!/^[A-Za-z0-9_-]{1,128}$/.test(account.accountKey)||keys.has(account.accountKey))throw new Error('invalid-capacity')
    keys.add(account.accountKey)
  }
  for(const account of accounts) {
    if(account.enabled!==true)continue
    considered=true
    if(account.reconnectRequired===true){reconnect=true;continue}
    // A temporarily unknown primary does not silently divert writes to another
    // account. Only known capacity/reconnect failures justify fallback.
    if(!account.quota||!Number.isSafeInteger(account.sampleAt)||account.sampleAt<0||
        account.sampleAt>now||now-account.sampleAt>MAX_SAMPLE_AGE)return {status:'retry'}
    try {
      const free=amount(account.quota.limitBytes)-amount(account.quota.usageBytes)
      const headroom=amount(account.headroomBytes),budget=amount(account.budgetBytes)
      const committed=amount(account.committedBytes),sampleCommitted=amount(account.sampleCommittedBytes)
      const reserved=amount(account.reservedBytes)
      if(sampleCommitted>committed)return {status:'retry'}
      const provider=free-headroom-(committed-sampleCommitted)-reserved
      const configured=budget-committed-reserved
      const available=provider<configured?provider:configured
      if(available>=BigInt(byteSize))return {status:'selected',accountKey:account.accountKey,availableBytes:available.toString()}
    }catch{return {status:'retry'}}
  }
  if(reconnect||!considered)return {status:'reconnect-required'}
  return {status:'capacity-exhausted'}
}
