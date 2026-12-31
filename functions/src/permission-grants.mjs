// Shared authoritative grant writer for the mediated Admin callable and typed
// Approval Hub effects. The caller verifies identity and resolves the shop
// on the server; hosted activation requires verified unconditional Rules cutover.
import { createHash } from 'node:crypto'
import { isKnownPermission, isRequestablePermission, mayGrantPermission, allowsPermission, IAM_SCHEMA_VERSION } from './permission-registry.mjs'

const exactKeys = (value, keys) => value && typeof value === 'object' && !Array.isArray(value) &&
  Object.keys(value).length === keys.length && keys.every(key => Object.hasOwn(value, key))
const validUid = uid => typeof uid === 'string' && uid.length > 0 && uid.length <= 128 &&
  uid.isWellFormed() && !/[\/\x00-\x1f\x7f]/.test(uid) && uid !== '.' && uid !== '..'
const validMutationId = id => typeof id === 'string' &&
  /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(id)
const editableRole = role => role === 'owner' || role === 'staff'
const revisionValid = value => Number.isSafeInteger(value) && value > 0
const grantIdsValid = ids => Array.isArray(ids) && ids.length === new Set(ids).size &&
  Array.from(ids).every(isKnownPermission)
const digest = value => createHash('sha256').update(JSON.stringify(value)).digest('hex')
const fail = code => { throw Object.assign(new Error(code), {code}) }

export function parseGrantMutation(command) {
  if (!exactKeys(command,['actorUid','subjectUid','mutationId','expectedGrantRevision','intent']) ||
      !validUid(command.actorUid) || !validUid(command.subjectUid) ||
      !validMutationId(command.mutationId) || !Number.isSafeInteger(command.expectedGrantRevision) ||
      command.expectedGrantRevision < 0) fail('invalid-command')
  const {intent} = command
  let normalized
  if (intent?.kind === 'APPROVE_PERMISSION_CHANGE') {
    if (!exactKeys(intent,['kind','role','priorPermissions','permissionIds']) ||
        !editableRole(intent.role) || !grantIdsValid(intent.priorPermissions) ||
        !grantIdsValid(intent.permissionIds) || intent.permissionIds.length === 0 ||
        intent.permissionIds.some(id=>!isRequestablePermission(id) || !mayGrantPermission('admin',id) ||
          allowsPermission({active:true,role:intent.role,permissions:intent.priorPermissions},id))) fail('invalid-command')
    normalized = {kind:intent.kind,role:intent.role,priorPermissions:[...intent.priorPermissions].sort(),
      permissionIds:[...intent.permissionIds].sort()}
  } else {
    if (!exactKeys(intent,['kind','role','active','permissions']) ||
        !['DIRECT_EDIT','ADMIT_PENDING'].includes(intent.kind) ||
        !editableRole(intent.role) || typeof intent.active !== 'boolean' ||
        !grantIdsValid(intent.permissions) || (intent.kind === 'ADMIT_PENDING' && !intent.active)) fail('invalid-command')
    normalized = {kind:intent.kind,role:intent.role,active:intent.active,permissions:[...intent.permissions].sort()}
  }
  return {
    actorUid:command.actorUid,subjectUid:command.subjectUid,mutationId:command.mutationId,
    expectedGrantRevision:command.expectedGrantRevision,intent:normalized
  }
}

// Provenance is a mandatory trusted-server argument, separate from the command.
// The operation UUID remains caller-stable for direct edits and request-stable
// for a future verified approval effect, but those two identities never share
// a document namespace. Approval decision revision is part of exact replay.
function parseProvenance(provenance,mutation) {
  if (mutation.intent.kind === 'DIRECT_EDIT' && exactKeys(provenance,['source']) &&
      provenance.source === 'DIRECT') return {source:'DIRECT'}
  if (['ADMIT_PENDING','APPROVE_PERMISSION_CHANGE'].includes(mutation.intent.kind) &&
      exactKeys(provenance,['source','requestId','decisionRevision']) &&
      provenance.source === 'APPROVAL' && provenance.requestId === mutation.mutationId &&
      Number.isSafeInteger(provenance.decisionRevision) && provenance.decisionRevision >= 2) {
    return {source:'APPROVAL',requestId:provenance.requestId,decisionRevision:provenance.decisionRevision}
  }
  fail('invalid-provenance')
}
function sameProvenance(actual,expected) {
  return exactKeys(actual,Object.keys(expected)) &&
    Object.keys(expected).every(key=>actual[key]===expected[key])
}

function currentRevision(member, allowRevisionlessTransition) {
  if (!Object.hasOwn(member,'grantRevision') && allowRevisionlessTransition === true) return 0
  const revision = member.grantRevision
  if (!revisionValid(revision) || revision === Number.MAX_SAFE_INTEGER) fail('invalid-revision')
  return revision
}

// A prepared grant is bound to this transaction callback and cannot be
// committed twice. The result is immutable so the caller cannot replace an
// approved union between preflight and the actual buffered writes.
function preparedGrant(result,replayed,write) {
  const immutable = Object.freeze({...result,permissions:Object.freeze([...result.permissions])})
  let committed = false
  return Object.freeze({result:immutable,replayed,commit(){
    if (committed) fail('already-committed')
    committed = true
    write(immutable)
    return immutable
  }})
}

