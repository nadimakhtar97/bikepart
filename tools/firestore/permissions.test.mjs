import assert from 'node:assert/strict'
import { before, test } from 'node:test'

const project = 'demo-bikepart-permissions'
const shop = 'shops/test-shop'
const host = process.env.FIRESTORE_EMULATOR_HOST
assert.match(host ?? '', /^(localhost|127\.0\.0\.1):\d+$/, 'Run against a local Firestore emulator')
const database = `http://${host}/v1/projects/${project}/databases/(default)/documents`

const base64Json = (value) => Buffer.from(JSON.stringify(value)).toString('base64url')
const membership = (role, permissions = [], active = true) => ({ active, role, permissions })
const member = (uid) => `members/${uid}`

function emulatorUser(uid) {
  const now = Math.floor(Date.now() / 1000)
  return `${base64Json({ alg: 'none', typ: 'JWT' })}.${base64Json({
    aud: project, iss: `https://securetoken.google.com/${project}`, sub: uid, user_id: uid,
    iat: now, exp: now + 3600, auth_time: now, firebase: { sign_in_provider: 'custom' },
  })}.`
}

function firestoreValue(value) {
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
    write(null, 'catalog/part', { title: 'Brake pads', sku: 'PART-1', priceRupees: 100, onHand: 2, locationNames: ['Shelf 1'] }),
    write(null, 'roomCatalog/active', { datasetId: 'test-dataset', generation: 'g1' }),
    write(null, 'stockBalances/part', { datasetId: 'test-dataset', onHand: 2, revision: 0, operationId: '', allocationDesignationId: '', allocatedQuantity: 0 }),
    write(null, 'stockBalances/part-two', { datasetId: 'test-dataset', onHand: 1, revision: 0, operationId: '', allocationDesignationId: '', allocatedQuantity: 0 }),
    write(null, 'privateProducts/part', { buyingPriceRupees: 65 }),
    write(null, 'sales/admin-receipt', { actorUid: 'admin', cashRupees: 100 }),
    write(null, 'sales/owner-receipt', { actorUid: 'owner', cashRupees: 100 }),
  ])
})

test('catalog and sensitive documents enforce the active role and specific read grants', async () => {
  for (const uid of ['admin', 'owner', 'staff']) {
    await read(uid, 'catalog/part')
  }
  for (const uid of ['inactive', 'non-member']) {
    await denied(uid, 'catalog/part')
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

test('a selling-price edit commits with its receipt and competing edits preserve the proposal', async () => {
  await commitPriceEdit('admin', 'inactive-sync', 120, 403)
  await write(null, 'sync/sellingPrices', { datasetId: 'test-dataset' })
  const base = { title: 'Brake pads', sku: 'PART-1', priceRupees: 100, onHand: 2, locationNames: ['Shelf 1'] }
  await denied('admin', 'catalog/part', { ...base, priceRupees: 120, priceVersion: 1, priceOperationId: 'first' })
  await commitPriceEdit('staff', 'first', 120, 403)
  await commitPriceEdit('admin', 'first', 120)
  const receipt = await read('admin', 'priceEdits/first')
  assert.equal(receipt.fields.outcome.stringValue, 'confirmed')
  await commitPriceEdit('admin', 'first', 120, 403)
  await commitPriceEdit('admin', 'stale', 110, 403)
  await commitPriceEdit('admin', 'stale', 110, 200, true)
  const conflict = await read('admin', 'priceEdits/stale')
  assert.equal(conflict.fields.outcome.stringValue, 'conflict')
  assert.equal(conflict.fields.priceRupees.integerValue, '110')
  const confirmed = await read('staff', 'catalog/part')
  assert.equal(confirmed.fields.priceRupees.integerValue, '120')
  assert.equal(confirmed.fields.priceVersion.integerValue, '1')
  assert.equal(confirmed.fields.onHand.integerValue, '2')
})

async function commitPriceEdit(uid, id, priceRupees, expected = 200, stale = false) {
  const update = (path, data, mask) => ({
    update: { name: new URL(`${database}/${shop}/${path}`).pathname.slice(4), fields: firestoreFields(data) },
    ...(mask ? { updateMask: { fieldPaths: Object.keys(data) } } : {}),
  })
  const receipt = update(`priceEdits/${id}`, {
    actorUid: uid, datasetId: 'test-dataset', productId: 'part', sku: 'PART-1', basePriceRupees: 100, baseOperationId: '',
    priceRupees, outcome: stale ? 'conflict' : 'confirmed',
  })
  const writes = stale ? [receipt] : [
    receipt,
    update('catalog/part', { priceRupees, priceVersion: 1, priceOperationId: id }, true),
  ]
  const response = await fetch(`${database}:commit`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${emulatorUser(uid)}`, 'Content-Type': 'application/json' },
    body: JSON.stringify({ writes }), signal: AbortSignal.timeout(10_000),
  })
  assert.equal(response.status, expected, await response.text())
}

