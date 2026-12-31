import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { before, test } from 'node:test'

const project = 'demo-bikepart-permissions'
const shop = 'shops/test-shop'
const host = process.env.FIRESTORE_EMULATOR_HOST
assert.match(host ?? '', /^(localhost|127\.0\.0\.1):\d+$/, 'Run against a local Firestore emulator')
const database = `http://${host}/v1/projects/${project}/databases/(default)/documents`

const base64Json = (value) => Buffer.from(JSON.stringify(value)).toString('base64url')
const membership = (role, permissions = [], active = true) => ({ active, role, permissions })
const member = (uid) => `members/${uid}`

function emulatorUser(uid, email = `${uid}@example.com`, emailVerified = true) {
  const now = Math.floor(Date.now() / 1000)
  return `${base64Json({ alg: 'none', typ: 'JWT' })}.${base64Json({
    aud: project, iss: `https://securetoken.google.com/${project}`, sub: uid, user_id: uid,
    iat: now, exp: now + 3600, auth_time: now, email, email_verified: emailVerified,
    firebase: { sign_in_provider: 'custom', email },
  })}.`
}

function firestoreValue(value) {
  if (value instanceof Date) return { timestampValue: value.toISOString() }
  if (typeof value === 'boolean') return { booleanValue: value }
  if (typeof value === 'number') return { integerValue: value.toString() }
  if (typeof value === 'string') return { stringValue: value }
  if (Array.isArray(value)) return { arrayValue: { values: value.map(firestoreValue) } }
  return { mapValue: { fields: firestoreFields(value) } }
}

function firestoreFields(data) {
  return Object.fromEntries(Object.entries(data).map(([field, value]) => [field, firestoreValue(value)]))
}

async function request(uid, path, data, expected = 200) {
  // The emulator's administrative token seeds fixtures. Every assertion uses a test account.
  const token = uid === null ? 'owner' : emulatorUser(uid)
  const response = await fetch(`${database}/${shop}${path && '/'}${path}`, {
    method: data === undefined ? 'GET' : 'PATCH',
    headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
    body: data === undefined ? undefined : JSON.stringify({ fields: firestoreFields(data) }),
    signal: AbortSignal.timeout(10_000),
  })
  const body = await response.text()
  assert.equal(response.status, expected, `${uid ?? 'seed'} ${path}: ${body}`)
  return JSON.parse(body)
}

const read = (uid, path) => request(uid, path)
const denied = (uid, path, data) => request(uid, path, data, 403)
const write = (uid, path, data) => request(uid, path, data)
// The test-only privileged seed models a server-authorized final membership.
// Every such fixture first proves the obsolete client writer is now denied.
async function serverGrantFixture(uid, data) {
  await denied('admin', member(uid), data)
  await write(null, member(uid), data)
}
const operation = (actorUid, kind) => ({ actorUid, kind, deviceId: 'check-phone', payload: {} })

// DELETE helper for the devices subcollection (self/admin cleanup).
async function remove(uid, path, expected = 200) {
  const token = uid === null ? 'owner' : emulatorUser(uid)
  const response = await fetch(`${database}/${shop}/${path}`, {
    method: 'DELETE',
    headers: { Authorization: `Bearer ${token}` },
    signal: AbortSignal.timeout(10_000),
  })
  const body = await response.text()
  assert.equal(response.status, expected, `${uid} DELETE ${path}: ${body}`)
}

before(async () => {
  const response = await fetch(`http://${host}/emulator/v1/projects/${project}/databases/(default)/documents`, {
    method: 'DELETE', signal: AbortSignal.timeout(10_000),
  })
  assert.equal(response.status, 200)
  await Promise.all([
    write(null, '', {}),
    write(null, member('admin'), membership('admin')),
    write(null, member('owner'), membership('owner')),
    write(null, member('staff'), membership('staff')),
    write(null, member('inactive'), membership('staff', ['readSales', 'checkout'], false)),
    write(null, member('pending'), {
      active: false, role: 'pendingApproval', permissions: [],
      displayName: 'Synthetic Pending', phone: '+919876543210',
      email: 'pending@example.com', createdAt: new Date('2026-01-02T03:04:05.000Z'),
    }),
    write(null, 'members/admin/devices/adminTok', { updatedAt: new Date() }),
    write(null, 'sync/live', { datasetId: 'test-dataset', epoch: '00000000-0000-4000-8000-000000000001', state: 'active', schemaVersion: 2, minimumClientProtocol: 2 }),
    write(null, 'privateProducts/part', { buyingPriceRupees: 65 }),
    write(null, 'sales/admin-receipt', { actorUid: 'admin', cashRupees: 100 }),
    write(null, 'sales/owner-receipt', { actorUid: 'owner', cashRupees: 100 }),
  ])
})

