import assert from 'node:assert/strict'
import { test } from 'node:test'
import { memoryStore } from './memory-store.mjs'
import {
  isPendingSignup,
  notifyAdminsOfPendingMember,
  pendingReviewMessage,
} from '../src/member-alerts.mjs'

// Purpose-built fake Firestore over memoryStore rows: adds the collection
// query and devices subcollection surface member-alerts uses. FieldValue
// sentinels (serverTimestamp) are stored opaquely; reads-before-writes is
// asserted inside runTransaction like memoryStore does.
function fakeFirestore() {
  const store = memoryStore()
  const rows = store.rows
  const clone = (value) => {
    if (value === null || typeof value !== 'object') return value
    if (Array.isArray(value)) return value.map(clone)
    const proto = Object.getPrototypeOf(value)
    if (proto !== Object.prototype && proto !== null) return value
    return Object.fromEntries(Object.entries(value).map(([k, v]) => [k, clone(v)]))
  }
  const snapshot = (path) => ({
    ref: makeRef(path),
    exists: rows.has(path),
    data: () => clone(rows.get(path)),
  })
  function makeRef(path) {
    return {
      path,
      id: path.slice(path.lastIndexOf('/') + 1),
      collection: (name) => makeCollection(`${path}/${name}`),
      delete: async () => { rows.delete(path) },
    }
  }
  function collectionDocs(path, field, op, value) {
    assert.equal(op, '==')
    const docs = []
    for (const p of rows.keys()) {
      if (!p.startsWith(`${path}/`)) continue
      const rest = p.slice(path.length + 1)
      if (rest.includes('/')) continue
      if (field && rows.get(p)[field] !== value) continue
      docs.push({ id: rest, ref: makeRef(p), data: () => clone(rows.get(p)) })
    }
    return { docs }
  }
  function makeCollection(path) {
    return {
      path,
      doc: (key) => makeRef(`${path}/${key}`),
      where: (field, op, value) => ({ get: async () => collectionDocs(path, field, op, value) }),
      get: async () => collectionDocs(path, null, '==', null),
    }
  }
  const db = {
    doc: (path) => makeRef(path),
    collection: (path) => makeCollection(path),
    async runTransaction(action) {
      const writes = []
      const result = await action({
        get: async (ref) => {
          assert.equal(writes.length, 0, 'all reads must precede writes')
          return snapshot(ref.path)
        },
        update: (ref, data) => writes.push(() => {
          assert.ok(rows.has(ref.path))
          rows.set(ref.path, { ...rows.get(ref.path), ...clone(data) })
        }),
      })
      for (const write of writes) write()
      return result
    },
  }
  return { db, rows }
}

const memberPath = (shopId, uid) => `shops/${shopId}/members/${uid}`
const devicePath = (shopId, uid, token) => `${memberPath(shopId, uid)}/devices/${token}`
function seedMember(rows, shopId, uid, data) { rows.set(memberPath(shopId, uid), data) }
function seedDevice(rows, shopId, uid, token) { rows.set(devicePath(shopId, uid, token), { updatedAt: 'ts' }) }
function pendingMember(overrides = {}) {
  return {
    active: false, role: 'pendingApproval', permissions: [],
    displayName: 'Synthetic Pending', phone: '+919876543210',
    email: 'pending@example.com', createdAt: 'ts', ...overrides,
  }
}
function fanoutShop() {
  const { db, rows } = fakeFirestore()
  const shopId = 'shop1'
  seedMember(rows, shopId, 'a1', { active: true, role: 'admin', permissions: [] })
  seedDevice(rows, shopId, 'a1', 'tokA1a')
  seedDevice(rows, shopId, 'a1', 'tokA1b')
  seedMember(rows, shopId, 'a2', { active: false, role: 'admin', permissions: [] })
  seedDevice(rows, shopId, 'a2', 'tokA2')
  seedMember(rows, shopId, 's1', { active: true, role: 'staff', permissions: [] })
  seedDevice(rows, shopId, 's1', 'tokStaff')
  seedMember(rows, shopId, 'p1', pendingMember())
  return { db, rows, shopId }
}
function fakeMessaging(failByToken = {}) {
  const calls = []
  return {
    calls,
    sendEach: async (messages) => {
      calls.push(messages)
      return {
        responses: messages.map((m) => failByToken[m.token]
          ? { success: false, error: { code: failByToken[m.token] } }
          : { success: true }),
      }
    },
  }
}

test('pendingReviewMessageShape', () => {
  assert.deepEqual(pendingReviewMessage('tok', 'p1'), {
    token: 'tok',
    data: { type: 'PENDING_MEMBER_REVIEW', pendingUid: 'p1' },
    notification: {
      title: 'New member awaiting approval',
      body: 'Open BikePart to review the access request.',
    },
    android: {
      priority: 'high',
      notification: { channelId: 'member_alerts' },
    },
  })
})

