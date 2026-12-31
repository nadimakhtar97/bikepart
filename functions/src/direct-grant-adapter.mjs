// INACTIVE SOURCE ONLY. No Firebase onCall or runtime export. This injectable
// adapter is not a cutover switch: legacy Rules writers must first be denied
// and both stacks' activation reviewed before any live entrypoint imports it.
import {applyGrantMutation,parseGrantMutation} from './permission-grants.mjs'

const identifier = value => typeof value === 'string' && /^[A-Za-z0-9_-]{1,128}$/.test(value)
const exactKeys = (value,keys) => value && typeof value === 'object' && !Array.isArray(value) &&
  Object.keys(value).length === keys.length && keys.every(key => Object.hasOwn(value,key))
const fail = code => {throw Object.assign(new Error(code),{code})}

/** Exact command parser shared by the callable boundary before SDK init. */
export function parseDirectGrantCommand(data,actorUid){
  if (!exactKeys(data,['subjectUid','mutationId','expectedGrantRevision','role','active','permissions']) ||
      !identifier(actorUid) || !identifier(data.subjectUid)) fail('invalid-command')
  return parseGrantMutation({actorUid,subjectUid:data.subjectUid,
    mutationId:data.mutationId,expectedGrantRevision:data.expectedGrantRevision,
    intent:{kind:'DIRECT_EDIT',role:data.role,active:data.active,permissions:data.permissions}})
}

/**
 * Future direct Admin grant transport, with dependencies supplied only by the
 * reviewed server runtime. Never pass caller input as options. The protocol
 * gate is necessary but not sufficient for safe activation: the Rules cutover
 * and current server project/shop bindings must independently be verified.
 */
export async function runDirectGrantCommand(options, data) {
  if (!exactKeys(data,['subjectUid','mutationId','expectedGrantRevision','role','active','permissions'])) fail('invalid-command')
  const {config,auth,db,idToken,expectedAuthenticatedUid} = options ?? {}
  if (config?.grantWriterProtocol !== 1 ||
      !identifier(config.projectId) || !identifier(config.shopId) ||
      auth?.app?.options?.projectId !== config.projectId ||
      !identifier(expectedAuthenticatedUid) || !identifier(data.subjectUid) ||
      typeof idToken !== 'string' || idToken.length < 1 || idToken.length > 8192 ||
      /\s/.test(idToken) ||
      (config.allowRevisionlessTransition !== undefined && typeof config.allowRevisionlessTransition !== 'boolean')) fail('denied')
  // Firestore's public getters bind the same explicitly selected default DB.
  // A missing or unresolved project is denied, never inferred from client data.
  try {
    if (db?.projectId !== config.projectId || db.databaseId !== '(default)') fail('denied')
  } catch {fail('denied')}
  const command = parseDirectGrantCommand(data,expectedAuthenticatedUid)
  let decoded
  try {decoded=await auth.verifyIdToken(idToken,true)} catch {fail('denied')}
  if (decoded?.uid !== expectedAuthenticatedUid || decoded?.aud !== config.projectId) fail('denied')
  const shop=db.doc('shops/'+config.shopId)
  return db.runTransaction(tx=>applyGrantMutation(tx,shop,command,{
    provenance:{source:'DIRECT'},allowRevisionlessTransition:config.allowRevisionlessTransition === true
  }))
}
