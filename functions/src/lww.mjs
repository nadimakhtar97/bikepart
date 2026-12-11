import { isDeepStrictEqual } from 'node:util'
export function decimal(value) {
  if (typeof value !== 'string' || !/^(0|[1-9][0-9]*)$/.test(value)) throw new TypeError('invalid-decimal')
  const n = BigInt(value)
  if (n > 9223372036854775807n) throw new RangeError('long-overflow')
  return n
}
export function compareStamp(a, b) {
  for (const key of ['editedAtMillis', 'counter']) {
    const left = decimal(a[key]), right = decimal(b[key])
    if (left !== right) return left < right ? -1 : 1
  }
  for (const key of ['actorId', 'operationId']) {
    if (typeof a[key] !== 'string' || !a[key] || typeof b[key] !== 'string' || !b[key]) throw new TypeError('invalid-identity')
    if (a[key] !== b[key]) return a[key] < b[key] ? -1 : 1
  }
  return 0
}
export function winner(current, incoming) {
  if (!current) return incoming
  const order = compareStamp(incoming.stamp, current.stamp)
  if (order === 0 && !isDeepStrictEqual(current.value, incoming.value)) throw new Error('identity-reuse')
  return order > 0 ? incoming : current
}