test('pendingApprovalTriggersAdminFanout', async () => {
  const { db, rows, shopId } = fanoutShop()
  const messaging = fakeMessaging()
  const result = await notifyAdminsOfPendingMember(db, messaging, shopId, 'p1')
  assert.deepEqual(result, { sent: 2, pruned: 0 })
  assert.equal(messaging.calls.length, 1)
  const messages = messaging.calls[0]
  assert.equal(messages.length, 2)
  assert.deepEqual(messages.map((m) => m.token).sort(), ['tokA1a', 'tokA1b'])
  for (const m of messages) {
    assert.equal(m.data.type, 'PENDING_MEMBER_REVIEW')
    assert.equal(m.data.pendingUid, 'p1')
    assert.equal(m.notification.body, 'Open BikePart to review the access request.')
  }
  const serialized = JSON.stringify(messages)
  assert.ok(!serialized.includes('+919876543210'), 'phone must not be sent')
  assert.ok(!serialized.includes('Synthetic Pending'), 'name must not be sent')
  assert.ok(!serialized.includes('pending@example.com'), 'email must not be sent')
  assert.ok(rows.get(memberPath(shopId, 'p1')).alertSentAt)
})

test('nonPendingRolesSendNothing', () => {
  assert.equal(isPendingSignup({ role: 'pendingApproval' }), true)
  assert.equal(isPendingSignup({ role: 'staff' }), false)
  assert.equal(isPendingSignup({ role: 'admin' }), false)
  assert.equal(isPendingSignup({ role: 'owner' }), false)
  assert.equal(isPendingSignup({}), false)
  assert.equal(isPendingSignup(undefined), false)
  assert.equal(isPendingSignup(null), false)
})

test('staleTokensArePrunedNotRetried', async () => {
  const { db, rows } = fakeFirestore()
  const shopId = 'shop1'
  seedMember(rows, shopId, 'a1', { active: true, role: 'admin', permissions: [] })
  seedDevice(rows, shopId, 'a1', 'tokGood')
  seedDevice(rows, shopId, 'a1', 'tokStale')
  seedMember(rows, shopId, 'p1', pendingMember())
  const messaging = fakeMessaging({ tokStale: 'messaging/registration-token-not-registered' })
  const result = await notifyAdminsOfPendingMember(db, messaging, shopId, 'p1')
  assert.deepEqual(result, { sent: 1, pruned: 1 })
  assert.equal(rows.has(devicePath(shopId, 'a1', 'tokStale')), false)
  assert.equal(rows.has(devicePath(shopId, 'a1', 'tokGood')), true)
})

test('invalidArgumentTokensArePruned', async () => {
  const { db, rows } = fakeFirestore()
  const shopId = 'shop1'
  seedMember(rows, shopId, 'a1', { active: true, role: 'admin', permissions: [] })
  seedDevice(rows, shopId, 'a1', 'tokBad')
  seedMember(rows, shopId, 'p1', pendingMember())
  const messaging = fakeMessaging({ tokBad: 'messaging/invalid-argument' })
  const result = await notifyAdminsOfPendingMember(db, messaging, shopId, 'p1')
  assert.deepEqual(result, { sent: 0, pruned: 1 })
  assert.equal(rows.has(devicePath(shopId, 'a1', 'tokBad')), false)
})

test('transientSendErrorsKeepDeviceDoc', async () => {
  const { db, rows } = fakeFirestore()
  const shopId = 'shop1'
  seedMember(rows, shopId, 'a1', { active: true, role: 'admin', permissions: [] })
  seedDevice(rows, shopId, 'a1', 'tokSlow')
  seedMember(rows, shopId, 'p1', pendingMember())
  const messaging = fakeMessaging({ tokSlow: 'messaging/internal-error' })
  const result = await notifyAdminsOfPendingMember(db, messaging, shopId, 'p1')
  assert.deepEqual(result, { sent: 0, pruned: 0 })
  assert.equal(rows.has(devicePath(shopId, 'a1', 'tokSlow')), true)
})

test('secondInvocationIsDeduped', async () => {
  const { db, shopId } = fanoutShop()
  const messaging = fakeMessaging()
  const first = await notifyAdminsOfPendingMember(db, messaging, shopId, 'p1')
  assert.deepEqual(first, { sent: 2, pruned: 0 })
  const second = await notifyAdminsOfPendingMember(db, messaging, shopId, 'p1')
  assert.deepEqual(second, { sent: 0, pruned: 0 })
  assert.equal(messaging.calls.length, 1)
})

test('missingPendingMemberSendsNothing', async () => {
  const { db, shopId } = fanoutShop()
  const messaging = fakeMessaging()
  const result = await notifyAdminsOfPendingMember(db, messaging, shopId, 'ghost')
  assert.deepEqual(result, { sent: 0, pruned: 0 })
  assert.equal(messaging.calls.length, 0)
})