/**
 * Read-only preflight for the shared grant writer. The caller owns this
 * transaction; never reuse a prepared result between transaction attempts.
 * Known stale errors may be handled before commit. After commit starts, any
 * failure must abort the entire transaction, never persist a partial effect.
 * Missing revision is allowed only with the explicit transition option.
 * Provenance/applicant evidence are trusted server inputs, never client data.
 */
export async function prepareGrantMutation(tx,shop,command,options={}) {
  const mutation = parseGrantMutation(command)
  if (!options || !Object.hasOwn(options,'provenance')) fail('invalid-provenance')
  const provenance = parseProvenance(options.provenance,mutation)
  const {actorUid,subjectUid,mutationId,expectedGrantRevision,intent} = mutation
  const isDelta = intent.kind === 'APPROVE_PERMISSION_CHANGE'
  const desired = isDelta
    ? {role:intent.role,active:true,permissions:[...intent.priorPermissions,...intent.permissionIds].sort()}
    : {role:intent.role,active:intent.active,permissions:intent.permissions}
  if (actorUid === subjectUid) fail('denied')
  const actorRef = shop.collection('members').doc(actorUid)
  const subjectRef = shop.collection('members').doc(subjectUid)
  const operationKey = provenance.source.toLowerCase()+'-'+mutationId
  const receiptRef = shop.collection('memberGrantOperations').doc(operationKey)
  const eventRef = shop.collection('memberGrantEvents').doc(operationKey)
  const [actorSnapshot,subjectSnapshot,receiptSnapshot,eventSnapshot] =
    await tx.getAll(actorRef,subjectRef,receiptRef,eventRef)
  const actor = actorSnapshot.data(), member = subjectSnapshot.data()
  if (actor?.active !== true || actor.role !== 'admin') fail('denied')
  const commandDigest = digest(['bikepart-member-grant-v1',provenance,mutation])
  if (receiptSnapshot.exists) {
    const receipt = receiptSnapshot.data()
    const event = eventSnapshot.data()
    // Do not replay a receipt whose audit evidence is missing or inconsistent.
    if (receipt?.commandDigest !== commandDigest) fail('mutation-id-conflict')
    if (!eventSnapshot.exists || event?.commandDigest !== commandDigest ||
        event.schemaVersion !== IAM_SCHEMA_VERSION || receipt.schemaVersion !== IAM_SCHEMA_VERSION ||
        !sameProvenance(event.provenance,provenance) || !sameProvenance(receipt.provenance,provenance) ||
        event.actorUid !== actorUid || event.subjectUid !== subjectUid || event.mutationId !== mutationId ||
        !exactKeys(receipt.result,['role','active','permissions','grantRevision']) ||
        receipt.result.role !== desired.role || receipt.result.active !== desired.active ||
        !grantIdsValid(receipt.result.permissions) ||
        digest(receipt.result.permissions) !== digest(desired.permissions) ||
        receipt.result.grantRevision !== expectedGrantRevision+1 ||
        !revisionValid(receipt.result.grantRevision) ||
        !event.result || digest(event.result) !== digest(receipt.result)) fail('invalid-receipt')
    return preparedGrant(receipt.result,true,()=>{})
  }
  if (eventSnapshot.exists) fail('mutation-id-conflict')
  if (!member || member.role === 'admin' || typeof member.active !== 'boolean' ||
      !grantIdsValid(member.permissions)) fail('denied')
  if (intent.kind === 'DIRECT_EDIT') {
    if (!editableRole(member.role) || member.role !== intent.role) fail('denied')
  } else if (isDelta) {
    if (member.active !== true || !editableRole(member.role)) fail('denied')
    if (member.role !== intent.role || digest([...member.permissions].sort()) !== digest(intent.priorPermissions)) fail('stale-grants')
  } else {
    const proof = options.trustedApplicantEvidence
    if (member.role !== 'pendingApproval' || member.active !== false || member.permissions.length !== 0 ||
        typeof member.email !== 'string' || member.email.length === 0 ||
        proof?.uid !== subjectUid || proof.emailVerified !== true || proof.disabled !== false || proof.email !== member.email) fail('denied')
  }
  const revision = currentRevision(member,options.allowRevisionlessTransition)
  if (revision !== expectedGrantRevision) fail('stale-revision')
  const before = {role:member.role,active:member.active,permissions:[...member.permissions].sort(),grantRevision:revision}
  if (before.role === desired.role && before.active === desired.active &&
      digest(before.permissions) === digest(desired.permissions)) fail('no-change')
  const result = {...desired,grantRevision:revision+1}
  return preparedGrant(result,false,immutable=>{
    const event = {schemaVersion:IAM_SCHEMA_VERSION,mutationId,actorUid,subjectUid,
      kind:intent.kind,provenance,commandDigest,before,result:immutable,recordedAt:Date.now()}
    tx.update(subjectRef,immutable)
    tx.create(eventRef,event)
    tx.create(receiptRef,{schemaVersion:IAM_SCHEMA_VERSION,provenance,commandDigest,result:immutable})
  })
}

/** Direct adapter convenience. Approval review may preflight first, then
 * commit the prepared grant and approval decision in the same transaction. */
export async function applyGrantMutation(tx,shop,command,options={}) {
  return (await prepareGrantMutation(tx,shop,command,options)).commit()
}