test('only active members can get public Room catalog generations and clients cannot publish', async () => {
  await write(null, member('owner'), membership('owner'))
  const manifest = 'roomCatalog/active'
  const page = 'roomCatalogGenerations/demo-generation/pages/0'
  await write(null, manifest, { wireVersion: 1 })
  await write(null, page, { payload: 'fixture' })
  for (const uid of ['admin', 'owner', 'staff']) {
    await read(uid, manifest)
    await read(uid, page)
    await denied(uid, manifest, { wireVersion: 2 })
    await denied(uid, page, { payload: 'altered' })
  }
  for (const uid of ['inactive', 'non-member']) {
    await denied(uid, manifest)
    await denied(uid, page)
  }
})

test('catalog changes require a current grant and an atomic revision, row and receipt', async () => {
  const generation = '66285319-cd9a-47b0-a847-2701c0f396e7'
  const datasetId = '8c746eb0-c3d4-4596-9437-ccc00f411199'
  const operationId = '416ca6e1-467b-4b8f-807f-f58e199c4908'
  const id = '85e67b76-379d-436a-afeb-7ba55f10c70c'
  const path = `roomCatalogEdits/${generation}`
  const key = `categories-${id}`
  const rowPath = `${path}/records/${key}`
  const receiptPath = `${path}/receipts/${operationId}`
  const head = { revision: 1, operationId }
  const row = { revision: 1, row: { id, name: 'Electrical' } }
  const receipt = { actorUid: 'admin', datasetId, revision: 1,
    fingerprint: 'f'.repeat(64), recordKeys: [key] }
  const mutations = [[path, head], [rowPath, row], [receiptPath, receipt]]

  await write(null, 'roomCatalog/active', { datasetId, generation })
  await denied('admin', path, head)
  await denied('admin', rowPath, row)
  await denied('admin', receiptPath, receipt)
  await commitCatalog('staff', mutations, 403)
  await commitCatalog('admin', [[path, head], [receiptPath, receipt]], 403)
  await commitCatalog('admin', [[path, head], [rowPath, { ...row, row: { ...row.row, buyingPriceRupees: 10 } }],
    [receiptPath, receipt]], 403)
  await commitCatalog('admin', mutations)
  await commitCatalog('admin', mutations, 403)
  for (const uid of ['admin', 'owner', 'staff']) await read(uid, rowPath)
  for (const uid of ['inactive', 'non-member']) await denied(uid, rowPath)
  await denied('staff', receiptPath)

  const revokedId = '58a4c77b-f7e1-4dff-9bd3-bec139b73afe'
  const revoked = [[path, { revision: 2, operationId: revokedId }],
    [rowPath, { revision: 2, row: { id, name: 'Ignition' } }],
    [`${path}/receipts/${revokedId}`, { ...receipt, actorUid: 'staff', revision: 2 }]]
  await write('admin', member('staff'), membership('staff', ['editProducts']))
  await write('admin', member('staff'), membership('staff'))
  await commitCatalog('staff', revoked, 403)
  assert.equal((await read('staff', rowPath)).fields.row.mapValue.fields.name.stringValue, 'Electrical')
})

