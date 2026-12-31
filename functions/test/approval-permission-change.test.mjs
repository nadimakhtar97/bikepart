import test from 'node:test'
import assert from 'node:assert/strict'
import {parseApprovalCommand} from '../src/approval-command.mjs'
import {policyFor} from '../src/approval-policy.mjs'
const requestId='6a2c9914-a814-4e44-83fc-4e9118e22332'
const target={subjectUid:'owner1',role:'owner',priorPermissions:['receiveStock'],permissionIds:['readSales'],expectedGrantRevision:4}
const invalid=/approval-invalid/
test('permission change accepts only own requested known IDs and reason through dedicated command',()=>{
 const cmd={requestId,permissionIds:['receiveStock','readSales'],reason:' need access '}
 assert.deepEqual(parseApprovalCommand('createPermissionChange',cmd),{...cmd,permissionIds:['readSales','receiveStock'],reason:'need access'})
 for(const item of [{...cmd,subjectUid:'somebody'},{...cmd,permissionIds:[]},{...cmd,permissionIds:['readSales','readSales']},{...cmd,permissionIds:['unknown']}, {...cmd,permissionIds:['manageMembers']}])assert.throws(()=>parseApprovalCommand('createPermissionChange',item),invalid)
})
test('permission policy excludes inherited/current grants and permits only Admin review',()=>{
 const p=policyFor('PERMISSION_CHANGE',1)
 assert.deepEqual(p.parseTarget(target),target)
 assert.throws(()=>p.parseTarget({...target,permissionIds:['checkout']}),invalid)
 assert.throws(()=>p.parseTarget({...target,permissionIds:['receiveStock']}),invalid)
 assert.throws(()=>p.parseTarget({...target,role:'admin'}),invalid)
 assert.equal(p.mayReview({role:'admin',active:true,permissions:[]}),true)
 assert.equal(p.mayReview({role:'owner',active:true,permissions:[]}),false)
 assert.equal(p.mayReview({role:'admin',active:false,permissions:[]}),false)
})
