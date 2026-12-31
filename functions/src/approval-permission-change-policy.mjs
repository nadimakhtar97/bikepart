// Typed own permission additions. Current grant/role/revision are server-owned
// immutable request evidence; no requester-provided subject, role or revision.
import {approvalError,exactApprovalShape} from './approval-policy.mjs'
import {requireAuthorityScope} from './primary-checkout-authority.mjs'
import {isKnownPermission,isRequestablePermission,mayGrantPermission,allowsPermission} from './permission-registry.mjs'
const uid=value=>typeof value==='string'&&/^[A-Za-z0-9_-]{1,128}$/.test(value)
const editableRole=role=>role==='owner'||role==='staff'
const revision=value=>Number.isSafeInteger(value)&&value>=0&&value<Number.MAX_SAFE_INTEGER
export function parsePermissionIds(ids,{requested=false}={}){
  if(!Array.isArray(ids)||ids.length>50||new Set(ids).size!==ids.length||
    !ids.every(id=>isKnownPermission(id)&&(!requested||isRequestablePermission(id)&&mayGrantPermission('admin',id)))||
    requested&&ids.length===0)approvalError('invalid')
  return [...ids].sort()
}
export function verifiedGrantRevision(member,allowRevisionlessTransition=false){
  if(member&& !Object.hasOwn(member,'grantRevision')&&allowRevisionlessTransition===true)return 0
  if(!revision(member?.grantRevision)||member.grantRevision===0)approvalError('denied')
  return member.grantRevision
}
export function parsePermissionChangeTarget(target){
  if(!exactApprovalShape(target,['subjectUid','role','priorPermissions','permissionIds','expectedGrantRevision'])||
    !uid(target.subjectUid)||!editableRole(target.role)||!revision(target.expectedGrantRevision))approvalError('invalid')
  const priorPermissions=parsePermissionIds(target.priorPermissions),permissionIds=parsePermissionIds(target.permissionIds,{requested:true})
  if(permissionIds.some(id=>allowsPermission({active:true,role:target.role,permissions:priorPermissions},id)))approvalError('invalid')
  return {subjectUid:target.subjectUid,role:target.role,priorPermissions,permissionIds,expectedGrantRevision:target.expectedGrantRevision}
}
export function permissionChangeTarget(member,subjectUid,permissionIds,allowRevisionlessTransition){
  if(member?.active!==true||!editableRole(member.role)||!uid(subjectUid))approvalError('denied')
  let priorPermissions
  try{priorPermissions=parsePermissionIds(member.permissions)}catch{approvalError('denied')}
  return parsePermissionChangeTarget({subjectUid,role:member.role,priorPermissions,permissionIds,
    expectedGrantRevision:verifiedGrantRevision(member,allowRevisionlessTransition)})
}
export function requirePermissionChangeContext(request,context,requesterUid,member){
  try{requireAuthorityScope(context.config,context.live,request.scope)}
  catch(error){approvalError(error?.message==='authority-session-changed'?'stale':'denied')}
  const target=parsePermissionChangeTarget(request.target)
  if(target.subjectUid!==requesterUid||member?.active!==true||!editableRole(member.role))approvalError('denied')
  let grantRevision,priorPermissions
  try{grantRevision=verifiedGrantRevision(member,context.allowRevisionlessTransition);priorPermissions=parsePermissionIds(member.permissions)}
  catch{approvalError('denied')}
  if(member.role!==target.role||grantRevision!==target.expectedGrantRevision||
    JSON.stringify(priorPermissions)!==JSON.stringify(target.priorPermissions))approvalError('stale')
}
