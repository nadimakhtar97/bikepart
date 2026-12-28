import test from 'node:test'
import assert from 'node:assert/strict'
import { readDriveQuota,selectManagedPhotoAccount } from '../src/managed-photo-capacity.mjs'
const sampleTime=1000
const account=(accountKey,extra={})=>({accountKey,enabled:true,reconnectRequired:false,
  quota:{limitBytes:'2000000',usageBytes:'1000000'},sampleAt:sampleTime,
  headroomBytes:'100000',budgetBytes:'1500000',committedBytes:'200000',
  sampleCommittedBytes:'100000',reservedBytes:'0',...extra})
test('Drive quota is exact bounded decimal, missing limit is unknown not infinite',()=>{
  assert.deepEqual(readDriveQuota({storageQuota:{limit:'15000000000',usage:'1000000000'}}),{limitBytes:'15000000000',usageBytes:'1000000000'})
  assert.equal(readDriveQuota({storageQuota:{usage:'100'}}),null)
  assert.equal(readDriveQuota({storageQuota:{limit:'1e10',usage:'0'}}),null)
  assert.equal(readDriveQuota({storageQuota:{limit:100,usage:'0'}}),null)
})
test('first configured account chosen with headroom, reservations, and unobserved committed bytes',()=>{
  const accounts=[account('primary'),account('secondary')]
  assert.deepEqual(selectManagedPhotoAccount(accounts,500000,1001),{status:'selected',accountKey:'primary',availableBytes:'800000'})
  accounts[0].reservedBytes='350000'
  assert.deepEqual(selectManagedPhotoAccount(accounts,500000,1001),{status:'selected',accountKey:'secondary',availableBytes:'800000'})
})
test('never choose disabled, revoked, stale/unknown or overbudget accounts; distinguish blocked reasons',()=>{
  assert.equal(selectManagedPhotoAccount([account('primary',{reservedBytes:'900000'}),account('secondary',{budgetBytes:'200000'})],1,1001).status,'capacity-exhausted')
  assert.equal(selectManagedPhotoAccount([account('primary',{quota:null}),account('secondary',{budgetBytes:'200000'})],1,1001).status,'retry')
  assert.equal(selectManagedPhotoAccount([account('primary',{quota:null}),account('secondary')],1,1001).status,'retry')
  assert.equal(selectManagedPhotoAccount([account('primary',{reconnectRequired:true}),account('secondary',{enabled:false})],1,1001).status,'reconnect-required')
  assert.equal(selectManagedPhotoAccount([account('primary')],1,sampleTime+300001).status,'retry')
  assert.throws(()=>selectManagedPhotoAccount([account('a'),account('a')],1,1001))
})
test('exact large budget and over-quota values clamp safely',()=>{
  const result=selectManagedPhotoAccount([account('primary',{quota:{limitBytes:'9223372036854775807',usageBytes:'9223372036854774807'},headroomBytes:'100',budgetBytes:'9223372036854775807',committedBytes:'0',sampleCommittedBytes:'0'})],900,1001)
  assert.deepEqual(result,{status:'selected',accountKey:'primary',availableBytes:'900'})
  assert.equal(selectManagedPhotoAccount([account('primary',{quota:{limitBytes:'1',usageBytes:'2'}})],1,1001).status,'capacity-exhausted')
})