test('sensitive documents enforce the active role and specific read grants', async () => {
  for (const uid of ['admin', 'owner', 'staff', 'inactive', 'non-member']) {
    await denied(uid, 'catalog/part')
  }
  for (const uid of ['inactive', 'non-member']) {
    await denied(uid, 'sales/admin-receipt')
  }
  await read('admin', 'privateProducts/part')
  await denied('owner', 'privateProducts/part')
  await denied('staff', 'privateProducts/part')
  await denied('owner', 'sales/owner-receipt')
  await denied('owner', 'sales/admin-receipt')
  await denied('staff', 'sales/admin-receipt')
  await denied('staff', 'members')
  await read('admin', 'members')
})

test('IAM registry preserves actual rule decisions for every valid role and grant subset', async () => {
  const ids = ['editProducts', 'receiveStock', 'correctStock', 'checkout', 'readSales']
  const roles = ['admin', 'owner', 'staff', 'pendingApproval']
  const epoch = '00000000-0000-4000-8000-000000000001'
  const absentRequest = `liveGenerations/${epoch}/requests/10000000-0000-4000-8000-000000000001`
  const contact = `liveGenerations/${epoch}/customerContacts/iam-fixture`
  await write(null, contact, { name: 'Synthetic contact' })
  const cases = roles.flatMap(role => [true, false].flatMap(active =>
    Array.from({ length: 32 }, (_, mask) => ({
      uid: `iam-${role}-${active}-${mask}`, role, active,
      grants: ids.filter((_, index) => (mask & (1 << index)) !== 0),
    }))))

  // Bounded concurrent REST requests exercise actual compiled Rules, not a model.
  for (let start = 0; start < cases.length; start += 8) {
    await Promise.all(cases.slice(start, start + 8).map(async ({ uid, role, active, grants }) => {
      // Every former Admin direct-write combination is denied. Persisted
      // server-authorized/malformed historical fixtures retain read semantics.
      await serverGrantFixture(uid, membership(role, grants, active))
      const canEnter = active && role !== 'pendingApproval'
      const canCheckout = canEnter && (role === 'admin' || role === 'owner' || grants.includes('checkout'))
      const canEdit = canEnter && (role === 'admin' || grants.includes('editProducts'))
      await request(uid, 'sync/live', undefined, canEnter ? 200 : 403)
      await request(uid, contact, undefined, canCheckout ? 200 : 403)
      await request(uid, absentRequest, undefined, canEdit ? 404 : 403)
    }))
  }

  // Receiving, correction and sales grants must not introduce a direct stock/receipt writer.
  for (const role of roles) {
    const uid = `iam-${role}-true-31`
    await denied(uid, 'stockBalances/iam-stock', { onHand: 99 })
    await denied(uid, 'sales/iam-receipt', { actorUid: uid, cashRupees: 100 })
    await denied(uid, 'checkoutAuthority/current', { active: true })
    await denied(uid, 'stockBalances/iam-stock')
    await denied(uid, 'sales/iam-receipt')
  }
})

