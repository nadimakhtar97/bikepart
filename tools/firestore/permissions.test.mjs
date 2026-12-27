import assert from 'node:assert/strict'
import { createHash, randomBytes, randomUUID } from 'node:crypto'
import { before, test } from 'node:test'

const project = 'demo-bikepart-permissions'
const shop = 'shops/test-shop'
const host = process.env.FIRESTORE_EMULATOR_HOST
assert.match(host ?? '', /^(localhost|127\.0\.0\.1):\d+$/, 'Run against a local Firestore emulator')
const database = `http://${host}/v1/projects/${project}/databases/(default)/documents`

const base64Json = (value) => Buffer.from(JSON.stringify(value)).toString('base64url')
const membership = (role, permissions = [], active = true) => ({ active, role, permissions })
const member = (uid) => `members/${uid}`

function emulatorUser(uid, email = `${uid}@example.com`) {
  const now = Math.floor(Date.now() / 1000)
  return `${base64Json({ alg: 'none', typ: 'JWT' })}.${base64Json({
    aud: project, iss: `https://securetoken.google.com/${project}`, sub: uid, user_id: uid,
    iat: now, exp: now + 3600, auth_time: now, email, email_verified: true,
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
  await read('owner', 'sales/owner-receipt')
  await denied('owner', 'sales/admin-receipt')
  await denied('staff', 'sales/admin-receipt')
  await denied('staff', 'members')
  await read('admin', 'members')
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

test('legacy seed paths are gone; v2 head seeds stock', async () => {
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
  await write('staff', `stockBalances/${productId}`,
    { datasetId, onHand: 7, revision: 0, operationId: '', allocationDesignationId: '', allocatedQuantity: 0 })
  await denied('staff', `stockBalances/${productId}-x`,
    { datasetId, onHand: 8, revision: 0, operationId: '', allocationDesignationId: '', allocatedQuantity: 0 })
  await read('admin', `photoSync/${dataset}`)
  for (const uid of ['owner', 'staff']) await denied(uid, `photoSync/${dataset}`)
  await denied('admin', `photoSync/${dataset}/products/part`, { version: 1, operationId: 'op-1', photos: [] })
  await denied('admin', `photoSync/${dataset}/receipts/op-1`, { productId: 'part', version: 1 })
  await denied('staff', `roomCatalogEdits/${epoch}/records/products-1`, { revision: 1, row: { id: '1' } })
})

test('Admin grants and revokes rights while server checks reject stale or impersonated writes', async () => {
  await write('owner', 'operations/owner-checkout', operation('owner', 'checkout'))
  await denied('owner', 'operations/owner-edit', operation('owner', 'editProduct'))
  await denied('staff', 'operations/staff-before-grant', operation('staff', 'checkout'))
  await denied('staff', member('staff'), membership('staff', ['checkout']))
  await denied('admin', member('admin'), membership('admin', [], false))

  await write('admin', member('staff'), membership('staff', ['checkout', 'readSales']))
  await write('staff', 'operations/staff-permitted', operation('staff', 'checkout'))
  await read('staff', 'sales/admin-receipt')
  await denied('staff', 'operations/staff-impersonation', operation('admin', 'checkout'))

  await write('admin', member('staff'), membership('staff'))
  await denied('staff', 'sales/admin-receipt')
  await denied('staff', 'operations/staff-permitted')
  await denied('staff', 'operations/staff-stale-grant', operation('staff', 'checkout'))

  await write('admin', member('owner'), membership('owner', [], false))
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

const stockPath = (id) => 'stockBalances/' + id
const attemptPath = (attempt) => 'stockCheckoutAttempts/' + attempt.saleId
const salePath = (saleId) => 'sales/' + saleId
const offlineDesignationPath = 'offlineCheckout/current'
const offlineProofPath = (saleId) => 'stockCheckoutProofs/' + saleId
const offlineReviewPath = (saleId) => 'offlineSaleReviews/' + saleId

function offlineDevice() {
  const secret = randomBytes(32).toString('hex')
  return { secret, designationId: createHash('sha256').update(secret).digest('hex') }
}

function stockHead(datasetId, onHand) {
  return { datasetId, onHand, revision: 0, operationId: '',
    allocationDesignationId: '', allocatedQuantity: 0 }
}

async function beginCheckout(actorUid, datasetId, requested, {
  designationId = '', secret, saleId = randomUUID(), expected = 200,
  originDeviceId, deviceId, lifecycleFence, lifecycleEpoch,
} = {}) {
  const fingerprint = createHash('sha256').update(JSON.stringify({ saleId })).digest('hex')
  const attempt = { actorUid, datasetId, saleId, attemptId: randomUUID(),
    fingerprint, designationId, reconciliationId: '', requested, lines: {}, totalRupees: 0, lastProductId: '', state: 'pending',
    ...(originDeviceId === undefined ? {} : { originDeviceId }),
    ...(deviceId === undefined ? {} : { deviceId }),
    ...(lifecycleFence === undefined ? {} : { lifecycleFence }),
    ...(lifecycleEpoch === undefined ? {} : { lifecycleEpoch }) }
  const writes = [[attemptPath(attempt), attempt, { start: true }]]
  if (secret !== undefined) {
    writes.push([offlineProofPath(saleId), { actorUid, attemptId: attempt.attemptId, secret }])
  }
  await commitCatalog(actorUid, writes, expected)
  return attempt
}

async function stageCheckout(attempt, productId, head, expected = 200) {
  const quantity = attempt.requested[productId]
  const allocatedAfter = head.allocatedQuantity - (attempt.designationId ? quantity : 0)
  const receipt = { sku: 'BP-' + productId.toUpperCase(), title: 'Brake pad', category: 'Brakes',
    description: '', fitment: '', quotedPriceRupees: 120 }
  const line = { quantity, beforeBalance: head.onHand, resultBalance: head.onHand - quantity,
    resultRevision: head.revision + 1, allocatedBefore: head.allocatedQuantity, allocatedAfter,
    allocationDesignationAfter: allocatedAfter === 0 ? '' : head.allocationDesignationId, receipt }
  const lines = { ...attempt.lines, [productId]: line }
  const totalRupees = attempt.totalRupees + quantity * receipt.quotedPriceRupees
  const checkoutHold = { saleId: attempt.saleId, attemptId: attempt.attemptId, line }
  const status = await commitCatalog(attempt.actorUid, [
    [attemptPath(attempt), { lines, totalRupees, lastProductId: productId }, { mask: true }],
    [stockPath(productId), { ...head, checkoutHold }],
  ], expected)
  if (status === 200) Object.assign(attempt, { lines, totalRupees, lastProductId: productId })
  return status
}

async function finishCheckout(attempt, expected = 200, receiptOverrides = {}, payloadExtras = {}) {
  const { actorUid, datasetId, lines, saleId, requested, totalRupees } = attempt
  const primaryProductId = Object.keys(requested)[0]
  const payloadJson = JSON.stringify({ saleId, ...payloadExtras })
  const receipt = { cartId: saleId, cartNumber: 1, customer: '', recordedAt: 100, totalRupees,
    cashRupees: totalRupees + 50, changeRupees: 50, ...receiptOverrides }
  const sale = { actorUid, datasetId, saleId, operationId: saleId, payloadJson,
    stockLines: lines, outcome: 'confirmed', primaryProductId, receipt }
  await commitCatalog(actorUid, [
    [attemptPath(attempt), { state: 'committed' }, { mask: true }],
    [salePath(saleId), sale],
  ], expected)
}

async function materializeCheckout(attempt, productId, head, expected = 200) {
  const line = attempt.lines[productId]
  await commitCatalog('staff', [[stockPath(productId), {
    ...head, onHand: line.resultBalance, revision: line.resultRevision, operationId: attempt.saleId,
    allocationDesignationId: line.allocationDesignationAfter, allocatedQuantity: line.allocatedAfter,
  }]], expected)
}

test('stock movements pair an authorized receipt with one atomic balance update', async () => {
  const datasetId = 'stock-movements'
  const productId = randomUUID()
  const initial = stockHead(datasetId, 0)
  const epoch = randomUUID()
  await write(null, 'sync/live', { datasetId, epoch, state: 'active', schemaVersion: 2, minimumClientProtocol: 2 })
  await write(null, `liveGenerations/${epoch}/publicHeads/products-${productId}`,
    { fields: { openingStock: { quantity: '0', recordedAtMillis: '0' }, archived: false }, deleted: false, revision: 1 })
  await write(null, stockPath(productId), initial)
  const arrivalId = randomUUID()
  const arrival = { actorUid: 'admin', datasetId, productId, kind: 'arrival',
    operationId: arrivalId, payloadJson: '{"quantity":3}', quantity: 3,
    expectedBefore: 0, beforeBalance: 0, correctionKind: '', reason: '', saleId: '', designationId: '',
    outcome: 'confirmed', conflict: '', resultBalance: 3, resultRevision: 1 }
  const added = { ...initial, onHand: 3, revision: 1, operationId: arrivalId }
  await commitCatalog('owner', [
    [stockPath(productId), added], ['stockOperations/' + arrivalId, { ...arrival, actorUid: 'owner' }],
  ], 403)
  await commitCatalog('admin', [['stockOperations/' + arrivalId, arrival]], 403)
  await commitCatalog('admin', [[stockPath(productId), added], ['stockOperations/' + arrivalId, arrival]])
  await commitCatalog('admin', [[stockPath(productId), added], ['stockOperations/' + arrivalId, arrival]], 403)
  assert.equal((await read('staff', stockPath(productId))).fields.onHand.integerValue, '3')

  const correctionId = randomUUID()
  const correction = { ...arrival, kind: 'correction', operationId: correctionId,
    payloadJson: '{"quantity":1}', quantity: 1, expectedBefore: 3, beforeBalance: 3,
    correctionKind: 'Loss', reason: 'Missing', resultBalance: 2, resultRevision: 2 }
  const corrected = { ...added, onHand: 2, revision: 2, operationId: correctionId }
  await commitCatalog('admin', [
    [stockPath(productId), corrected], ['stockOperations/' + correctionId, correction],
  ])
  await commitCatalog('admin', [
    [stockPath(productId), corrected], ['stockOperations/' + correctionId, correction],
  ], 403)
  assert.equal((await read('staff', stockPath(productId))).fields.onHand.integerValue, '2')
})

test('a new product stock head starts at the confirmed opening stock', async () => {
  const datasetId = 'opening-stock-test'
  const epoch = 'opening-stock-epoch'
  const productId = 'opening-stock-product'
  const head = { datasetId, onHand: 4, revision: 0, operationId: '',
    allocationDesignationId: '', allocatedQuantity: 0 }
  const path = 'stockBalances/' + productId

  await write(null, 'sync/live', { datasetId, epoch, state: 'active', schemaVersion: 2, minimumClientProtocol: 2 })
  await denied('owner', path, head)
  await write(null, `liveGenerations/${epoch}/publicHeads/products-${productId}`,
    { fields: { openingStock: { quantity: '4' }, archived: false }, deleted: false, revision: 1 })
  await denied('owner', path, { ...head, onHand: 5 })
  await write('owner', path, head)
  assert.equal((await read('staff', path)).fields.onHand.integerValue, '4')
})

test('only one competing online sale can commit for the last piece', async () => {
  const datasetId = 'stock-competition'
  const productId = randomUUID()
  const initial = stockHead(datasetId, 1)
  const epoch = randomUUID()
  await write(null, 'sync/live', { datasetId, epoch, state: 'active', schemaVersion: 2, minimumClientProtocol: 2 })
  await write(null, `liveGenerations/${epoch}/publicHeads/products-${productId}`,
    { fields: { openingStock: { quantity: '1' }, archived: false }, deleted: false, revision: 1 })
  await write(null, member('owner'), membership('owner'))
  await write(null, member('second-owner'), membership('owner'))
  await write(null, stockPath(productId), initial)
  const requested = { [productId]: 1 }
  const attempts = await Promise.all([
    beginCheckout('owner', datasetId, requested, { lifecycleFence: 0, lifecycleEpoch: epoch }),
    beginCheckout('second-owner', datasetId, requested, { lifecycleFence: 0, lifecycleEpoch: epoch }),
  ])
  const statuses = await Promise.all(attempts.map(attempt => stageCheckout(attempt, productId, initial, [200, 403])))
  assert.deepEqual(statuses.toSorted(), [200, 403])
  const winner = attempts[statuses.indexOf(200)]
  const loser = attempts[statuses.indexOf(403)]
  await finishCheckout(loser, 403)
  await finishCheckout(winner)
  await finishCheckout(winner, 403)
  await materializeCheckout(winner, productId, initial)
  assert.equal((await read('staff', stockPath(productId))).fields.onHand.integerValue, '0')
  assert.equal((await read('admin', stockPath(productId))).fields.operationId.stringValue, winner.saleId)
  await read('admin', salePath(winner.saleId))
  await denied('staff', salePath(winner.saleId))
  await read('staff', attemptPath(winner))
  await request('admin', salePath(loser.saleId), undefined, 404)
})

test('checkout stages every line of a large cart before one receipt can commit', async () => {
  const datasetId = 'large-checkout'
  const products = Array.from({ length: 24 }, () => randomUUID())
  const initial = stockHead(datasetId, 2)
  const epoch = randomUUID()
  await write(null, 'sync/live', { datasetId, epoch, state: 'active', schemaVersion: 2, minimumClientProtocol: 2 })
  await Promise.all(products.map(productId => write(null, `liveGenerations/${epoch}/publicHeads/products-${productId}`,
    { fields: { openingStock: { quantity: '2' }, archived: false }, deleted: false, revision: 1 })))
  await Promise.all(products.map(productId => write(null, stockPath(productId), initial)))
  const attempt = await beginCheckout('owner', datasetId,
    Object.fromEntries(products.map(productId => [productId, 1])), { lifecycleFence: 0, lifecycleEpoch: epoch })
  await stageCheckout(attempt, products[0], initial)
  await stageCheckout(attempt, products[0], initial, 403)
  await finishCheckout(attempt, 403)
  await materializeCheckout(attempt, products[0], initial, 403)
  assert.equal((await read('staff', stockPath(products[0]))).fields.onHand.integerValue, '2')
  for (const productId of products.slice(1)) {
    await stageCheckout(attempt, productId, initial)
  }
  await write('admin', member('owner'), membership('owner', [], false))
  try {
    await finishCheckout(attempt, 403)
  } finally {
    await write('admin', member('owner'), membership('owner'))
  }
  await finishCheckout(attempt, 403, { totalRupees: attempt.totalRupees - 1, changeRupees: 51 })
  await finishCheckout(attempt, 403, { customerPhone: 123 })
  await finishCheckout(attempt, 403, { customerPhone: '1'.repeat(41) })
  const draftDisplay = { version: 1, day: '2028-02-29', ordinal: '1' }
  await finishCheckout(attempt, 403, { draftDisplay })
  await finishCheckout(attempt, 200, { customerPhone: '+1 202 555 0100' }, { originDeviceId: 'phone', draftDisplay })
  await denied('staff', salePath(attempt.saleId))
  const receipt = await read('owner', salePath(attempt.saleId))
  assert.equal(receipt.fields.receipt.mapValue.fields.customerPhone.stringValue, '+1 202 555 0100')
  assert.equal(receipt.fields.receipt.mapValue.fields.totalRupees.integerValue, '2880')
  assert.deepEqual(Object.keys(receipt.fields.stockLines.mapValue.fields).sort(), products.toSorted())
  for (const productId of products) {
    await materializeCheckout(attempt, productId, initial)
    assert.equal((await read('staff', stockPath(productId))).fields.onHand.integerValue, '1')
  }
})

test('only the selected installation can consume its offline allocation exactly once', async () => {
  const datasetId = 'allocated-checkout'
  const productId = randomUUID()
  const device = offlineDevice()
  const otherPhone = offlineDevice()
  const initial = stockHead(datasetId, 1)
  const allocated = { ...initial, allocationDesignationId: device.designationId, allocatedQuantity: 1 }
  const designation = { datasetId, designationId: device.designationId }
  const epoch = randomUUID()
  await write(null, 'sync/live', { datasetId, epoch, state: 'active', schemaVersion: 2, minimumClientProtocol: 2 })
  await write(null, stockPath(productId), initial)
  assert.equal((await read('staff', stockPath(productId))).fields.allocatedQuantity.integerValue, '0')
  await denied('owner', offlineDesignationPath, designation)
  await denied('admin', stockPath(productId), allocated)
  await commitCatalog('admin', [[offlineDesignationPath, designation], [stockPath(productId), allocated]])

  const requested = { [productId]: 1 }
  const online = await beginCheckout('owner', datasetId, requested, { lifecycleFence: 0, lifecycleEpoch: epoch })
  await stageCheckout(online, productId, allocated, 403)
  await beginCheckout('owner', datasetId, requested, { designationId: device.designationId, expected: 403 })
  await beginCheckout('owner', datasetId, requested, {
    designationId: device.designationId, secret: otherPhone.secret, expected: 403,
  })

  const first = await beginCheckout('owner', datasetId, requested, device)
  for (const uid of ['owner', 'staff', 'admin']) await denied(uid, offlineProofPath(first.saleId))
  await stageCheckout(first, productId, allocated)
  await commitCatalog('owner', [[attemptPath(first), { state: 'canceled' }, { mask: true }]])
  await finishCheckout(first, 403)
  const retry = await beginCheckout('owner', datasetId, requested, { ...device, saleId: first.saleId })
  assert.notEqual(retry.attemptId, first.attemptId)
  await commitCatalog('staff', [[stockPath(productId), allocated]])
  assert.equal((await read('staff', stockPath(productId))).fields.allocatedQuantity.integerValue, '1')
  await stageCheckout(retry, productId, allocated)
  await finishCheckout(retry)
  await finishCheckout(retry, 403)
  await materializeCheckout(retry, productId, allocated)
  await materializeCheckout(retry, productId, allocated, 403)
  const settled = (await read('staff', stockPath(productId))).fields
  assert.equal(settled.onHand.integerValue, '0')
  assert.equal(settled.allocatedQuantity.integerValue, '0')
  assert.equal(settled.allocationDesignationId.stringValue, '')
  assert.equal((await read('owner', salePath(retry.saleId))).fields.operationId.stringValue, retry.saleId)
})

test('offline staging and commit revalidate the selected installation', async () => {
  const datasetId = 'offline-selection'
  const products = [randomUUID(), randomUUID()]
  const device = offlineDevice()
  const replacement = offlineDevice()
  const allocated = { ...stockHead(datasetId, 1), allocationDesignationId: device.designationId, allocatedQuantity: 1 }
  await write(null, 'sync/live', { datasetId, epoch: randomUUID(), state: 'active', schemaVersion: 2, minimumClientProtocol: 2 })
  await write(null, offlineDesignationPath, { datasetId, designationId: device.designationId })
  await Promise.all(products.map(productId => write(null, stockPath(productId), allocated)))
  const requested = Object.fromEntries(products.map(productId => [productId, 1]))
  const attempt = await beginCheckout('owner', datasetId, requested, device)
  await stageCheckout(attempt, products[0], allocated)
  await write(null, offlineDesignationPath, { datasetId, designationId: replacement.designationId })
  await stageCheckout(attempt, products[1], allocated, 403)
  await beginCheckout('owner', datasetId, requested, { ...device, expected: 403 })

  await write(null, offlineDesignationPath, { datasetId, designationId: device.designationId })
  await stageCheckout(attempt, products[1], allocated)
  await write(null, offlineDesignationPath, { datasetId, designationId: replacement.designationId })
  await finishCheckout(attempt, 403)
  await request('admin', salePath(attempt.saleId), undefined, 404)
  assert.equal((await read('staff', stockPath(products[0]))).fields.allocatedQuantity.integerValue, '1')
})

test('a revoked designated phone can submit a sale for Admin review only until its designation is retired', async () => {
  const datasetId = 'revoked-offline-review'
  const saleId = randomUUID()
  const device = offlineDevice()
  const productId = randomUUID()
  await write(null, 'sync/live', { datasetId, epoch: randomUUID(), state: 'active', schemaVersion: 2, minimumClientProtocol: 2 })
  await write(null, offlineDesignationPath, { datasetId, designationId: device.designationId })
  await write(null, stockPath(productId), {
    ...stockHead(datasetId, 1), allocationDesignationId: device.designationId, allocatedQuantity: 1,
  })
  await write('admin', member('owner'), membership('owner', [], false))

  const attemptId = randomUUID()
  const payloadJson = JSON.stringify({ saleId, productId, quantity: 1, recordedAt: 100 })
  const review = {
    actorUid: 'owner', datasetId, saleId, attemptId,
    fingerprint: createHash('sha256').update(payloadJson).digest('hex'),
    designationId: device.designationId, payloadJson, state: 'pending',
  }
  await request('owner', offlineReviewPath(saleId), undefined, 404)
  await commitCatalog('owner', [
    [offlineReviewPath(saleId), review],
    [offlineProofPath(saleId), { actorUid: 'owner', attemptId, secret: device.secret }],
  ])
  assert.equal((await read('admin', offlineReviewPath(saleId))).fields.state.stringValue, 'pending')
  await denied('admin', offlineProofPath(saleId))

  await write('admin', offlineDesignationPath, {
    datasetId, designationId: '', retiredBy: 'admin', retiredAt: new Date(),
  })
  const lateSaleId = randomUUID()
  const latePayload = JSON.stringify({ saleId: lateSaleId })
  const lateAttemptId = randomUUID()
  const lateReview = {
    ...review, saleId: lateSaleId, attemptId: lateAttemptId,
    fingerprint: createHash('sha256').update(latePayload).digest('hex'), payloadJson: latePayload,
  }
  await commitCatalog('owner', [
    [offlineReviewPath(lateSaleId), lateReview],
    [offlineProofPath(lateSaleId), { actorUid: 'owner', attemptId: lateAttemptId, secret: device.secret }],
  ], 403)
  await write('admin', member('owner'), membership('owner'))
})

test('only a checkout past the server deadline can expire and release its hold', async () => {
  const datasetId = 'checkout-expiry'
  const productId = randomUUID()
  const device = offlineDevice()
  const allocated = { ...stockHead(datasetId, 2), allocationDesignationId: device.designationId, allocatedQuantity: 2 }
  await write(null, 'sync/live', { datasetId, epoch: randomUUID(), state: 'active', schemaVersion: 2, minimumClientProtocol: 2 })
  await write(null, offlineDesignationPath, { datasetId, designationId: device.designationId })
  await write(null, stockPath(productId), allocated)
  const requested = { [productId]: 1 }
  const attempt = await beginCheckout('owner', datasetId, requested, device)
  await stageCheckout(attempt, productId, allocated)
  const expire = [[attemptPath(attempt), { state: 'expired' }, { mask: true }]]
  await commitCatalog('staff', expire, 403)
  await commitCatalog('staff', [[stockPath(productId), allocated]], 403)

  // Move the fixture's server start past the deadline without waiting ten minutes.
  await write(null, attemptPath(attempt), {
    ...attempt, lastProductId: productId, startedAt: new Date('2020-01-01T00:00:00Z'),
  })
  await commitCatalog('inactive', expire, 403)
  await commitCatalog('staff', expire)
  assert.equal((await read('staff', attemptPath(attempt))).fields.state.stringValue, 'expired')
  await finishCheckout(attempt, 403)
  await commitCatalog('staff', [[stockPath(productId), allocated]])
  assert.deepEqual((await read('staff', stockPath(productId))).fields, firestoreFields(allocated))

  const retry = await beginCheckout('owner', datasetId, requested, { ...device, saleId: attempt.saleId })
  assert.notEqual(retry.attemptId, attempt.attemptId)
})

test('remotePhoneCannotCheckoutOriginOwnedCart', async () => {
  const datasetId = randomUUID()
  const epoch = randomUUID()
  const saleId = randomUUID()
  const deviceMismatchSaleId = randomUUID()
  const originMismatchSaleId = randomUUID()
  const productId = randomUUID()
  const cartOrigin = '00000000-0000-4000-8000-00000000000a'
  const phoneB = randomUUID()
  await write(null, 'sync/live', {
    schemaVersion: 2, minimumClientProtocol: 2, datasetId, epoch, state: 'active',
  })
  for (const attemptSaleId of [saleId, deviceMismatchSaleId, originMismatchSaleId]) {
    await write(null, `liveGenerations/${epoch}/cartHeads/carts-${attemptSaleId}`, {
      recordKey: `carts-${attemptSaleId}`,
      fields: { cartId: attemptSaleId, number: '1', customer: '', lines: [], originDeviceId: cartOrigin,
        originLabel: 'Phone A', editVersion: '1', terminal: false },
      stamps: {}, deleted: false, dependencies: [],
    })
  }
  const requested = { [productId]: 1 }
  const matching = await beginCheckout('owner', datasetId, requested, {
    saleId, originDeviceId: cartOrigin, deviceId: cartOrigin, lifecycleFence: 0, lifecycleEpoch: epoch,
  })
  assert.equal(matching.saleId, saleId)
  await beginCheckout('owner', datasetId, requested, {
    saleId: deviceMismatchSaleId, originDeviceId: cartOrigin, deviceId: phoneB,
    lifecycleFence: 0, lifecycleEpoch: epoch, expected: 403,
  })
  await beginCheckout('owner', datasetId, requested, {
    saleId: originMismatchSaleId, originDeviceId: phoneB, deviceId: phoneB,
    lifecycleFence: 0, lifecycleEpoch: epoch, expected: 403,
  })
})

// Pending self-signup: the real client sends FieldValue.serverTimestamp() for
// createdAt, so the confirming write must carry a REQUEST_TIME transform for
// the rules' createdAt == request.time check (same mechanism commitCatalog
// uses for startedAt). The transformed field is omitted from fields.
async function signupRequest(uid, path, data, expected = 200) {
  const name = new URL(`${database}/${shop}/${path}`).pathname.slice(4)
  const response = await fetch(`${database}:commit`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${emulatorUser(uid)}`, 'Content-Type': 'application/json' },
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

test('pendingSignupDeniesEscalation', async () => {
  await signupDenied('roleadmin', member('roleadmin'), { ...pendingSignup('roleadmin'), role: 'admin' })
  await signupDenied('activeuser', member('activeuser'), { ...pendingSignup('activeuser'), active: true })
  await signupDenied('permuser', member('permuser'), { ...pendingSignup('permuser'), permissions: ['checkout'] })
  await signupDenied('extrauser', member('extrauser'), { ...pendingSignup('extrauser'), admin: true })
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

test('adminApprovesPendingMember', async () => {
  await write('admin', member('pending'), {
    active: true, role: 'staff', permissions: ['checkout'],
    displayName: 'Synthetic Pending', phone: '+919876543210',
    email: 'pending@example.com', createdAt: new Date('2026-01-02T03:04:05.000Z'),
  })
  // catalog/part has no allow rule for any role (see the pre-existing
  // sensitive-documents test); roomCatalog/active was erased with the legacy
  // protocol. sync/live is the activeMember-gated manifest the approved
  // member must now be able to read (pending is denied it above).
  await read('pending', 'sync/live')
  await denied('admin', member('staff'), { active: true, role: 'owner', permissions: [] })
  await denied('admin', member('admin'), { active: false, role: 'admin', permissions: [] })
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

test('adminApprovesPendingMemberWithAlertSentAt', async () => {
  await write(null, member('pendingAlert'), {
    active: false, role: 'pendingApproval', permissions: [],
    displayName: 'Synthetic Alerted', phone: '+919876543211',
    email: 'pendingAlert@example.com', createdAt: new Date('2026-01-02T03:04:05.000Z'),
    alertSentAt: new Date('2026-01-03T03:04:05.000Z'),
  })
  // A masked client update leaves alertSentAt on the resulting document;
  // the approval write therefore carries the server-set marker, and
  // validMembership must allowlist it or the first approval is denied.
  await write('admin', member('pendingAlert'), {
    active: true, role: 'staff', permissions: ['checkout'],
    displayName: 'Synthetic Alerted', phone: '+919876543211',
    email: 'pendingAlert@example.com', createdAt: new Date('2026-01-02T03:04:05.000Z'),
    alertSentAt: new Date('2026-01-03T03:04:05.000Z'),
  })
  await read('pendingAlert', 'sync/live')
})
