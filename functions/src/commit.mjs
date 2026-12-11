import { createHash } from 'node:crypto'
import { validateHead, shape } from './validate.mjs'
import { compareStamp } from './lww.mjs'
export function canonical(value) {
  if (Array.isArray(value)) return `[${value.map(canonical).join(',')}]`
  if (value !== null && typeof value === 'object') return `{${Object.keys(value).sort().map(k=>`${JSON.stringify(k)}:${canonical(value[k])}`).join(',')}}`
  return JSON.stringify(value)
}
export const digest = value => createHash('sha256').update(canonical(value)).digest('hex')
export const consoleCollection = audience => `${audience}Records`
export function mirrorMatches(snapshot, head) {
  if (!snapshot.exists || !head?.mirror) return false
  const {_mirror,...body}=snapshot.data()
  return _mirror?.token === head.mirror.token && _mirror?.digest === head.mirror.digest && digest(body) === head.mirror.digest
}
export const snapshotIdentity = snapshot => snapshot.updateTime ? `${snapshot.updateTime.seconds}:${snapshot.updateTime.nanoseconds}` : null
export function canMirror(snapshot, prior, source) {
  if (source?.path === snapshot.ref.path && source.updateTime === snapshotIdentity(snapshot)
      && source.digest === (snapshot.exists ? digest(snapshot.data()) : null)) return true
  return prior ? (prior.deleted && !snapshot.exists) || mirrorMatches(snapshot,prior) : !snapshot.exists
}
export function buildCommit(request, audience, revision, heads) {
  if (!Number.isSafeInteger(revision) || revision < 1) throw new Error('revision-overflow')
  if (!Array.isArray(heads) || heads.length < 1 || heads.length > 16) throw new Error('commit-change-budget')
  if (new Set(heads.map(head=>head.recordKey)).size !== heads.length) throw new Error('duplicate-record')
  const changes = heads.map(({recordKey,fields,stamps,deleted,dependencies})=>({recordKey,fields,stamps,deleted,dependencies}))
  const payload={schemaVersion:2,datasetId:request.datasetId,epoch:request.epoch,revision,operationId:request.operationId,audience,
    complete:true,chunks:[{id:'0',changes}],dependencies:[...new Set(heads.flatMap(h=>h.dependencies))].sort()}
  if (payload.dependencies.length > 16) throw new Error('commit-dependency-budget')
  if(request.kind==='create-product' && audience==='public') {
    const product=request.changes.find(c=>c.recordKey.startsWith('products-'))
    payload.stockInitializations=[{productId:product.recordKey.slice('products-'.length),operationId:request.operationId,...product.fields.openingStock}]
  }
  // The digest is part of the published document and counts toward its budget.
  const commit={...payload,digest:digest(payload)}
  if (Buffer.byteLength(canonical(commit)) > 400*1024) throw new Error('commit-byte-budget')
  // Inline data is the entire manifest: never certify a partial accepted head.
  for (const head of changes) {
    const fields=Object.keys(head.fields), stamps=Object.keys(head.stamps)
    if (typeof head.deleted!=='boolean' || fields.some(key=>!stamps.includes(key)) ||
        stamps.some(key=>key!=='$deleted' && !fields.includes(key)) || head.deleted && !stamps.includes('$deleted')) throw new Error('incomplete-commit')
    for (const stamp of Object.values(head.stamps)) {
      shape(stamp,['editedAtMillis','counter','actorId','operationId'])
      compareStamp(stamp,stamp)
    }
    if (!head.deleted || fields.length) validateHead(head.recordKey,audience,head.fields)
  }
  return commit
}