test('noDevicesNoCrash', async () => {
  const { db, rows } = fakeFirestore()
  const shopId = 'shop1'
  seedMember(rows, shopId, 'a1', { active: true, role: 'admin', permissions: [] })
  seedMember(rows, shopId, 'p1', pendingMember())
  const messaging = fakeMessaging()
  const result = await notifyAdminsOfPendingMember(db, messaging, shopId, 'p1')
  assert.deepEqual(result, { sent: 0, pruned: 0 })
  assert.equal(messaging.calls.length, 0)
})

test('sendEachThrowLeavesMarkerUnsetAndRetryResends', async () => {
  const { db, rows, shopId } = fanoutShop()
  const calls = []
  const flakyMessaging = {
    sendEach: async (messages) => {
      calls.push(messages)
      if (calls.length === 1) throw new Error('transient send failure')
      return { responses: messages.map(() => ({ success: true })) }
    },
  }
  await assert.rejects(
    notifyAdminsOfPendingMember(db, flakyMessaging, shopId, 'p1'),
    /transient send failure/,
  )
  assert.equal(rows.get(memberPath(shopId, 'p1')).alertSentAt, undefined)
  const second = await notifyAdminsOfPendingMember(db, flakyMessaging, shopId, 'p1')
  assert.deepEqual(second, { sent: 2, pruned: 0 })
  assert.equal(calls.length, 2)
  assert.ok(rows.get(memberPath(shopId, 'p1')).alertSentAt)
})

test('zeroTargetsLeavesMarkerUnsetAndLaterInvocationSends', async () => {
  const { db, rows } = fakeFirestore()
  const shopId = 'shop1'
  seedMember(rows, shopId, 'a1', { active: true, role: 'admin', permissions: [] })
  seedMember(rows, shopId, 'p1', pendingMember())
  const messaging = fakeMessaging()
  const first = await notifyAdminsOfPendingMember(db, messaging, shopId, 'p1')
  assert.deepEqual(first, { sent: 0, pruned: 0 })
  assert.equal(messaging.calls.length, 0)
  assert.equal(rows.get(memberPath(shopId, 'p1')).alertSentAt, undefined)
  seedDevice(rows, shopId, 'a1', 'tokLate')
  const second = await notifyAdminsOfPendingMember(db, messaging, shopId, 'p1')
  assert.deepEqual(second, { sent: 1, pruned: 0 })
  assert.equal(messaging.calls.length, 1)
  assert.ok(rows.get(memberPath(shopId, 'p1')).alertSentAt)
})

test('approvedBeforeFunctionRunsSendsNothingAndSetsNoMarker', async () => {
  const { db, rows } = fakeFirestore()
  const shopId = 'shop1'
  seedMember(rows, shopId, 'a1', { active: true, role: 'admin', permissions: [] })
  seedDevice(rows, shopId, 'a1', 'tokA1a')
  seedMember(rows, shopId, 'p1', pendingMember({ active: true, role: 'staff' }))
  const messaging = fakeMessaging()
  const result = await notifyAdminsOfPendingMember(db, messaging, shopId, 'p1')
  assert.deepEqual(result, { sent: 0, pruned: 0 })
  assert.equal(messaging.calls.length, 0)
  assert.equal(rows.get(memberPath(shopId, 'p1')).alertSentAt, undefined)
})

// Characterize the legacy exposure until retirement. These rows model possible
// states after sign-out or account switch. No Auth or provider is involved.
test('legacy targeting follows the retained admin row even when staff also registers the token', async () => {
  for (const [scenario, active, retained, staffCopy, expected] of [
    ['signed out, admin row remains', true, true, false, 1],
    ['switched to staff, both rows remain', true, true, true, 1],
    ['admin deactivated before selection', false, true, true, 0],
    ['old device removed before selection', true, false, true, 0],
  ]) {
    const { db, rows } = fakeFirestore()
    const messaging = fakeMessaging()
    const shop = 'synthetic-shop'
    seedMember(rows, shop, 'a', { active, role: 'admin' })
    seedMember(rows, shop, 'b', { active: true, role: 'staff' })
    seedMember(rows, shop, 'request', { role: 'pendingApproval' })
    if (retained) seedDevice(rows, shop, 'a', 'shared-phone')
    if (staffCopy) seedDevice(rows, shop, 'b', 'shared-phone')

    await notifyAdminsOfPendingMember(db, messaging, shop, 'request')
    assert.equal(messaging.calls.length, expected, scenario)
    if (expected) {
      assert.deepEqual(messaging.calls[0].map(message => message.token), ['shared-phone'], scenario)
      const [message] = messaging.calls[0]
      assert.ok(message.notification, scenario)
      assert.equal(message.data.pendingUid, 'request', scenario)
      assert.ok(rows.has(devicePath(shop, 'a', 'shared-phone')), scenario)
    }
  }
})