test('IAM registry denies legacy direct grants and preserves historical stored default behavior', async () => {
  const epoch = '00000000-0000-4000-8000-000000000001'
  const contact = `liveGenerations/${epoch}/customerContacts/iam-fixture`
  const absentRequest = `liveGenerations/${epoch}/requests/10000000-0000-4000-8000-000000000002`
  const uid = 'iam-write-shape'
  const malformed = [
    { active: true, role: 'futureRole', permissions: [] },
    { active: 'true', role: 'staff', permissions: [] },
    { active: true, role: 'staff', permissions: 'checkout' },
    { active: true, role: 'staff', permissions: ['futurePermission'] },
    { active: true, role: 'staff', permissions: Array(6).fill('checkout') },
    { active: true, role: 'staff' },
    { active: true, permissions: [] },
    { active: true, role: 'staff', permissions: [], unexpected: true },
  ]
  for (const input of malformed) await denied('admin', member(uid), input)

  // Historical duplicate grants retain old read behavior; neither a
  // valid nor malformed grant can be written through the old Admin path.
  await serverGrantFixture(uid, membership('staff', ['checkout', 'checkout']))
  await read(uid, contact)
  await denied(uid, absentRequest)
  await denied(uid, member(uid), membership('staff', ['editProducts']))
  await denied('admin', member(uid), membership('owner', ['checkout']))
  await serverGrantFixture(uid, membership('staff', ['editProducts']))
  await denied(uid, contact)
  await request(uid, absentRequest, undefined, 404)
  await serverGrantFixture(uid, membership('staff', ['editProducts'], false))
  await denied(uid, 'sync/live')
  await denied(uid, absentRequest)

  // Administrative emulator seeding models historical malformed persisted data,
  // not a client grant. Defaults short-circuit absent/malformed grants exactly
  // as before, and unknown entries cannot create a new known capability.
  for (const [name, input, enter, checkout, edit] of [
    ['admin-missing', { active: true, role: 'admin' }, true, true, true],
    ['owner-missing', { active: true, role: 'owner' }, true, true, false],
    ['owner-string', { active: true, role: 'owner', permissions: 'checkout' }, true, true, false],
    ['staff-string', { active: true, role: 'staff', permissions: 'checkout' }, true, false, false],
    ['staff-unknown', membership('staff', ['futurePermission']), true, false, false],
    ['staff-mixed', membership('staff', ['checkout', 'futurePermission']), true, true, false],
    ['bad-role', membership('futureRole', ['checkout', 'editProducts']), false, false, false],
    ['bad-active', membership('admin', [], 'true'), false, false, false],
    ['armed-pending', membership('pendingApproval', ['checkout', 'editProducts']), false, false, false],
  ]) {
    const actor = 'iam-old-' + name
    await write(null, member(actor), input)
    await request(actor, 'sync/live', undefined, enter ? 200 : 403)
    await request(actor, contact, undefined, checkout ? 200 : 403)
    await request(actor, absentRequest, undefined, edit ? 404 : 403)
  }
})

test('legacy catalog write paths are gone', async () => {
  const generation = '55000000-0000-4000-8000-000000000001'
  const datasetId = '55000000-0000-4000-8000-000000000002'
  const operationId = '55000000-0000-4000-8000-000000000003'
  const recordId = '55000000-0000-4000-8000-000000000004'
  await write(null, member('admin'), membership('admin', ['editProducts']))
  await write(null, 'sync/live', { datasetId, epoch: '55000000-0000-4000-8000-000000000005', state: 'active', schemaVersion: 2, minimumClientProtocol: 2 })
  await write(null, 'imports/initialCatalog', { datasetId, fingerprint: 'a'.repeat(64), complete: false })
  const head = `roomCatalogEdits/${generation}`
  const key = `categories-${recordId}`
  // A well-formed legacy commit: today this succeeds, after the change it must be denied.
  await commitCatalog('admin', [
    [head, { revision: 1, operationId }],
    [`${head}/records/${key}`, { revision: 1, row: { id: recordId, name: 'Electrical' } }],
    [`${head}/receipts/${operationId}`, { actorUid: 'admin', datasetId, revision: 1,
      fingerprint: 'f'.repeat(64), recordKeys: [key] }],
  ], 403)
  await denied('admin', 'catalog/p1',
    { title: 'Brake pads', sku: 'BP-1', priceRupees: 100, onHand: 0, locationNames: [] })
  await denied('admin', 'priceEdits/op1', {})
  await denied('admin', 'imports/initialCatalog',
    { datasetId, fingerprint: 'a'.repeat(64), complete: true })
  await denied('admin', 'sync/sellingPrices', { datasetId })
  await denied('admin', `${head}/records/${key}`, { revision: 1, row: { id: recordId, name: 'Electrical' } })
})

