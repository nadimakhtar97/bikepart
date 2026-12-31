// INACTIVE SOURCE ONLY. No deployed callable or approval effect imports this module.
// Caller must first verify actor identity and resolve the shop on the server;
// the coordinated Rules cutover must disable all legacy grant writers.
import { createHash } from 'node:crypto'
import { isKnownPermission, IAM_SCHEMA_VERSION } from './permission-registry.mjs'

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
  if (!exactKeys(intent,['kind','role','active','permissions']) ||
      !['DIRECT_EDIT','ADMIT_PENDING'].includes(intent.kind) ||
      !editableRole(intent.role) || typeof intent.active !== 'boolean' ||
      !grantIdsValid(intent.permissions) || (intent.kind === 'ADMIT_PENDING' && !intent.active)) fail('invalid-command')
  return {
    actorUid:command.actorUid,subjectUid:command.subjectUid,mutationId:command.mutationId,
    expectedGrantRevision:command.expectedGrantRevision,
    intent:{kind:intent.kind,role:intent.role,active:intent.active,permissions:[...intent.permissions].sort()}
  }
}

// Provenance is a mandatory trusted-server argument, separate from the command.
// The operation UUID remains caller-stable for direct edits and request-stable
// for a future verified approval effect, but those two identities never share
// a document namespace. Approval decision revision is part of exact replay.
function parseProvenance(provenance,mutation) {
  if (mutation.intent.kind === 'DIRECT_EDIT' && exactKeys(provenance,['source']) &&
      provenance.source === 'DIRECT') return {source:'DIRECT'}
  if (mutation.intent.kind === 'ADMIT_PENDING' &&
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

/**
 * Shared grant-only writer for future server entrypoints. The caller owns the
 * transaction and must read other approval/command documents before invoking.
 * This helper does every read before writing and commits member, audit and
 * stable receipt together; it never opens a nested transaction or mutates stock.
 * Missing revision is permitted solely through the explicit transition option.
 * Trusted provenance is mandatory, is not part of the client command, and
 * determines both namespaces and command digest. Trusted applicant evidence
 * must come from verified server Auth, not input.
 */
export async function applyGrantMutation(tx,shop,command,options={}) {
  const mutation = parseGrantMutation(command)
  if (!options || !Object.hasOwn(options,'provenance')) fail('invalid-provenance')
  const provenance = parseProvenance(options.provenance,mutation)
  const {actorUid,subjectUid,mutationId,expectedGrantRevision,intent} = mutation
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
        receipt.result.role !== intent.role || receipt.result.active !== intent.active ||
        !grantIdsValid(receipt.result.permissions) ||
        digest(receipt.result.permissions) !== digest(intent.permissions) ||
        receipt.result.grantRevision !== expectedGrantRevision+1 ||
        !revisionValid(receipt.result.grantRevision) ||
        !event.result || digest(event.result) !== digest(receipt.result)) fail('invalid-receipt')
    return receipt.result
  }
  if (eventSnapshot.exists) fail('mutation-id-conflict')
  if (!member || member.role === 'admin' || typeof member.active !== 'boolean' ||
      !grantIdsValid(member.permissions)) fail('denied')
  if (intent.kind === 'DIRECT_EDIT') {
    if (!editableRole(member.role) || member.role !== intent.role) fail('denied')
  } else {
    const proof = options.trustedApplicantEvidence
    if (member.role !== 'pendingApproval' || member.active !== false || member.permissions.length !== 0 ||
        typeof member.email !== 'string' || member.email.length === 0 ||
        proof?.uid !== subjectUid || proof.emailVerified !== true || proof.disabled !== false || proof.email !== member.email) fail('denied')
  }
  const revision = currentRevision(member,options.allowRevisionlessTransition)
  if (revision !== expectedGrantRevision) fail('stale-revision')
  const before = {role:member.role,active:member.active,permissions:[...member.permissions].sort(),grantRevision:revision}
  if (before.role === intent.role && before.active === intent.active &&
      digest(before.permissions) === digest(intent.permissions)) fail('no-change')
  const result = {role:intent.role,active:intent.active,permissions:intent.permissions,grantRevision:revision+1}
  const event = {schemaVersion:IAM_SCHEMA_VERSION,mutationId,actorUid,subjectUid,
    kind:intent.kind,provenance,commandDigest,before,result,recordedAt:Date.now()}
  tx.update(subjectRef,result)
  tx.create(eventRef,event)
  tx.create(receiptRef,{schemaVersion:IAM_SCHEMA_VERSION,provenance,commandDigest,result})
  return result
}