async function commitCatalog(uid, mutations, expected = 200) {
  const writes = mutations.map(([path, data]) => ({
    update: { name: new URL(`${database}/${shop}/${path}`).pathname.slice(4), fields: firestoreFields(data) },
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

test('an Admin can confirm a catalog conflict once and only as one atomic decision', async () => {
  const generation = '66000000-0000-4000-8000-000000000001'
  const datasetId = '66000000-0000-4000-8000-000000000002'
  const conflictId = '66000000-0000-4000-8000-000000000003'
  const operationId = '66000000-0000-4000-8000-000000000004'
  const path = `roomCatalogEdits/${generation}`
  const conflictPath = `${path}/receipts/${conflictId}`
  const operationPath = `${path}/receipts/${operationId}`
  const conflict = { actorUid: 'staff', datasetId, revision: 0, fingerprint: 'a'.repeat(64),
    conflict: 'concurrent change', changes: '[]', current: '{}' }
  const resolution = { actorUid: 'admin', operationId, decision: 'confirmed', revision: 1 }
  const head = { revision: 1, operationId }
  const decision = { actorUid: 'admin', datasetId, revision: 1, fingerprint: 'a'.repeat(64),
    recordKeys: [], resolves: conflictId }
  await write(null, 'roomCatalog/active', { datasetId, generation })
  await write('admin', member('staff'), membership('staff', ['editProducts']))
  await write('staff', conflictPath, conflict)
  await read('admin', conflictPath)
  await denied('owner', conflictPath)
  await denied('admin', conflictPath, { ...conflict, resolution })
  await commitCatalog('admin', [[path, head], [operationPath, decision]], 403)
  await commitCatalog('admin', [[path, head], [operationPath, decision],
    [conflictPath, { ...conflict, changes: '{}', resolution }]], 403)
  await commitCatalog('staff', [[path, head], [operationPath, { ...decision, actorUid: 'staff' }],
    [conflictPath, { ...conflict, resolution: { ...resolution, actorUid: 'staff' } }]], 403)
  await commitCatalog('admin', [[path, head], [operationPath, decision], [conflictPath, { ...conflict, resolution }]])
  assert.equal((await read('staff', conflictPath)).fields.resolution.mapValue.fields.decision.stringValue, 'confirmed')

  const replayId = '66000000-0000-4000-8000-000000000005'
  await commitCatalog('admin', [[path, { revision: 2, operationId: replayId }],
    [`${path}/receipts/${replayId}`, { ...decision, revision: 2 }],
    [conflictPath, { ...conflict, resolution: { ...resolution, revision: 2, operationId: replayId } }]], 403)
  await write('admin', member('staff'), membership('staff'))
  await denied('staff', conflictPath)
})

test('private photo folder and references require the active Admin who owns the folder', async () => {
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
    await denied(uid, `${root}/products/part`)
    await denied(uid, `${root}/products`)
    await denied(uid, `${root}/receipts/operation1`)
  }
  await commitPhotoEdit('staff', root, 'operation1', 1, [], 403)
  await commitPhotoEdit('admin', root, 'operation1', 2, [], 403)
  await denied('admin', `${root}/products/part`, { version: 1, operationId: 'operation1', photos: [] })
  await commitPhotoEdit('admin', root, 'operation1', 1,
    [{ fileId: 'file-one', sha256: 'a'.repeat(64), sizeBytes: 300 }])
  assert.equal((await read('admin', `${root}/products/part`)).fields.version.integerValue, '1')
  await commitPhotoEdit('admin', root, 'operation1', 2, [], 403)
  await commitPhotoEdit('admin', root, 'operation2', 2, [])
  await write(null, member('admin'), membership('staff'))
  try { await denied('admin', `${root}/products/part`) }
  finally { await write(null, member('admin'), membership('admin')) }
})

test('stock movements pair an authorized receipt with one atomic balance update', async () => {
  await write(null, member('owner'), membership('owner'))
  await write(null, 'roomCatalog/active', { datasetId: 'test-dataset', generation: 'stock-test' })
  const saleId = 'sale-once'
  const saleReceipt = {
    actorUid: 'owner', datasetId: 'test-dataset', kind: 'sale',
    operationId: saleId, payloadJson: '{"saleId":"sale-once"}', saleId, recordedAt: 100, designationId: '',
    outcome: 'confirmed', conflict: '', lines: {
      part: { quantity: 2, beforeBalance: 2, resultBalance: 0, resultRevision: 1 },
      'part-two': { quantity: 1, beforeBalance: 1, resultBalance: 0, resultRevision: 1 },
    },
  }
  const balance = { datasetId: 'test-dataset', onHand: 0, revision: 1, operationId: saleId,
    allocationDesignationId: '', allocatedQuantity: 0 }
  const saleDocument = { actorUid: 'owner', datasetId: 'test-dataset', operationId: saleId,
    payloadJson: '{"saleId":"sale-once"}', stockLines: saleReceipt.lines, outcome: 'confirmed',
    saleId, primaryProductId: 'part' }
  await commitCatalog('owner', [
    ['stockBalances/part', balance], ['stockBalances/part-two', balance],
    ['stockOperations/' + saleId, saleReceipt], ['sales/' + saleId, saleDocument],
  ])
  assert.equal((await read('staff', 'stockBalances/part')).fields.onHand.integerValue, '0')
  assert.equal((await read('staff', 'stockBalances/part-two')).fields.onHand.integerValue, '0')
  await denied('staff', 'stockOperations/' + saleId)
  await read('admin', 'stockOperations/' + saleId)
  await read('admin', 'sales/' + saleId)
  await denied('staff', 'sales/' + saleId)
  await denied('owner', 'stockOperations/' + saleId, saleReceipt)

  const unpairedSaleId = 'sale-without-stock-change'
  const unpairedReceipt = { ...saleReceipt, operationId: unpairedSaleId, saleId: unpairedSaleId,
    payloadJson: '{"saleId":"sale-without-stock-change"}' }
  const unpairedDocument = { ...saleDocument, operationId: unpairedSaleId, saleId: unpairedSaleId,
    payloadJson: unpairedReceipt.payloadJson }
  await commitCatalog('owner', [
    ['stockOperations/' + unpairedSaleId, unpairedReceipt], ['sales/' + unpairedSaleId, unpairedDocument],
  ], 403)

  const arrivalId = 'arrival-denied'
  const arrival = { actorUid: 'owner', datasetId: 'test-dataset', productId: 'part', kind: 'arrival',
    operationId: arrivalId, payloadJson: '{"quantity":1}', quantity: 1,
    expectedBefore: 0, beforeBalance: 0, correctionKind: '', reason: '', saleId: '', designationId: '',
    outcome: 'confirmed', conflict: '', resultBalance: 1, resultRevision: 2 }
  await commitCatalog('owner', [
    ['stockBalances/part', { ...balance, onHand: 1, revision: 2, operationId: arrivalId }],
    ['stockOperations/' + arrivalId, arrival],
  ], 403)

  const acceptedArrivalId = 'arrival-accepted'
  const acceptedArrival = { ...arrival, actorUid: 'admin', operationId: acceptedArrivalId,
    quantity: 3, beforeBalance: 0, resultBalance: 3, resultRevision: 2 }
  await commitCatalog('admin', [
    ['stockBalances/part', { datasetId: 'test-dataset', onHand: 3, revision: 2, operationId: acceptedArrivalId,
      allocationDesignationId: '', allocatedQuantity: 0 }],
    ['stockOperations/' + acceptedArrivalId, acceptedArrival],
  ])
  assert.equal((await read('staff', 'stockBalances/part')).fields.onHand.integerValue, '3')

  const designatedBalance = { datasetId: 'test-dataset', onHand: 3, revision: 2,
    operationId: acceptedArrivalId, allocationDesignationId: 'offline-phone', allocatedQuantity: 2 }
  await commitCatalog('owner', [['stockBalances/part', { ...designatedBalance,
    allocationDesignationId: 'owner-phone', allocatedQuantity: 1 }]], 403)
  await commitCatalog('admin', [['stockBalances/part', designatedBalance]])
  await commitCatalog('admin', [['stockBalances/part', { ...designatedBalance, allocatedQuantity: 4 }]], 403)
  const onlineSaleId = 'sale-reserved-stock-denied'
  const onlineSaleReceipt = { ...saleReceipt, operationId: onlineSaleId, saleId: onlineSaleId,
    payloadJson: '{"saleId":"sale-reserved-stock-denied"}', lines: { part: {
      quantity: 2, beforeBalance: 3, resultBalance: 1, resultRevision: 3,
    } } }
  const onlineSaleDocument = { actorUid: 'owner', datasetId: 'test-dataset', operationId: onlineSaleId,
    payloadJson: onlineSaleReceipt.payloadJson, stockLines: onlineSaleReceipt.lines, outcome: 'confirmed',
    saleId: onlineSaleId, primaryProductId: 'part' }
  await commitCatalog('owner', [
    ['stockBalances/part', { ...designatedBalance, onHand: 1, revision: 3, operationId: onlineSaleId }],
    ['stockOperations/' + onlineSaleId, onlineSaleReceipt], ['sales/' + onlineSaleId, onlineSaleDocument],
  ], 403)

  const offlineSaleId = 'sale-designated-phone'
  const offlineSaleReceipt = { ...onlineSaleReceipt, operationId: offlineSaleId, saleId: offlineSaleId,
    payloadJson: '{"saleId":"sale-designated-phone","designationId":"offline-phone"}', designationId: 'offline-phone',
    lines: { part: { quantity: 2, beforeBalance: 3, resultBalance: 1, resultRevision: 3,
      allocatedBefore: 2, allocatedAfter: 0 } } }
  const offlineSaleDocument = { actorUid: 'owner', datasetId: 'test-dataset', operationId: offlineSaleId,
    payloadJson: offlineSaleReceipt.payloadJson, stockLines: offlineSaleReceipt.lines, outcome: 'confirmed',
    saleId: offlineSaleId, primaryProductId: 'part' }
  await commitCatalog('owner', [
    ['stockBalances/part', { ...designatedBalance, onHand: 1, revision: 3, operationId: offlineSaleId,
      allocationDesignationId: '', allocatedQuantity: 0 }],
    ['stockOperations/' + offlineSaleId, offlineSaleReceipt], ['sales/' + offlineSaleId, offlineSaleDocument],
  ])

  const invalidSaleId = 'sale-oversell'
  const invalidSale = { ...saleReceipt, operationId: invalidSaleId, saleId: invalidSaleId,
    outcome: 'conflict', conflict: 'insufficient-stock', lines: { part: {
      quantity: 1, beforeBalance: 0, resultBalance: 0, resultRevision: 1,
    }, 'part-two': { quantity: 1, beforeBalance: 0, resultBalance: 0, resultRevision: 1 } } }
  await commitCatalog('owner', [['stockOperations/' + invalidSaleId, invalidSale]])
  assert.equal((await read('admin', 'stockBalances/part')).fields.onHand.integerValue, '1')
  assert.equal((await read('admin', 'stockBalances/part-two')).fields.onHand.integerValue, '0')
})

test('a new product stock head starts at the confirmed opening stock', async () => {
  const datasetId = 'opening-stock-test'
  const generation = 'opening-stock-fixture'
  const productId = 'opening-stock-product'
  const head = { datasetId, onHand: 4, revision: 0, operationId: '',
    allocationDesignationId: '', allocatedQuantity: 0 }
  const path = 'stockBalances/' + productId

  await write(null, 'roomCatalog/active', { datasetId, generation })
  await denied('owner', path, head)
  await write(null, 'roomCatalogEdits/' + generation + '/records/products-' + productId,
    { revision: 1, row: { id: productId, quantity: 4, archived: false } })
  await denied('owner', path, { ...head, onHand: 5 })
  await write('owner', path, head)
  assert.equal((await read('staff', path)).fields.onHand.integerValue, '4')
})

test('only one competing online sale can commit for the last piece', async () => {
  const datasetId = 'stock-competition'
  const productId = 'last-piece'
  const productPath = 'stockBalances/' + productId
  const initial = { datasetId, onHand: 1, revision: 0, operationId: '',
    allocationDesignationId: '', allocatedQuantity: 0 }
  await write(null, 'roomCatalog/active', { datasetId, generation: 'race-fixture' })
  await write(null, member('second-owner'), membership('owner'))
  await write(null, productPath, initial)
  await request('owner', 'stockOperations/checkout-race-first', undefined, 404)
  await denied('staff', 'stockOperations/checkout-race-first')

  async function attempt(actorUid, saleId) {
    const payloadJson = JSON.stringify({ saleId })
    const lines = { [productId]: { quantity: 1, beforeBalance: 1, resultBalance: 0, resultRevision: 1 } }
    return commitCatalog(actorUid, [
      [productPath, { ...initial, onHand: 0, revision: 1, operationId: saleId }],
      ['stockOperations/' + saleId, { actorUid, datasetId, kind: 'sale',
        operationId: saleId, payloadJson, saleId, recordedAt: 100, designationId: '',
        outcome: 'confirmed', conflict: '', lines }],
      ['sales/' + saleId, { actorUid, datasetId, operationId: saleId, saleId, payloadJson,
        stockLines: lines, outcome: 'confirmed', primaryProductId: productId }],
    ], [200, 403])
  }

  const statuses = await Promise.all([
    attempt('owner', 'checkout-race-first'),
    attempt('second-owner', 'checkout-race-second'),
  ])
  assert.deepEqual(statuses.toSorted(), [200, 403])
  const winner = statuses[0] === 200 ? 'checkout-race-first' : 'checkout-race-second'
  const loser = statuses[0] === 200 ? 'checkout-race-second' : 'checkout-race-first'
  assert.equal((await read('staff', productPath)).fields.onHand.integerValue, '0')
  assert.equal((await read('admin', productPath)).fields.operationId.stringValue, winner)
  await read('admin', 'sales/' + winner)
  await request('admin', 'sales/' + loser, undefined, 404)
})

async function commitPhotoEdit(uid, root, operationId, version, photos, expected = 200) {
  const productId = 'part'
  const update = (path, data) => ({
    update: { name: new URL(`${database}/${shop}/${root}/${path}`).pathname.slice(4), fields: firestoreFields(data) },
  })
  const response = await fetch(`${database}:commit`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${emulatorUser(uid)}`, 'Content-Type': 'application/json' },
    body: JSON.stringify({ writes: [
      update(`products/${productId}`, { operationId, version, photos }),
      update(`receipts/${operationId}`, { productId, version }),
    ] }), signal: AbortSignal.timeout(10_000),
  })
  assert.equal(response.status, expected, await response.text())
}