test('legacy seed paths are gone; even an accepted v2 head cannot grant stock writes', async () => {
  const dataset = 'l5-photo-dataset'
  const datasetId = 'l5-dataset'
  const epoch = '55000000-0000-4000-8000-00000000000a'
  const productId = 'v2-seed-product'
  await write(null, member('staff'), membership('staff'))
  await write(null, member('admin'), membership('admin'))
  await write(null, 'sync/live', { datasetId, epoch, state: 'active', schemaVersion: 2, minimumClientProtocol: 2 })
  await write(null, `liveGenerations/${epoch}/publicHeads/products-${productId}`,
    { fields: { openingStock: { quantity: '7' }, archived: false }, deleted: false, revision: 1 })
  await write(null, `photoSync/${dataset}`, { ownerUid: 'admin', folderId: 'folder_1' })
  for (const uid of ['admin', 'owner', 'staff']) {
    await denied(uid, 'roomCatalog/active')
    await denied(uid, `roomCatalogEdits/${epoch}/records/products-1`)
  }
  await denied('non-member', 'roomCatalog/active')
  await denied('staff', `stockBalances/${productId}`,
    { datasetId, onHand: 7, revision: 0, operationId: '', allocationDesignationId: '', allocatedQuantity: 0 })
  await denied('staff', `stockBalances/${productId}-x`,
    { datasetId, onHand: 8, revision: 0, operationId: '', allocationDesignationId: '', allocatedQuantity: 0 })
  await read('admin', `photoSync/${dataset}`)
  for (const uid of ['owner', 'staff']) await denied(uid, `photoSync/${dataset}`)
  await denied('admin', `photoSync/${dataset}/products/part`, { version: 1, operationId: 'op-1', photos: [] })
  await denied('admin', `photoSync/${dataset}/receipts/op-1`, { productId: 'part', version: 1 })
  await denied('staff', `roomCatalogEdits/${epoch}/records/products-1`, { revision: 1, row: { id: '1' } })
})

test('Server-authorized grants/revokes are reflected while legacy Admin and impersonated writes are denied', async () => {
  await denied('owner', 'operations/owner-checkout', operation('owner', 'checkout'))
  await denied('owner', 'operations/owner-edit', operation('owner', 'editProduct'))
  await denied('staff', 'operations/staff-before-grant', operation('staff', 'checkout'))
  await denied('staff', member('staff'), membership('staff', ['checkout']))
  await denied('admin', member('admin'), membership('admin', [], false))

  await serverGrantFixture('staff', { ...membership('staff', ['checkout', 'readSales']), grantRevision: 1 })
  await denied('staff', 'operations/staff-permitted', operation('staff', 'checkout'))
  await denied('staff', 'sales/admin-receipt')
  await denied('staff', 'operations/staff-impersonation', operation('admin', 'checkout'))

  await serverGrantFixture('staff', { ...membership('staff'), grantRevision: 2 })
  await denied('staff', 'sales/admin-receipt')
  await denied('staff', 'operations/staff-permitted')
  await denied('staff', 'operations/staff-stale-grant', operation('staff', 'checkout'))

  await serverGrantFixture('owner', { ...membership('owner', [], false), grantRevision: 1 })
  await denied('owner', 'operations/owner-stale-role', operation('owner', 'checkout'))
  await denied('owner', 'sales/owner-receipt')
})

test('public Room catalog generations are gone and clients cannot publish', async () => {
  await write(null, member('owner'), membership('owner'))
  const manifest = 'roomCatalog/active'
  const page = 'roomCatalogGenerations/demo-generation/pages/0'
  await write(null, manifest, { wireVersion: 1 })
  await write(null, page, { payload: 'fixture' })
  for (const uid of ['admin', 'owner', 'staff']) {
    await denied(uid, manifest)
    await denied(uid, page)
    await denied(uid, manifest, { wireVersion: 2 })
    await denied(uid, page, { payload: 'altered' })
  }
  for (const uid of ['inactive', 'non-member']) {
    await denied(uid, manifest)
    await denied(uid, page)
  }
})

