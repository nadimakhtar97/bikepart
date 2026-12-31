// Trusted, source-only compatibility preparation. No callable, executable
// CLI, deployment credentials or cloud runtime imports this helper. An
// independently approved operator must verify unconditional Rules cutover
// and review each exact dry-run snapshot before applying any real data.
import { createHash } from 'node:crypto'
import { isKnownPermission, IAM_SCHEMA_VERSION } from './permission-registry.mjs'

const validUid = uid => typeof uid === 'string' && /^[A-Za-z0-9_-]{1,128}$/.test(uid)
const validRevision = value => Number.isSafeInteger(value) && value > 0 && value < Number.MAX_SAFE_INTEGER
const validGrants = ids => Array.isArray(ids) && ids.length === new Set(ids).size && Array.from(ids).every(isKnownPermission)
const exactKeys = (value, keys) => value && typeof value === 'object' && !Array.isArray(value) &&
  Object.keys(value).length === keys.length && keys.every(key => Object.hasOwn(value,key))
const fail = code => { throw Object.assign(new Error(code), {code}) }
const shape = member => ({role:member.role,active:member.active,permissions:[...member.permissions]})
const sameShape = (a,b) => a.role===b.role && a.active===b.active &&
  a.permissions.length===b.permissions.length && a.permissions.every((id,index)=>id===b.permissions[index])
function versionOf(timestamp){
  const seconds=timestamp?.seconds,nanoseconds=timestamp?.nanoseconds
  if(!Number.isSafeInteger(seconds)||!Number.isInteger(nanoseconds)||nanoseconds<0||nanoseconds>=1e9)fail('invalid-read-version')
  return {seconds,nanoseconds}
}
const sameVersion=(a,b)=>a.seconds===b.seconds&&a.nanoseconds===b.nanoseconds

/** Read-only classification. Never normalize unknown/duplicate permissions,
 * change effective grants, promote/demote users, or initialize a pending user. */
export function classifyMembershipRevision(member){
  if(!member||typeof member.active!=='boolean'||!validGrants(member.permissions))return 'BLOCKED'
  const hasRevision=Object.hasOwn(member,'grantRevision')
  if(hasRevision&&!validRevision(member.grantRevision))return 'BLOCKED'
  if(member.role==='admin')return 'PROTECTED_ADMIN'
  if(member.role==='pendingApproval')return !hasRevision&&member.active===false&&member.permissions.length===0?'PENDING':'BLOCKED'
  if(member.role!=='owner'&&member.role!=='staff')return 'BLOCKED'
  return hasRevision?'CURRENT':'INITIALIZE'
}

/** A dry-run plan is bound to an exact server-read document and its version.
 * No private profile fields are copied. Preserve stored grant ordering too. */
export function planMembershipRevision(snapshot){
  const uid=snapshot?.id,memberPath=snapshot?.ref?.path,member=snapshot?.data?.()
  if(!snapshot?.exists||!validUid(uid)||typeof memberPath!=='string'||
    !/^shops\/[A-Za-z0-9_-]{1,128}\/members\/[A-Za-z0-9_-]{1,128}$/.test(memberPath)||
    !memberPath.endsWith('/'+uid)||classifyMembershipRevision(member)!=='INITIALIZE')fail('not-initializable')
  return {schemaVersion:IAM_SCHEMA_VERSION,uid,memberPath,readVersion:versionOf(snapshot.updateTime),before:shape(member),grantRevision:1}
}
function validatedPlan(plan,shop){
  if(!exactKeys(plan,['schemaVersion','uid','memberPath','readVersion','before','grantRevision'])||
    plan.schemaVersion!==IAM_SCHEMA_VERSION||plan.grantRevision!==1||!validUid(plan.uid)||
    !exactKeys(plan.readVersion,['seconds','nanoseconds'])||!exactKeys(plan.before,['role','active','permissions'])||
    classifyMembershipRevision(plan.before)!=='INITIALIZE'||typeof shop?.path!=='string'||
    !/^shops\/[A-Za-z0-9_-]{1,128}$/.test(shop.path)||plan.memberPath!==`${shop.path}/members/${plan.uid}`)fail('invalid-plan')
  return {schemaVersion:IAM_SCHEMA_VERSION,uid:plan.uid,memberPath:plan.memberPath,
    readVersion:versionOf(plan.readVersion),before:shape(plan.before),grantRevision:1}
}

/** Local synthetic tests demonstrate the transaction, not hosted approval.
 * The caller must provide trusted deployment evidence, never device input.
 * One immutable audit receipt plus metadata-only write in the same tx. */
export async function initializeMembershipRevision(tx,shop,reviewedPlan,options){
  if(!exactKeys(options,['protocol','rulesCutoverVerified'])||options.protocol!==1||options.rulesCutoverVerified!==true)fail('transition-denied')
  const plan=validatedPlan(reviewedPlan,shop)
  const planDigest=createHash('sha256').update(JSON.stringify(['bikepart-membership-revision-initialization-v1',plan])).digest('hex')
  const memberRef=shop.collection('members').doc(plan.uid)
  const auditRef=shop.collection('memberGrantRevisionInitializations').doc(plan.uid)
  const [snapshot,audit]=await tx.getAll(memberRef,auditRef)
  if(audit.exists){
    const record=audit.data()
    if(!exactKeys(record,['schemaVersion','planDigest','grantRevision'])||record.schemaVersion!==IAM_SCHEMA_VERSION||
      record.planDigest!==planDigest||record.grantRevision!==1||!snapshot.exists||!validRevision(snapshot.data()?.grantRevision))fail('stale-review')
    return {grantRevision:1,replayed:true}
  }
  const member=snapshot.data()
  if(!snapshot.exists||classifyMembershipRevision(member)!=='INITIALIZE'||
    !sameShape(plan.before,shape(member))||!sameVersion(plan.readVersion,versionOf(snapshot.updateTime)))fail('stale-review')
  tx.update(memberRef,{grantRevision:1})
  tx.create(auditRef,{schemaVersion:IAM_SCHEMA_VERSION,planDigest,grantRevision:1})
  return {grantRevision:1,replayed:false}
}