async function commitCatalog(uid, mutations, expected = 200) {
  const writes = mutations.map(([path, data, options]) => ({
    update: { name: new URL(`${database}/${shop}/${path}`).pathname.slice(4), fields: firestoreFields(data) },
    ...(options?.mask ? { updateMask: { fieldPaths: Object.keys(data) } } : {}),
    ...(options?.start ? { updateTransforms: [{ fieldPath: 'startedAt', setToServerValue: 'REQUEST_TIME' }] } : {}),
  }))
  const response = await fetch(`${database}:commit`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${emulatorUser(uid)}`, 'Content-Type': 'application/json' },
    body: JSON.stringify({ writes }), signal: AbortSignal.timeout(10_000),
  })
  const body = await response.text()
  assert.ok([expected].flat().includes(response.status), body)
  return response.status
}

test('private photo folder settings require the active Admin who owns the folder', async () => {
  const root = 'photoSync/shop-dataset'
  const folder = { ownerUid: 'admin', folderId: 'driveFolder_1' }
  await denied('staff', root, { ...folder, ownerUid: 'staff' })
  await denied('admin', root, { ...folder, ownerUid: 'staff' })
  await write('admin', root, folder)
  await read('admin', root)
  await denied('admin', root, { ...folder, folderId: 'otherFolder' })
  await write(null, member('other-admin'), membership('admin'))
  for (const uid of ['owner', 'staff', 'inactive', 'other-admin', 'non-member']) {
    await denied(uid, root)
  }
  await write(null, member('admin'), membership('staff'))
  try { await denied('admin', root) }
  finally { await write(null, member('admin'), membership('admin')) }
})

// The retired allocation/hold protocol has no allowed client path. The
// actual signed primary suite covers competing sales, same cart identity,
// multi-line transactions, stale epochs, and retry recovery.
test('retired stock writes and raw financial reads are denied in every authority state', async()=>{
  const datasetId=randomUUID(), epoch=randomUUID(), productId=randomUUID(), saleId=randomUUID()
  const head={datasetId,onHand:1,revision:0,operationId:'',allocationDesignationId:'',allocatedQuantity:0}
  await write(null,'sync/live',{datasetId,epoch,state:'active',schemaVersion:2,minimumClientProtocol:2})
  await write(null,`stockBalances/${productId}`,head)
  await write(null,`sales/${saleId}`,{actorUid:'owner',outcome:'confirmed'})
  for(const uid of ['admin','owner','staff'])await write(null,member(uid),membership(uid,['checkout','receiveStock','correctStock','readSales','editProducts']))
  for(const state of [null,'preparing','active','recovery-required']){
    if(state)await write(null,'checkoutAuthority/current',{state})
    for(const uid of ['admin','owner','staff','inactive','non-member']){
      await denied(uid,`stockBalances/${productId}`)
      await denied(uid,`stockBalances/${productId}`,{...head,onHand:0})
      await denied(uid,`sales/${saleId}`)
      await denied(uid,`sales/${saleId}`,{actorUid:uid,outcome:'confirmed'})
      await denied(uid,'offlineCheckout/current',{datasetId,designationId:'a'.repeat(64)})
      for(const path of ['stockCheckoutAttempts','stockCheckoutProofs','offlineSaleReviews','stockOperations'])
        await denied(uid,`${path}/${randomUUID()}`,{actorUid:uid,datasetId})
      await denied(uid,`operations/${randomUUID()}`,operation(uid,'checkout'))
    }
    assert.deepEqual((await read(null,`stockBalances/${productId}`)).fields,firestoreFields(head))
  }
})

// Pending self-signup: the real client sends FieldValue.serverTimestamp() for
// createdAt, so the confirming write must carry a REQUEST_TIME transform for
// the rules' createdAt == request.time check (same mechanism commitCatalog
// uses for startedAt). The transformed field is omitted from fields.
async function signupRequest(uid, path, data, expected = 200, { shopPath = shop, email = `${uid}@example.com`, emailVerified = true } = {}) {
  const name = new URL(`${database}/${shopPath}/${path}`).pathname.slice(4)
  const response = await fetch(`${database}:commit`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${emulatorUser(uid, email, emailVerified)}`, 'Content-Type': 'application/json' },
    body: JSON.stringify({ writes: [{
      update: { name, fields: firestoreFields(data) },
      updateTransforms: [{ fieldPath: 'createdAt', setToServerValue: 'REQUEST_TIME' }],
    }] }),
    signal: AbortSignal.timeout(10_000),
  })
  const body = await response.text()
  assert.equal(response.status, expected, `${uid} ${path}: ${body}`)
  return JSON.parse(body)
}

const signupDenied = (uid, path, data) => signupRequest(uid, path, data, 403)

const pendingSignup = (uid, email = `${uid}@example.com`) => ({
  active: false, role: 'pendingApproval', permissions: [],
  displayName: 'Synthetic User', phone: '+919876543210', email,
})

test('pendingSignupAllowsExactSelfCreate', async () => {
  await signupRequest('newuser', member('newuser'), pendingSignup('newuser'))
  const doc = await read('newuser', member('newuser'))
  assert.equal(doc.fields.role.stringValue, 'pendingApproval')
  assert.equal(doc.fields.active.booleanValue, false)
  assert.deepEqual(doc.fields.permissions.arrayValue.values ?? [], [])
  assert.ok(doc.fields.createdAt.timestampValue)
})

test('pendingSignupDeniesUnverifiedEmail', async () => {
  const uid = 'unverified-user'
  await signupRequest(uid, member(uid), pendingSignup(uid), 403, { emailVerified: false })
})

test('pendingSignupDeniesOrphanedShop', async () => {
  const uid = 'orphaned-shop-user'
  await signupRequest(uid, member(uid), pendingSignup(uid), 403, { shopPath: 'shops/absent-' + randomUUID() })
})

test('pendingSignupDeniesOversizedEmailEvenWhenClaimMatches', async () => {
  const uid = 'oversize-email-user'
  const email = 'x'.repeat(255) + '@example.com'
  await signupRequest(uid, member(uid), pendingSignup(uid, email), 403, { email })
})

test('pendingSignupDeniesEscalation', async () => {
  await signupDenied('roleadmin', member('roleadmin'), { ...pendingSignup('roleadmin'), role: 'admin' })
  await signupDenied('activeuser', member('activeuser'), { ...pendingSignup('activeuser'), active: true })
  await signupDenied('permuser', member('permuser'), { ...pendingSignup('permuser'), permissions: ['checkout'] })
  await signupDenied('extrauser', member('extrauser'), { ...pendingSignup('extrauser'), admin: true })
  await signupDenied('revisionuser', member('revisionuser'), { ...pendingSignup('revisionuser'), grantRevision: 0 })
  const { phone, ...noPhone } = pendingSignup('phoneuser')
  await signupDenied('phoneuser', member('phoneuser'), noPhone)
  await signupDenied('badphone', member('badphone'), { ...pendingSignup('badphone'), phone: 'abc' })
  await signupDenied('emailuser', member('emailuser'), pendingSignup('emailuser', 'someoneelse@example.com'))
  await signupDenied('newuser', member('foreignuser'), pendingSignup('newuser'))
})

test('pendingMemberHasNoShopAccess', async () => {
  for (const path of ['catalog/part', 'sales/admin-receipt', 'roomCatalog/active', 'sync/live']) {
    await denied('pending', path)
  }
  await read('pending', member('pending'))
  await denied('pending', 'members')
})

test('staffApprovalAttemptDenied', async () => {
  await denied('staff', member('pending'), {
    active: true, role: 'staff', permissions: ['checkout'],
    displayName: 'Synthetic Pending', phone: '+919876543210',
    email: 'pending@example.com', createdAt: new Date('2026-01-02T03:04:05.000Z'),
  })
})

test('legacy Admin admission is denied; only server-authorized admission yields access', async () => {
  await denied('pending', 'sync/live')
  await serverGrantFixture('pending', {
    active: true, role: 'staff', permissions: ['checkout'],
    displayName: 'Synthetic Pending', phone: '+919876543210',
    email: 'pending@example.com', createdAt: new Date('2026-01-02T03:04:05.000Z'), grantRevision: 1,
  })
  // catalog/part has no allow rule for any role (see the pre-existing
  // sensitive-documents test); roomCatalog/active was erased with the legacy
  // protocol. sync/live is the activeMember-gated manifest the approved
  // member must now be able to read (pending is denied it above).
  await read('pending', 'sync/live')
  await denied('admin', member('staff'), { active: true, role: 'owner', permissions: [] })
  await denied('admin', member('admin'), { active: false, role: 'admin', permissions: [] })
})

test('membership delete/recreate cannot bypass the shared grant revision or audit', async () => {
  const target = member('staff')
  for (const uid of ['admin', 'owner', 'staff', 'inactive', 'pending']) {
    await remove(uid, target, 403)
    await denied(uid, target, { ...membership('staff', ['checkout']), grantRevision: 99 })
    await denied(uid, member(`unauthorized-${uid}`), membership('admin'))
  }
  await read('admin', target)
  await read('staff', target)
})

test('deviceTokensAreSelfWriteAdminRead', async () => {
  const devicePath = 'members/staff/devices/tok123'
  await write('staff', devicePath, { updatedAt: new Date() })
  await read('staff', devicePath)
  await denied('staff', devicePath, { updatedAt: new Date(), token: 'tok123' })
  await denied('owner', devicePath, { updatedAt: new Date() })
  await denied('owner', devicePath)
  await read('admin', devicePath)
  await read('admin', 'members/staff/devices')
  await denied('owner', 'members/staff/devices')
  await read('staff', 'members/staff/devices')
  // updatedAt must be a real timestamp (the client sends serverTimestamp()).
  await denied('staff', devicePath, { updatedAt: 'not-a-timestamp' })
  await denied('staff', devicePath, {})
  await write('admin', 'members/admin/devices/adminTok', { updatedAt: new Date() })
  // Delete: other users denied; self and admin allowed.
  await remove('owner', devicePath, 403)
  await write('staff', 'members/staff/devices/tokToDelete', { updatedAt: new Date() })
  await remove('staff', 'members/staff/devices/tokToDelete')
  await remove('admin', 'members/admin/devices/adminTok')
})

test('server-authorized admission preserves existing profile alert metadata', async () => {
  await write(null, member('pendingAlert'), {
    active: false, role: 'pendingApproval', permissions: [],
    displayName: 'Synthetic Alerted', phone: '+919876543211',
    email: 'pendingAlert@example.com', createdAt: new Date('2026-01-02T03:04:05.000Z'),
    alertSentAt: new Date('2026-01-03T03:04:05.000Z'),
  })
  // The mediated writer preserves alert metadata on the resulting document.
  // The old direct Admin update must remain denied even with valid metadata.
  await serverGrantFixture('pendingAlert', {
    active: true, role: 'staff', permissions: ['checkout'],
    displayName: 'Synthetic Alerted', phone: '+919876543211',
    email: 'pendingAlert@example.com', createdAt: new Date('2026-01-02T03:04:05.000Z'),
    alertSentAt: new Date('2026-01-03T03:04:05.000Z'), grantRevision: 1,
  })
  await read('pendingAlert', 'sync/live')
})

test('approval and IAM operation/event records and notification outbox are never direct client documents',async()=>{
  for(const path of ['approvals/synthetic-request','approvalConflictKeys/synthetic-key',
    'approvalEvents/synthetic-event','approvalNotificationOutbox/synthetic-outbox','approvalNotificationDevices/synthetic-device','approvalNotificationChallenges/synthetic-challenge',
    'approvalNotificationTokenClaims/synthetic-claim','approvalNotificationRates/synthetic-rate',
    'memberGrantOperations/synthetic-operation','memberGrantEvents/synthetic-event',
    'memberGrantRevisionInitializations/synthetic-member']){
    await write(null,path,{schemaVersion:1,status:'PENDING'})
    for(const uid of ['admin','owner','staff','inactive']){
      await denied(uid,path)
      await denied(uid,path,{schemaVersion:1,status:'APPROVED'})
      await remove(uid,path,403)
    }
  }
})
