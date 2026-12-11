import assert from 'node:assert/strict'
import { test } from 'node:test'
import { activationPlan, inventory, legacyIntentPlan, migrationOperationId, parseArgs, readRemote, seedPlan } from './live-sync-migrate.mjs'

const uuid = (n) => `00000000-0000-4000-8000-${String(n).padStart(12, '0')}`
const text = (value) => ({ stringValue: value })
const int = (value) => ({ integerValue: String(value) })
const bool = (value) => ({ booleanValue: value })
const list = (values = []) => ({ arrayValue: { values } })
const map = (fields = {}) => ({ mapValue: { fields } })

function product(id, overrides = {}) {
  return {
    id,
    sku: `BP-${id.toUpperCase()}`,
    price: 100,
    priceVersion: 0,
    priceOperationId: '',
    details: JSON.stringify({ title: 'synthetic part' }),
    locations: [],
    quantity: 1,
    threshold: null,
    archived: false,
    ...overrides,
  }
}

function roomExport(datasetId, revision, products) {
  return {
    datasetId,
    revision,
    catalog: {
      products,
      aliases: [],
      categories: [],
      attributes: [],
      options: [],
      makes: [],
      models: [],
      locations: [],
      templates: [],
    },
  }
}

function publicHead(id) {
  return {
    recordKey: text(`products-${id}`),
    fields: map({ id: text(id), sku: text(`BP-${id.toUpperCase()}`) }),
    stamps: map({}),
    deleted: bool(false),
    dependencies: list([]),
  }
}

function categoryHead(id) {
  return {
    recordKey: text(`categories-${id}`),
    fields: map({ id: text(id), name: text('synthetic category') }),
    stamps: map({}),
    deleted: bool(false),
    dependencies: list([]),
  }
}

function acceptedCart(id, fields = {}) {
  return {
    recordKey: text(`carts-${id}`),
    fields: map({
      cartId: text(id),
      number: int(1),
      originDeviceId: text('device-one'),
      originLabel: text('counter'),
      editVersion: int(1),
      lines: list([]),
      ...fields,
    }),
    stamps: map({}),
    deleted: bool(false),
    dependencies: list([]),
  }
}

function fakeDb(seed) {
  const writes = { put: 0, commit: 0, set: 0, delete: 0 }
  const root = 'projects/demo-bikepart-migrate/databases/(default)/documents/shops/test-shop'
  const name = (path) => (path ? `${root}/${path}` : root)
  const documents = new Map()
  for (const [path, fields] of Object.entries(seed)) {
    documents.set(path, { name: name(path), fields })
  }
  const spy = (kind) => () => {
    writes[kind] += 1
    throw new Error(`${kind} is not allowed in dry-run`)
  }
  return {
    root,
    name,
    async get(path) {
      return documents.get(path) ?? null
    },
    async list(path) {
      const prefix = path ? `${path}/` : ''
      const found = []
      for (const [docPath, document] of documents) {
        if (!docPath.startsWith(prefix)) continue
        if (docPath.slice(prefix.length).includes('/')) continue
        found.push(document)
      }
      return found
    },
    writes,
    put: spy('put'),
    commit: spy('commit'),
    set: spy('set'),
    delete: spy('delete'),
  }
}

function stripEmptyReadContainers(value) {
  if (Array.isArray(value)) return value.map(stripEmptyReadContainers)
  if (!value || typeof value !== 'object') return value
  const result = {}
  for (const [key, child] of Object.entries(value)) {
    result[key] = stripEmptyReadContainers(child)
  }
  if (result.mapValue && typeof result.mapValue === 'object' && !Array.isArray(result.mapValue)) {
    const fields = result.mapValue.fields
    if (fields && typeof fields === 'object' && !Array.isArray(fields) && Object.keys(fields).length === 0) {
      delete result.mapValue.fields
    }
  }
  if (result.arrayValue && typeof result.arrayValue === 'object' && !Array.isArray(result.arrayValue)) {
    if (Array.isArray(result.arrayValue.values) && result.arrayValue.values.length === 0) {
      delete result.arrayValue.values
    }
  }
  return result
}

function normalizingDb(db) {
  const normalizeDocument = (document) => (document
    ? { ...document, fields: stripEmptyReadContainers(document.fields) }
    : document)
  return {
    ...db,
    async get(path) {
      return normalizeDocument(await db.get(path))
    },
    async list(path) {
      return (await db.list(path)).map(normalizeDocument)
    },
  }
}

const datasetA = uuid(10)
const datasetB = uuid(11)
const datasetC = uuid(12)
const datasetD = uuid(13)
const epoch = uuid(20)
const productOne = uuid(1)
const unknownStock = uuid(90)
const cartId = uuid(30)
const consistentCart = uuid(40)
const category = uuid(50)
const rawCart = uuid(60)

function baseSeed(datasetId = datasetA, generation = epoch) {
  return {
    'sync/live': {
      schemaVersion: int(2),
      minimumClientProtocol: int(2),
      datasetId: text(datasetId),
      epoch: text(generation),
      state: text('active'),
    },
    'roomCatalog/active': {
      wireVersion: int(1),
      datasetId: text(datasetId),
      generation: text(generation),
      sequence: int(1),
      pageCount: int(1),
      size: int(128),
      sha256: text('b'.repeat(64)),
    },
    [`roomCatalogGenerations/${generation}/pages/0`]: { index: int(0) },
    [`liveGenerations/${generation}/publicHeads/products-${productOne}`]: publicHead(productOne),
    [`liveGenerations/${generation}/publicHeads/categories-${category}`]: categoryHead(category),
    [`liveGenerations/${generation}/cartRecords/carts-${consistentCart}`]: acceptedCart(consistentCart),
    [`liveGenerations/${generation}/cartHeads/carts-${consistentCart}`]: acceptedCart(consistentCart),
  }
}

test('inventoryAcceptsConsistentShop', async () => {
  const db = fakeDb(baseSeed())
  const remote = await readRemote(db)
  const report = inventory({
    exports: [roomExport(datasetA, '7', [product(productOne)])],
    remote,
  })
  assert.deepEqual(report.domains.catalogIdentities.unknown, [])
  assert.deepEqual(report.domains.generation.epochs, [epoch])
  assert(!report.mismatches.some((entry) => entry.code === 'active-generation-pages-missing'))
  assert.deepEqual(report.mismatches, [])
  assert.equal(report.writes, 0)
  assert.deepEqual(db.writes, { put: 0, commit: 0, set: 0, delete: 0 })
})

test('cutoverSecondaryDatasetIsInformational', async () => {
  const seed = baseSeed()
  seed['roomCatalog/cutover'] = {
    datasetId: text(datasetA),
    secondaryDatasetId: text(datasetB),
    phase: text('complete'),
  }
  const db = fakeDb(seed)
  const remote = await readRemote(db)
  const report = inventory({
    exports: [roomExport(datasetA, '7', [product(productOne)])],
    remote,
  })
  assert.deepEqual(report.mismatches, [])
  assert.deepEqual(
    report.notes.filter((entry) => entry.code === 'cutover-secondary-dataset').map((entry) => entry.detail),
    [datasetB],
  )
  assert.deepEqual(report.sources.remote.cutover.datasets, [datasetA, datasetB])
  assert.deepEqual(report.domains.datasets.cutover, [datasetA, datasetB])
  assert.equal(report.writes, 0)
  assert.deepEqual(db.writes, { put: 0, commit: 0, set: 0, delete: 0 })
})

test('rawCartWithoutTerminalDoesNotMismatch', async () => {
  const seed = baseSeed()
  seed[`liveGenerations/${epoch}/cartRecords/carts-${rawCart}`] = {
    cartId: text(rawCart),
    number: int(5),
    originDeviceId: text('device-one'),
    originLabel: text('counter'),
    editVersion: int(1),
    lines: list([]),
  }
  seed[`liveGenerations/${epoch}/cartHeads/carts-${rawCart}`] = {
    cartId: text(rawCart),
    number: int(5),
    originDeviceId: text('device-one'),
    originLabel: text('counter'),
    editVersion: int(1),
    terminal: bool(true),
  }
  const db = fakeDb(seed)
  const remote = await readRemote(db)
  const report = inventory({
    exports: [roomExport(datasetA, '7', [product(productOne)])],
    remote,
  })
  assert(!report.mismatches.some((entry) => entry.code === 'cart-terminal-mismatch'))
  assert.deepEqual(report.mismatches, [])
  assert.equal(report.writes, 0)
  assert.deepEqual(db.writes, { put: 0, commit: 0, set: 0, delete: 0 })
})

test('preparingMarkerDoesNotRequireSeededHeads', async () => {
  const seed = baseSeed()
  seed['sync/live'] = { ...seed['sync/live'], state: text('preparing') }
  for (const key of Object.keys(seed)) {
    if (key.includes('/publicHeads/')) delete seed[key]
  }
  const db = fakeDb(seed)
  const remote = await readRemote(db)
  const report = inventory({
    exports: [roomExport(datasetA, '7', [product(productOne)])],
    remote,
  })
  assert.deepEqual(report.domains.catalogIdentities.missing, [])
  assert.deepEqual(report.mismatches, [])
  assert(!report.notes.some((entry) => entry.code === 'not-activated'))
  assert.equal(report.writes, 0)
  assert.deepEqual(db.writes, { put: 0, commit: 0, set: 0, delete: 0 })
})

test('inventoryReportsMismatchesWithoutWriting', async () => {
  const seed = baseSeed(datasetC)
  Object.assign(seed, {
    [`stockBalances/${unknownStock}`]: {
      datasetId: text(datasetA),
      onHand: int(1),
      revision: int(1),
      operationId: text('operation-stock'),
      allocationDesignationId: text(''),
      allocatedQuantity: int(0),
    },
    'sales/sale-one': {
      datasetId: text(datasetA),
      operationId: text('operation-sale'),
      saleId: text('sale-one'),
      outcome: text('completed'),
      primaryProductId: text(productOne),
      stockLines: map({ [unknownStock]: map({ quantity: int(1) }) }),
    },
    [`photoSync/${datasetD}`]: { folderId: text('synthetic-folder') },
    [`liveGenerations/${epoch}/cartRecords/carts-${cartId}`]: acceptedCart(cartId, {
      originDeviceId: text(''),
      originLabel: text(''),
    }),
  })
  const db = fakeDb(seed)
  const remote = await readRemote(db)
  const report = inventory({
    exports: [
      roomExport(datasetA, '7', [product(productOne)]),
      roomExport(datasetB, '8', [product(productOne)]),
    ],
    remote,
  })
  const codes = new Set(report.mismatches.map((entry) => entry.code))
  assert.deepEqual(codes, new Set([
    'room-dataset-mismatch',
    'remote-dataset-mismatch',
    'stock-identity-unknown',
    'sale-identity-unknown',
    'private-manifest-dataset-mismatch',
    'cart-origin-missing',
    'cart-head-missing',
  ]))
  assert.equal(report.writes, 0)
  assert.deepEqual(db.writes, { put: 0, commit: 0, set: 0, delete: 0 })
})

test('dryRunIsMandatory', () => {
  assert.throws(() => parseArgs(['demo-project', 'shop', 'one.json']), /only --dry-run and --seed-plan/)
  assert.throws(() => parseArgs(['--dry-run', '--bogus', 'demo-project', 'shop', 'one.json']), /only --dry-run and --seed-plan/)
  assert.throws(() => parseArgs(['--apply', 'demo-project', 'shop', 'one.json']), /only --dry-run and --seed-plan/)
  assert.deepEqual(parseArgs(['--dry-run', 'demo-project', 'shop', 'one.json', 'two.json']), {
    mode: 'dry-run',
    project: 'demo-project',
    shop: 'shop',
    sources: ['one.json', 'two.json'],
  })
  assert.deepEqual(parseArgs(['--seed-plan', 'demo-project', 'shop', 'one.json']), {
    mode: 'seed-plan',
    project: 'demo-project',
    shop: 'shop',
    sources: ['one.json'],
  })
})

test('reportNeverLeaksPrivateValues', async () => {
  const secret = 'a'.repeat(64)
  const leakCart = uuid(31)
  const seed = baseSeed()
  Object.assign(seed, {
    'stockCheckoutProofs/proof-one': { secret: text(secret), state: text('committed') },
    [`liveGenerations/${epoch}/privateHeads/productCosts-${productOne}`]: {
      recordKey: text(productOne),
      fields: map({ buyingPrice: text('12345') }),
    },
    [`liveGenerations/${epoch}/cartRecords/carts-${leakCart}`]: acceptedCart(leakCart, {
      number: int(2),
      customer: text('synthetic-customer-text'),
    }),
    [`liveGenerations/${epoch}/cartHeads/carts-${leakCart}`]: acceptedCart(leakCart, {
      number: int(2),
      customer: text('synthetic-customer-text'),
    }),
  })
  const db = fakeDb(seed)
  const remote = await readRemote(db)
  const report = inventory({
    exports: [roomExport(datasetA, '7', [product(productOne)])],
    remote,
  })
  const serialized = JSON.stringify(report)
  assert(!serialized.includes(secret))
  assert(!serialized.includes('12345'))
  assert(!serialized.includes('synthetic-customer-text'))
  assert.equal(report.writes, 0)
  assert.deepEqual(db.writes, { put: 0, commit: 0, set: 0, delete: 0 })
})

test('dryRunDoesNotWriteAndFlagsDifferentDatasets', async () => {
  const seed = baseSeed(datasetA)
  seed[`stockBalances/${productOne}`] = {
    datasetId: text(datasetA),
    onHand: int(1),
    revision: int(1),
    operationId: text('operation-stock'),
    allocationDesignationId: text(''),
    allocatedQuantity: int(0),
  }
  const db = fakeDb(seed)
  const remote = await readRemote(db)
  const report = inventory({
    exports: [roomExport(datasetB, '9', [product(productOne)])],
    remote,
  })
  assert.equal(report.binding.decision, 'blocked')
  assert.ok(report.binding.reasons.includes('independent-nonempty-datasets'))
  assert.equal(report.binding.selectedDatasetId, null)
  assert.deepEqual(
    report.binding.candidates.find((candidate) => candidate.source === 'room' && candidate.datasetId === datasetB),
    { source: 'room', datasetId: datasetB, revision: '9', productCount: 1, nonEmpty: true },
  )
  assert.deepEqual(
    report.binding.candidates.find((candidate) => candidate.source === 'remote' && candidate.datasetId === datasetA),
    { source: 'remote', datasetId: datasetA, revision: null, productCount: null, nonEmpty: true },
  )
  assert.ok(report.mismatches.some((entry) => entry.code === 'remote-dataset-mismatch'))
  assert.equal(report.writes, 0)
  assert.deepEqual(db.writes, { put: 0, commit: 0, set: 0, delete: 0 })
})

test('independentRoomDatasetsDoNotSelectLargestRevision', async () => {
  const db = fakeDb({})
  const remote = await readRemote(db)
  const report = inventory({
    exports: [
      roomExport(datasetB, '9', [product(productOne)]),
      roomExport(datasetC, '2', [product(productOne)]),
    ],
    remote,
  })
  assert.equal(report.binding.decision, 'blocked')
  assert.ok(report.binding.reasons.includes('independent-room-datasets'))
  assert.equal(report.binding.selectedDatasetId, null)
  assert.equal(report.binding.winner, undefined)
  assert.ok(report.binding.candidates.every((candidate) => !('winner' in candidate)))
  assert.deepEqual(
    report.binding.candidates.map(({ source, datasetId, revision }) => ({ source, datasetId, revision })),
    [
      { source: 'room', datasetId: datasetB, revision: '9' },
      { source: 'room', datasetId: datasetC, revision: '2' },
    ],
  )
  assert.equal(report.writes, 0)
  assert.deepEqual(db.writes, { put: 0, commit: 0, set: 0, delete: 0 })
})

test('matchingSingleDatasetIsBindable', async () => {
  const db = fakeDb(baseSeed(datasetA))
  const remote = await readRemote(db)
  const report = inventory({
    exports: [roomExport(datasetA, '7', [product(productOne)])],
    remote,
  })
  assert.equal(report.binding.decision, 'bindable')
  assert.deepEqual(report.binding.reasons, [])
  assert.equal(report.binding.selectedDatasetId, null)
})

test('identityMismatchRequiresExplicitReconciliation', async () => {
  const db = fakeDb(baseSeed(datasetA))
  const remote = await readRemote(db)
  const report = inventory({
    exports: [roomExport(datasetA, '7', [product(productOne, { sku: 'SKU-OTHER' })])],
    remote,
  })
  assert.equal(report.binding.decision, 'blocked')
  assert.equal(report.binding.identityReconciliationRequired, true)
  assert.ok(report.binding.reasons.includes('identity-reconciliation-required'))
  assert.equal(report.binding.selectedDatasetId, null)
})

const openingOp = uuid(70)
const saleOp = uuid(71)

function restFieldsOf(operation) {
  return operation.fields?.fields?.mapValue?.fields
}

function applySeedOperations(seed, operations) {
  const next = { ...seed }
  for (const operation of operations) {
    if (!operation.fields) continue
    next[operation.path] = operation.fields
  }
  return next
}

function migratableExport() {
  return {
    datasetId: datasetA,
    revision: '7',
    catalog: {
      products: [product(productOne, {
        quantity: 4,
        buyingPrice: 2500,
        details: JSON.stringify({ title: 'synthetic part' }),
      })],
      aliases: [],
      categories: [],
      attributes: [],
      options: [],
      makes: [],
      models: [],
      locations: [],
      templates: [],
    },
    stock: {
      balances: [{ productId: productOne, onHand: 4 }],
      operations: [
        {
          productId: productOne,
          operationId: openingOp,
          kind: 'opening',
          quantity: 10,
          recordedAtMillis: 1000,
          expectedBefore: 0,
          beforeBalance: 0,
          resultBalance: 10,
          resultRevision: 1,
        },
        {
          productId: productOne,
          operationId: saleOp,
          kind: 'sale',
          quantity: 6,
          saleId: 'sale-one',
          recordedAtMillis: 2000,
          expectedBefore: 10,
          beforeBalance: 10,
          resultBalance: 4,
          resultRevision: 2,
        },
      ],
    },
    sales: [{
      saleId: 'sale-one',
      operationId: saleOp,
      datasetId: datasetA,
      outcome: 'confirmed',
      recordedAtMillis: 2000,
      primaryProductId: productOne,
    }],
  }
}

function resumableSeed() {
  const seed = baseSeed()
  delete seed[`liveGenerations/${epoch}/publicHeads/products-${productOne}`]
  Object.assign(seed, {
    'catalog/page-one': { sha256: text('c'.repeat(64)) },
    'roomCatalogEdits/gen-one': { revision: text('3') },
    'roomCatalogEdits/gen-one/records/record-one': { recordKey: text(`products-${productOne}`) },
    'roomCatalogEdits/gen-one/receipts/receipt-one': { datasetId: text(datasetA) },
    [`liveGenerations/${epoch}/requests/request-one`]: { operationId: text('request-one') },
    [`liveGenerations/${epoch}/results/result-one`]: { operationId: text('result-one') },
    [`photoSync/${datasetA}`]: { ownerUid: text('owner-one') },
    [`photoSync/${datasetA}/products/${productOne}`]: { state: text('synced') },
    [`photoSync/${datasetA}/receipts/receipt-one`]: { state: text('synced') },
    'sales/sale-one': {
      datasetId: text(datasetA),
      operationId: text(saleOp),
      saleId: text('sale-one'),
      outcome: text('confirmed'),
      primaryProductId: text(productOne),
      stockLines: map({ [productOne]: map({ quantity: int(6) }) }),
    },
  })
  return seed
}

test('migrationIsResumableAndDoesNotReissueSales', async () => {
  const exported = migratableExport()
  const seed = resumableSeed()

  const previewRemote = await readRemote(fakeDb(seed))
  const preview = seedPlan({ exports: [exported], remote: previewRemote })
  const openingPreview = preview.operations.find((operation) => operation.path === `stockOperations/${openingOp}`)
  assert.ok(openingPreview, 'the absent opening receipt is planned')
  assert.equal(openingPreview.operationId, openingOp, 'original opening operation id is preserved')
  seed[`stockOperations/${openingOp}`] = openingPreview.fields

  const db = fakeDb(seed)
  const remote = await readRemote(db)
  const plan = seedPlan({ exports: [exported], remote })
  const again = seedPlan({ exports: [exported], remote })
  assert.deepEqual(plan, again, 'seed planning is deterministic')
  assert.equal(plan.mode, 'seed-plan')
  assert.equal(plan.writes, 0)
  assert.equal(plan.datasetId, datasetA)
  assert.equal(plan.revision, '7')
  assert.equal(plan.epoch, epoch)
  assert.equal(plan.seedDigest, again.seedDigest)

  const headPath = `liveGenerations/${epoch}/publicHeads/products-${productOne}`
  const head = plan.operations.find((operation) => operation.path === headPath)
  assert.ok(head, 'the original public product head is planned')
  assert.equal(head.recordKey, `products-${productOne}`)
  assert.equal(head.audience, 'public')
  assert.equal(head.kind, 'head')
  assert.equal(restFieldsOf(head).id.stringValue, productOne)
  assert.equal(head.operationId, migrationOperationId(datasetA, 'head', `products-${productOne}`))
  assert.ok(!('quantity' in restFieldsOf(head)), 'stock is not copied into the public head')
  assert.ok(!('buyingPrice' in restFieldsOf(head)), 'private cost is not copied into the public head')

  const privatePath = `liveGenerations/${epoch}/privateHeads/productCosts-${productOne}`
  const privateHead = plan.operations.find((operation) => operation.path === privatePath)
  assert.ok(privateHead, 'the private cost head is planned')
  assert.equal(privateHead.audience, 'private')
  assert.equal(privateHead.recordKey, `productCosts-${productOne}`)
  assert.equal(privateHead.redacted, true)
  assert.equal(privateHead.fields, undefined)

  const balanceOperations = plan.operations.filter((operation) => operation.path === `stockBalances/${productOne}`)
  assert.equal(balanceOperations.length, 1, 'exactly one stock baseline is written')
  assert.equal(balanceOperations[0].fields.onHand.integerValue, '4', 'baseline is the post-sale balance')
  assert.equal(balanceOperations[0].fields.revision.integerValue, '0')
  assert.equal(balanceOperations[0].fields.operationId.stringValue, '')
  assert.ok(!plan.operations.some((operation) => operation.path === `stockOperations/${openingOp}`), 'the existing opening receipt is not reissued')

  const forbidden = ['sales/', 'stockCheckoutAttempts/', 'stockCheckoutProofs/', 'offlineSaleReviews/', 'photoSync/', 'catalog/', 'roomCatalogEdits/', 'sync/live']
  for (const operation of plan.operations) {
    assert.ok(!forbidden.some((prefix) => operation.path.startsWith(prefix)), `forbidden target ${operation.path}`)
    assert.ok(!operation.path.includes('/requests/') && !operation.path.includes('/results/'), `forbidden target ${operation.path}`)
    if (operation.kind === 'stock-history') {
      assert.notEqual(operation.fields.kind.stringValue, 'sale', 'an existing sale is never duplicated as stock history')
      assert.equal(operation.fields.historical.booleanValue, true)
      assert.equal(operation.fields.migration.stringValue, 'imported-history')
    }
  }

  assert.deepEqual(plan.preserved.sales.ids, ['sale-one'])
  assert.equal(plan.preserved.sales.count, 1)
  assert.deepEqual(plan.preserved.legacyQueues.editGenerations, [
    { generation: 'gen-one', revision: '3', records: 1, receipts: 1 },
  ])
  assert.equal(plan.preserved.legacyQueues.catalog, 1)
  assert.deepEqual(plan.preserved.privateManifests, [
    { datasetId: datasetA, ownerPresent: true, products: 1, receipts: 1 },
  ])
  assert.equal(plan.preserved.results.count, 1)
  assert.deepEqual(plan.blocking, [])
  assert.deepEqual(db.writes, { put: 0, commit: 0, set: 0, delete: 0 })

  const applyPlan = seedPlan({ exports: [exported], remote, includePrivate: true })
  assert.equal(applyPlan.seedDigest, plan.seedDigest, 'redaction does not change the seed digest')
  const appliedSeed = applySeedOperations(seed, applyPlan.operations)
  const appliedDb = fakeDb(appliedSeed)
  const appliedRemote = await readRemote(appliedDb)
  const applied = seedPlan({ exports: [exported], remote: appliedRemote, includePrivate: true })
  assert.deepEqual(applied.operations, [], 're-planning after apply is empty')
  assert.equal(applied.seedDigest, plan.seedDigest, 'seed digest is stable across resume')
  for (const operation of applyPlan.operations) {
    assert.ok(appliedSeed[operation.path], `operation still resolvable at ${operation.path}`)
  }
  assert.deepEqual(db.writes, { put: 0, commit: 0, set: 0, delete: 0 })
})

test('seedDoesNotLeakPrivateCosts', async () => {
  const seed = baseSeed()
  delete seed[`liveGenerations/${epoch}/publicHeads/products-${productOne}`]
  seed[`liveGenerations/${epoch}/cartRecords/carts-${cartId}`] = acceptedCart(cartId, {
    customer: text('synthetic-customer-text'),
  })
  const exported = {
    ...roomExport(datasetA, '4', [product(productOne, { quantity: 3, buyingPrice: 98765 })]),
    stock: { balances: [{ productId: productOne, onHand: 3 }] },
  }
  const db = fakeDb(seed)
  const remote = await readRemote(db)
  const plan = seedPlan({ exports: [exported], remote })
  const again = seedPlan({ exports: [exported], remote })
  assert.deepEqual(plan, again)
  assert.equal(plan.seedDigest, again.seedDigest)

  const serialized = JSON.stringify(plan)
  assert.ok(!serialized.includes('98765'), 'default plan does not expose the buying price')
  assert.ok(!serialized.includes('synthetic-customer-text'), 'default plan does not expose customer text')

  const privatePath = `liveGenerations/${epoch}/privateHeads/productCosts-${productOne}`
  const redacted = plan.operations.find((operation) => operation.path === privatePath)
  assert.equal(redacted.redacted, true)
  assert.equal(redacted.fields, undefined)
  assert.equal(typeof redacted.fieldsSha256, 'string')
  assert.equal(redacted.fieldsSha256.length, 64)

  const authorized = seedPlan({ exports: [exported], remote, includePrivate: true })
  const exposed = authorized.operations.find((operation) => operation.path === privatePath)
  assert.equal(exposed.redacted, undefined)
  assert.equal(exposed.fieldsSha256, redacted.fieldsSha256, 'digest is over unredacted content')
  assert.equal(restFieldsOf(exposed).buyingPrice.integerValue, '98765')
  assert.equal(authorized.seedDigest, plan.seedDigest)
  assert.deepEqual(db.writes, { put: 0, commit: 0, set: 0, delete: 0 })
})

test('seedPlanBlocksMissingOrConflictingSaleHistory', async () => {
  const seed = baseSeed()
  delete seed[`liveGenerations/${epoch}/publicHeads/products-${productOne}`]
  seed[`stockBalances/${productOne}`] = {
    datasetId: text(datasetA),
    onHand: int(9),
    revision: int(1),
    operationId: text('operation-stock'),
    allocationDesignationId: text(''),
    allocatedQuantity: int(0),
  }
  const exported = {
    ...roomExport(datasetA, '5', [product(productOne, { quantity: 4 })]),
    stock: { balances: [{ productId: productOne, onHand: 4 }] },
    sales: [{ saleId: 'sale-missing', operationId: uuid(72), datasetId: datasetA }],
  }
  const db = fakeDb(seed)
  const remote = await readRemote(db)
  const plan = seedPlan({ exports: [exported], remote })
  assert.deepEqual(plan.blocking, ['sale-history-missing', 'stock-balance-conflict'])
  assert.ok(!plan.operations.some((operation) => operation.path === `stockBalances/${productOne}`), 'conflicting balance is withheld')
  assert.ok(!plan.operations.some((operation) => operation.path.startsWith('sales/')))
  assert.deepEqual(db.writes, { put: 0, commit: 0, set: 0, delete: 0 })
})

test('duplicateSameDatasetExportIsNotSilentlyDropped', async () => {
  const productTwo = uuid(2)
  const conflictingSeed = baseSeed()
  delete conflictingSeed[`liveGenerations/${epoch}/publicHeads/products-${productOne}`]
  const conflictingDb = fakeDb(conflictingSeed)
  const conflictingRemote = await readRemote(conflictingDb)
  const conflictingPlan = seedPlan({
    exports: [
      roomExport(datasetA, '7', [product(productOne)]),
      roomExport(datasetA, '7', [product(productTwo)]),
    ],
    remote: conflictingRemote,
  })
  assert.ok(conflictingPlan.blocking.includes('duplicate-export-dataset'))
  assert.deepEqual(
    conflictingPlan.notes
      .filter((entry) => entry.code === 'duplicate-export-dataset')
      .map((entry) => entry.detail),
    [datasetA],
  )
  assert.ok(!conflictingPlan.operations.some((operation) => (
    operation.kind === 'head' || operation.kind === 'stock-balance'
  )), 'ambiguous catalog and stock families are withheld')
  assert.deepEqual(conflictingDb.writes, { put: 0, commit: 0, set: 0, delete: 0 })

  const identicalSeed = baseSeed()
  delete identicalSeed[`liveGenerations/${epoch}/publicHeads/products-${productOne}`]
  const identicalDb = fakeDb(identicalSeed)
  const identicalRemote = await readRemote(identicalDb)
  const identicalPlan = seedPlan({
    exports: [
      roomExport(datasetA, '7', [product(productOne)]),
      roomExport(datasetA, '7', [product(productOne)]),
    ],
    remote: identicalRemote,
  })
  assert.ok(!identicalPlan.blocking.includes('duplicate-export-dataset'))
  assert.deepEqual(
    identicalPlan.notes
      .filter((entry) => entry.code === 'duplicate-export-identical')
      .map((entry) => entry.detail),
    [datasetA],
  )
  assert.equal(identicalPlan.operations.filter((operation) => (
    operation.path === `liveGenerations/${epoch}/publicHeads/products-${productOne}`
  )).length, 1)
  assert.deepEqual(identicalDb.writes, { put: 0, commit: 0, set: 0, delete: 0 })
})

test('legacyPendingIntentConvertedOnce', async () => {
  const productTwo = uuid(2)
  const productThree = uuid(3)
  const legacyGeneration = epoch
  const staleGeneration = 'gen-j4-stale'
  const legacyCatalogOp = uuid(80)
  const legacyPhotoOp = uuid(81)
  const recordedTime = 1_111

  const rowOf = (id, extra = {}) => map({
    id: text(id),
    sku: text(`BP-${id.toUpperCase()}`),
    price: int(100),
    priceVersion: int(0),
    priceOperationId: text(''),
    details: text(JSON.stringify({ title: 'synthetic part' })),
    locations: list([]),
    threshold: { nullValue: null },
    archived: bool(false),
    ...extra,
  })

  const seed = baseSeed()
  delete seed[`liveGenerations/${epoch}/publicHeads/products-${productOne}`]
  Object.assign(seed, {
    [`roomCatalogEdits/${legacyGeneration}`]: { revision: int(3) },
    [`roomCatalogEdits/${legacyGeneration}/records/products-${productOne}`]: {
      revision: int(3),
      row: rowOf(productOne, { recordedAtMillis: int(recordedTime) }),
    },
    [`roomCatalogEdits/${legacyGeneration}/records/products-${productTwo}`]: {
      revision: int(2),
      row: rowOf(productTwo),
    },
    [`roomCatalogEdits/${legacyGeneration}/receipts/${legacyCatalogOp}`]: {
      actorUid: text('actor-j4'),
      datasetId: text(datasetA),
      revision: int(3),
      recordKeys: list([text(`products-${productOne}`)]),
    },
    [`roomCatalogEdits/${staleGeneration}`]: { revision: int(1) },
    [`roomCatalogEdits/${staleGeneration}/records/products-${productThree}`]: {
      revision: int(1),
      row: rowOf(productThree, { sku: text('BP-STALE') }),
    },
    [`photoSync/${datasetA}`]: { ownerUid: text('owner-j4') },
    [`photoSync/${datasetA}/products/${productOne}`]: {
      operationId: text(legacyPhotoOp),
      version: int(4),
      photos: list([map({
        fileId: text('file-secret-j4'),
        sha256: text('a'.repeat(64)),
        sizeBytes: int(1234),
      })]),
    },
  })

  const exported = roomExport(datasetA, '9', [product(productOne)])
  const catalogPath = `liveGenerations/${epoch}/publicHeads/products-${productOne}`
  const unversionedCatalogPath = `liveGenerations/${epoch}/publicHeads/products-${productTwo}`
  const staleCatalogPath = `liveGenerations/${epoch}/publicHeads/products-${productThree}`
  const photoPath = `liveGenerations/${epoch}/privateHeads/productPhotos-${productOne}`
  const zeroWrites = { put: 0, commit: 0, set: 0, delete: 0 }
  const numericLeaves = (value) => {
    if (!value || typeof value !== 'object') return []
    if ('integerValue' in value) return [Number(value.integerValue)]
    if ('doubleValue' in value) return [Number(value.doubleValue)]
    return Object.values(value).flatMap(numericLeaves)
  }

  const db = fakeDb(seed)
  const remote = await readRemote(db)
  const plan = legacyIntentPlan({ exports: [exported], remote })
  const again = legacyIntentPlan({ exports: [exported], remote })
  assert.deepEqual(plan, again, 'legacy-intent planning is deterministic')
  assert.equal(plan.mode, 'legacy-intent-plan')
  assert.equal(plan.writes, 0)
  assert.equal(plan.epoch, epoch)
  assert.equal(plan.datasetId, datasetA)
  assert.equal(plan.convertedDigest, again.convertedDigest)
  assert.deepEqual(plan.blocking, [])
  assert.deepEqual(db.writes, zeroWrites)
  assert.ok(!plan.operations.some((operation) => operation.path === staleCatalogPath),
    'stale legacy generations are not converted')
  assert.ok(plan.notes.some((entry) => (
    entry.code === 'legacy-intent-stale-generation' && entry.detail === staleGeneration
  )), 'stale legacy generations are reported')

  const catalogOperation = plan.operations.find((operation) => operation.path === catalogPath)
  assert.ok(catalogOperation, 'the legacy catalog intent is converted')
  assert.equal(catalogOperation.audience, 'public')
  assert.equal(catalogOperation.kind, 'head')
  assert.equal(catalogOperation.recordKey, `products-${productOne}`)
  assert.equal(catalogOperation.operationId, legacyCatalogOp, 'the legacy receipt operation id is retained')
  assert.equal(catalogOperation.source, 'legacy-catalog-intent')
  assert.equal(catalogOperation.redacted, undefined)
  const catalogDocument = catalogOperation.fields
  assert.equal(catalogDocument.legacyIntent.booleanValue, true)
  assert.equal(catalogDocument.legacyGeneration.stringValue, legacyGeneration)
  assert.equal(catalogDocument.legacyRevision.integerValue, '3')
  assert.equal(catalogDocument.legacyOperationId.stringValue, legacyCatalogOp)
  assert.equal(catalogDocument.legacyActorUid.stringValue, 'actor-j4')
  assert.equal(catalogDocument.recordedAtMillis.integerValue, String(recordedTime))
  assert.equal(catalogDocument.legacyUnversioned, undefined)
  assert.ok(!('recordedAtMillis' in catalogDocument.fields.mapValue.fields), 'time is provenance, not a field')
  assert.ok(!('editedAtMillis' in catalogDocument.fields.mapValue.fields))
  const idStamp = catalogDocument.stamps.mapValue.fields.id.mapValue.fields
  assert.equal(idStamp.editedAtMillis.stringValue, String(recordedTime), 'proven original time, not now')
  assert.equal(idStamp.actorId.stringValue, 'actor-j4')

  const unversionedOperation = plan.operations.find((operation) => operation.path === unversionedCatalogPath)
  assert.ok(unversionedOperation, 'unknown-time intent is still surfaced as recovery')
  const unversionedDocument = unversionedOperation.fields
  assert.equal(unversionedDocument.legacyUnversioned.booleanValue, true)
  assert.deepEqual(unversionedDocument.stamps.mapValue.fields, {})
  assert.equal(unversionedDocument.recordedAtMillis, undefined)
  assert.equal(unversionedDocument.legacyOperationId, undefined)
  assert.equal(unversionedDocument.legacyActorUid, undefined)
  assert.ok(numericLeaves(unversionedDocument).every((value) => value <= 1e12),
    'no fabricated clock value is written for unknown historical timestamps')
  assert.ok(plan.notes.some((entry) => (
    entry.code === 'legacy-unversioned-intent' && entry.detail === unversionedCatalogPath
  )))

  const photoOperation = plan.operations.find((operation) => operation.path === photoPath)
  assert.ok(photoOperation, 'the legacy photo intent is converted')
  assert.equal(photoOperation.audience, 'private')
  assert.equal(photoOperation.operationId, legacyPhotoOp)
  assert.equal(photoOperation.source, 'legacy-photo-intent')
  assert.equal(photoOperation.redacted, true)
  assert.equal(photoOperation.fields, undefined)
  assert.equal(photoOperation.fieldsSha256.length, 64)
  assert.ok(plan.notes.some((entry) => (
    entry.code === 'legacy-unversioned-intent' && entry.detail === photoPath
  )))
  const serialized = JSON.stringify(plan)
  assert.ok(!serialized.includes('file-secret-j4'), 'default plan never leaks photo file ids')
  assert.ok(!serialized.includes('fileId'), 'default plan never leaks photo identifiers')

  const authorized = legacyIntentPlan({ exports: [exported], remote, includePrivate: true })
  const exposed = authorized.operations.find((operation) => operation.path === photoPath)
  assert.equal(exposed.redacted, undefined)
  assert.equal(exposed.fieldsSha256, photoOperation.fieldsSha256, 'digest is over unredacted content')
  assert.equal(authorized.convertedDigest, plan.convertedDigest)
  const photoDocument = exposed.fields
  assert.equal(photoDocument.legacyIntent.booleanValue, true)
  assert.equal(photoDocument.legacyGeneration.stringValue, `photoSync:${datasetA}`)
  assert.equal(photoDocument.legacyActorUid.stringValue, 'owner-j4')
  assert.equal(photoDocument.legacyUnversioned.booleanValue, true)
  assert.deepEqual(photoDocument.stamps.mapValue.fields, {})
  assert.equal(photoDocument.dependencies.arrayValue.values[0].stringValue, `products-${productOne}`)
  const photoFields = photoDocument.fields.mapValue.fields
  assert.equal(photoFields.productId.stringValue, productOne)
  assert.equal(photoFields.operationId.stringValue, legacyPhotoOp)
  assert.equal(photoFields.version.stringValue, '4')
  assert.equal(photoFields.photos.arrayValue.values[0].mapValue.fields.fileId.stringValue, 'file-secret-j4')
  assert.equal(photoFields.photos.arrayValue.values[0].mapValue.fields.sizeBytes.stringValue, '1234')

  const applyPlan = legacyIntentPlan({ exports: [exported], remote, includePrivate: true })
  const appliedSeed = applySeedOperations(seed, applyPlan.operations)
  const appliedDb = fakeDb(appliedSeed)
  const appliedRemote = await readRemote(appliedDb)
  const applied = legacyIntentPlan({ exports: [exported], remote: appliedRemote, includePrivate: true })
  assert.deepEqual(applied.operations, [], 're-planning after conversion is empty')
  assert.deepEqual(applied.alreadyConverted, [catalogPath, unversionedCatalogPath, photoPath].sort())
  assert.equal(applied.convertedDigest, plan.convertedDigest, 'digest is stable across resume')
  assert.deepEqual(applied.blocking, [])
  for (const path of [catalogPath, unversionedCatalogPath, photoPath]) {
    assert.ok(appliedSeed[path], `converted head resolvable at ${path}`)
  }
  assert.deepEqual(db.writes, zeroWrites)
  assert.deepEqual(appliedDb.writes, zeroWrites)

  const conflictSeed = { ...seed }
  conflictSeed[photoPath] = {
    recordKey: text(`productPhotos-${productOne}`),
    fields: map({ productId: text(productOne), operationId: text('different-operation') }),
    stamps: map({}),
    deleted: bool(false),
    dependencies: list([]),
  }
  const conflictDb = fakeDb(conflictSeed)
  const conflictRemote = await readRemote(conflictDb)
  const conflict = legacyIntentPlan({ exports: [exported], remote: conflictRemote })
  assert.ok(conflict.blocking.includes(`legacy-intent-conflict:${photoPath}`))
  assert.ok(!conflict.operations.some((operation) => operation.path === photoPath),
    'a differing v2 head is never overwritten')
  assert.deepEqual(conflictDb.writes, zeroWrites)

  const unknownSeed = { ...seed }
  delete unknownSeed['roomCatalog/active']
  delete unknownSeed[`roomCatalogGenerations/${epoch}/pages/0`]
  const unknownDb = fakeDb(unknownSeed)
  const unknownRemote = await readRemote(unknownDb)
  const unknown = legacyIntentPlan({ exports: [exported], remote: unknownRemote })
  assert.ok(unknown.blocking.includes('legacy-intent-generation-unknown'))
  assert.ok(unknown.notes.some((entry) => (
    entry.code === 'legacy-intent-generation-unknown'
    && entry.detail === 'active legacy generation missing'
  )))
  assert.ok(!unknown.operations.some((operation) => operation.source === 'legacy-catalog-intent'),
    'no catalog edits are converted without the active generation')
  assert.ok(unknown.operations.some((operation) => operation.path === photoPath),
    'photo intents are unaffected by the missing active generation')
  assert.deepEqual(unknownDb.writes, zeroWrites)
})

test('legacyPendingIntentResumesBeforeActivationWithoutConvertingTwice', async () => {
  const legacyGeneration = uuid(71)
  const legacyCatalogOp = uuid(72)
  const trustedTime = 7_777
  const rowOf = (id, extra = {}) => map({
    id: text(id),
    sku: text(`BP-${id.toUpperCase()}`),
    price: int(100),
    priceVersion: int(0),
    priceOperationId: text(''),
    details: text(JSON.stringify({ title: 'synthetic part' })),
    locations: list([]),
    threshold: { nullValue: null },
    archived: bool(false),
    ...extra,
  })

  const seed = baseSeed(datasetA, legacyGeneration)
  delete seed['sync/live']
  delete seed[`liveGenerations/${legacyGeneration}/publicHeads/products-${productOne}`]
  Object.assign(seed, {
    [`roomCatalogEdits/${legacyGeneration}`]: { revision: int(2) },
    [`roomCatalogEdits/${legacyGeneration}/records/products-${productOne}`]: {
      revision: int(2),
      row: rowOf(productOne, { recordedAtMillis: int(trustedTime) }),
    },
    [`roomCatalogEdits/${legacyGeneration}/records/products-${uuid(2)}`]: {
      revision: int(2),
      row: rowOf(uuid(2)),
    },
    [`roomCatalogEdits/${legacyGeneration}/receipts/${legacyCatalogOp}`]: {
      actorUid: text('actor-resume'),
      datasetId: text(datasetA),
      revision: int(2),
      recordKeys: list([text(`products-${productOne}`)]),
    },
  })
  const exported = roomExport(datasetA, '9', [product(productOne)])
  const migrationEpoch = migrationOperationId(datasetA, 'epoch', datasetA)
  assert.notEqual(legacyGeneration, migrationEpoch)
  const trustedPath = `liveGenerations/${migrationEpoch}/publicHeads/products-${productOne}`
  const unversionedPath = `liveGenerations/${migrationEpoch}/publicHeads/products-${uuid(2)}`
  const zeroWrites = { put: 0, commit: 0, set: 0, delete: 0 }

  const db = fakeDb(seed)
  const remote = await readRemote(db)
  assert.equal(remote.epoch, legacyGeneration)
  const plan = legacyIntentPlan({ exports: [exported], remote })
  assert.deepEqual(plan.blocking, [])
  assert.equal(plan.epoch, migrationEpoch)
  assert.ok(plan.operations.some((operation) => operation.path === trustedPath))
  assert.ok(plan.operations.some((operation) => operation.path === unversionedPath))
  assert.deepEqual(db.writes, zeroWrites)

  const trusted = plan.operations.find((operation) => operation.path === trustedPath)
  assert.equal(trusted.operationId, legacyCatalogOp)
  assert.equal(trusted.fields.recordedAtMillis.integerValue, String(trustedTime))
  const unversioned = plan.operations.find((operation) => operation.path === unversionedPath)
  assert.equal(unversioned.fields.legacyUnversioned.booleanValue, true)
  assert.deepEqual(unversioned.fields.stamps.mapValue.fields, {})
  assert.ok(plan.notes.some((entry) => (
    entry.code === 'legacy-unversioned-intent' && entry.detail === unversionedPath
  )))

  const appliedSeed = applySeedOperations(seed, plan.operations)
  const appliedDb = fakeDb(appliedSeed)
  const appliedRemote = await readRemote(appliedDb)
  const resumed = legacyIntentPlan({ exports: [exported], remote: appliedRemote })
  assert.deepEqual(resumed.operations, [], 'resume must not convert the same held intent twice')
  assert.deepEqual(resumed.alreadyConverted, [trustedPath, unversionedPath].sort())
  assert.equal(resumed.convertedDigest, plan.convertedDigest)
  assert.deepEqual(appliedDb.writes, zeroWrites)

  const activation = activationPlan({ exports: [exported], remote: appliedRemote })
  const gate = activation.gates.find((entry) => entry.name === 'legacy-intents-settled')
  assert.ok(gate, 'the activation plan always reports the legacy-intent gate')
  assert.equal(gate.ok, true)
  assert.equal(gate.detail, 'settled')
})
test('activationIsOneAtomicMarkerAfterCompleteSeed', async () => {
  const productTwo = uuid(2)
  const zeroWrites = { put: 0, commit: 0, set: 0, delete: 0 }
  const exported = migratableExport()

  const seed = baseSeed()
  seed['sync/live'] = { ...seed['sync/live'], state: text('preparing') }
  delete seed[`liveGenerations/${epoch}/publicHeads/products-${productOne}`]
  seed['sales/sale-one'] = {
    datasetId: text(datasetA),
    operationId: text(saleOp),
    saleId: text('sale-one'),
    outcome: text('confirmed'),
    primaryProductId: text(productOne),
    stockLines: map({ [productOne]: map({ quantity: int(6) }) }),
  }

  const previewRemote = await readRemote(fakeDb(seed))
  const preview = seedPlan({ exports: [exported], remote: previewRemote, includePrivate: true })
  const appliedSeed = applySeedOperations(seed, preview.operations)
  const db = fakeDb(appliedSeed)
  const remote = await readRemote(db)

  const completedSeed = seedPlan({ exports: [exported], remote, includePrivate: true })
  const completedLegacy = legacyIntentPlan({ exports: [exported], remote })
  assert.deepEqual(completedSeed.operations, [], 'the seed is complete before activation')
  assert.deepEqual(completedSeed.blocking, [])
  assert.deepEqual(completedLegacy.operations, [], 'no legacy intent remains before activation')
  assert.deepEqual(completedLegacy.blocking, [])

  const blocked = activationPlan({ exports: [exported], remote })
  assert.equal(blocked.writes, 0)
  assert.equal(blocked.legacyWriters.blocked, false)
  assert.ok(blocked.blocking.includes('preflight-evidence-missing'))
  assert.deepEqual(blocked.operations, [])
  const rulesGate = blocked.gates.find((gate) => gate.name === 'rules-functions')
  assert.ok(rulesGate.blocking.includes('preflight-evidence-missing'))

  const preflight = {
    rulesVersion: 'rules-v2',
    functionsVersion: 'functions-v2',
    indexesVersion: 'indexes-v2',
    rulesSha256: 'a'.repeat(64),
    functionsSha256: 'b'.repeat(64),
    indexesSha256: 'c'.repeat(64),
    checklist: {
      'wire-backend-rules': true,
      'lww-normalization': true,
      'durable-deletion': true,
      'dependencies-atomicity': true,
      'table-coverage': true,
      'financial-regression': true,
      carts: true,
      'privacy-photos': true,
      'lifecycle-restore': true,
      'ui-end-to-end': true,
    },
    parityDigest: blocked.digests.parityDigest,
  }

  const plan = activationPlan({ exports: [exported], remote, preflight })
  const again = activationPlan({ exports: [exported], remote, preflight })
  assert.deepEqual(plan, again, 'activation planning is deterministic')
  assert.equal(plan.mode, 'activation-plan')
  assert.equal(plan.writes, 0)
  assert.deepEqual(plan.blocking, [])
  assert.deepEqual(plan.gates.map((gate) => gate.name), [
    'inventory',
    'dataset-binding',
    'seed-complete',
    'legacy-intents-settled',
    'history-parity',
    'origins',
    'rules-functions',
    'marker',
  ])
  assert.ok(plan.gates.every((gate) => gate.ok))
  assert.equal(plan.preflight.parityDigest, plan.digests.parityDigest)
  assert.match(plan.digests.parityDigest, /^[0-9a-f]{64}$/)

  assert.equal(plan.operations.length, 1)
  const operation = plan.operations[0]
  assert.equal(operation.path, 'sync/live')
  assert.equal(operation.atomic, true)
  assert.equal(operation.precondition.state, 'preparing')
  assert.equal(operation.precondition.exists, true)
  assert.equal(operation.createOnly, false)
  assert.equal(plan.marker.atomic, true)
  assert.equal(plan.marker.atomicWriteCount, 1)
  assert.equal(plan.marker.alreadyActivated, false)
  assert.equal(plan.legacyWriters.blocked, true)
  assert.equal(plan.legacyWriters.enforceVia, 'minimumClientProtocol')
  assert.equal(plan.legacyWriters.minimumClientProtocol, 2)
  assert.deepEqual(plan.legacyWriters.active, [])

  assert.deepEqual(plan.stage.publicHeads, { ...plan.stage.publicHeads, expected: 1, seeded: 1, pending: 0 })
  assert.deepEqual(plan.stage.privateHeads, { ...plan.stage.privateHeads, expected: 1, seeded: 1, pending: 0 })
  assert.deepEqual(plan.stage.stockBalances, { ...plan.stage.stockBalances, expected: 1, seeded: 1, pending: 0 })
  assert.deepEqual(plan.stage.stockHistory, { ...plan.stage.stockHistory, expected: 1, seeded: 1, pending: 0 })
  assert.equal(plan.stage.sales.count, 1)
  assert.deepEqual(plan.stage.sales.ids, ['sale-one'])
  assert.equal(plan.stage.carts.records, 1)
  assert.equal(plan.stage.carts.heads, 1)
  assert.equal(plan.stage.carts.originsMissing, 0)
  assert.deepEqual(plan.stage.legacyIntents, { converted: 0, pending: 0, unversioned: 0 })

  const fields = operation.fields
  const activationId = migrationOperationId(datasetA, 'activation', epoch)
  assert.equal(fields.schemaVersion.integerValue, '2')
  assert.equal(fields.minimumClientProtocol.integerValue, '2')
  assert.equal(fields.datasetId.stringValue, datasetA)
  assert.equal(fields.epoch.stringValue, epoch)
  assert.equal(fields.state.stringValue, 'active')
  assert.equal(fields.activationId.stringValue, activationId)
  assert.equal(operation.operationId, activationId)
  assert.equal(fields.seedDigest.stringValue, plan.digests.seedDigest)
  assert.equal(fields.convertedDigest.stringValue, plan.digests.convertedDigest)
  assert.equal(fields.parityDigest.stringValue, plan.digests.parityDigest)
  assert.equal(fields.legacyWriters.stringValue, 'blocked')
  assert.equal(fields.legacyCollections.stringValue, 'read-only')
  assert.equal(fields.counts.mapValue.fields.publicHeads.integerValue, '1')
  assert.equal(fields.counts.mapValue.fields.privateHeads.integerValue, '1')
  assert.equal(fields.counts.mapValue.fields.stockBalances.integerValue, '1')
  assert.equal(fields.counts.mapValue.fields.stockHistory.integerValue, '1')
  assert.equal(fields.counts.mapValue.fields.sales.integerValue, '1')
  assert.equal(fields.counts.mapValue.fields.carts.integerValue, '1')
  assert.equal(fields.activatedAtMillis, undefined)
  assert.equal(fields.recordedAtMillis, undefined)
  assert.equal(fields.editedAtMillis, undefined)
  assert.equal(plan.marker.fieldsSha256, plan.marker.fieldsSha256.toLowerCase())
  assert.match(plan.marker.fieldsSha256, /^[0-9a-f]{64}$/)

  const activatedSeed = applySeedOperations(appliedSeed, plan.operations)
  const activatedDb = fakeDb(activatedSeed)
  const activatedRemote = await readRemote(activatedDb)
  const resumed = activationPlan({ exports: [exported], remote: activatedRemote, preflight })
  assert.equal(resumed.marker.alreadyActivated, true)
  assert.equal(resumed.legacyWriters.blocked, true)
  assert.equal(resumed.marker.atomicWriteCount, 0)
  assert.deepEqual(resumed.operations, [], 'an activated marker is never written twice')
  assert.deepEqual(resumed.blocking, [])

  const incompleteSeed = { ...appliedSeed }
  delete incompleteSeed[`liveGenerations/${epoch}/publicHeads/products-${productOne}`]
  const incompleteRemote = await readRemote(fakeDb(incompleteSeed))
  const incomplete = activationPlan({ exports: [exported], remote: incompleteRemote, preflight })
  assert.equal(incomplete.legacyWriters.blocked, false)
  assert.ok(incomplete.blocking.includes('seed-incomplete'), 'an incomplete seed never activates')
  assert.deepEqual(incomplete.operations, [])

  const intentSeed = {
    ...appliedSeed,
    [`roomCatalogEdits/${epoch}`]: { revision: int(3) },
    [`roomCatalogEdits/${epoch}/records/products-${productTwo}`]: {
      revision: int(3),
      row: map({ id: text(productTwo), sku: text(`BP-${productTwo.toUpperCase()}`) }),
    },
  }
  const intentRemote = await readRemote(fakeDb(intentSeed))
  const intent = activationPlan({ exports: [exported], remote: intentRemote, preflight })
  assert.ok(intent.blocking.includes('legacy-intents-pending'), 'a pending legacy intent never activates')
  assert.deepEqual(intent.operations, [])

  const stale = activationPlan({
    exports: [exported],
    remote,
    preflight: { ...preflight, parityDigest: '0'.repeat(64) },
  })
  assert.ok(stale.blocking.includes('preflight-digest-stale'))
  assert.deepEqual(stale.operations, [])

  const emptyChecklist = activationPlan({
    exports: [exported],
    remote,
    preflight: { ...preflight, checklist: {} },
  })
  assert.ok(emptyChecklist.blocking.includes('preflight-checklist-incomplete'))
  assert.deepEqual(emptyChecklist.operations, [])

  const differentSeed = {
    ...appliedSeed,
    'sync/live': {
      schemaVersion: int(2),
      minimumClientProtocol: int(2),
      datasetId: text(datasetA),
      epoch: text(epoch),
      state: text('active'),
      activationId: text(migrationOperationId(datasetA, 'activation', uuid(99))),
      seedDigest: text('d'.repeat(64)),
      convertedDigest: text('e'.repeat(64)),
      parityDigest: text('f'.repeat(64)),
    },
  }
  const differentRemote = await readRemote(fakeDb(differentSeed))
  const different = activationPlan({ exports: [exported], remote: differentRemote, preflight })
  assert.ok(different.blocking.includes('already-activated-different-marker'))
  assert.deepEqual(different.operations, [])

  for (const candidate of [blocked, plan, resumed, incomplete, intent, stale, emptyChecklist, different]) {
    for (const candidateOperation of candidate.operations) {
      assert.equal(candidateOperation.path, 'sync/live', 'activation only ever writes the marker')
    }
  }
  assert.deepEqual(db.writes, zeroWrites)
  assert.deepEqual(activatedDb.writes, zeroWrites)
})

test('seedPlanConvergesWhenFirestoreOmitsEmptyContainers', async () => {
  const zeroWrites = { put: 0, commit: 0, set: 0, delete: 0 }
  const exported = migratableExport()
  const seed = baseSeed()
  delete seed[`liveGenerations/${epoch}/publicHeads/products-${productOne}`]
  seed['sales/sale-one'] = {
    datasetId: text(datasetA),
    operationId: text(saleOp),
    saleId: text('sale-one'),
    outcome: text('confirmed'),
    primaryProductId: text(productOne),
    stockLines: map({ [productOne]: map({ quantity: int(6) }) }),
  }

  const previewDb = normalizingDb(fakeDb(seed))
  const previewRemote = await readRemote(previewDb)
  const preview = seedPlan({ exports: [exported], remote: previewRemote, includePrivate: true })
  assert.ok(preview.operations.length > 0)

  const appliedSeed = applySeedOperations(seed, preview.operations)
  const db = normalizingDb(fakeDb(appliedSeed))
  const remote = await readRemote(db)
  const applied = seedPlan({ exports: [exported], remote, includePrivate: true })

  assert.deepEqual(applied.operations, [], 'the seed converges after the REST read normalization')
  assert.deepEqual(applied.blocking, [])
  assert.equal(applied.seedDigest, preview.seedDigest)
  assert.deepEqual(previewDb.writes, zeroWrites)
  assert.deepEqual(db.writes, zeroWrites)
})

test('seedAndLegacyPlansShareLegacyAnnotatedHead', async () => {
  const legacyCatalogOp = uuid(80)
  const zeroWrites = { put: 0, commit: 0, set: 0, delete: 0 }
  const rowOf = (id) => map({
    id: text(id),
    sku: text(`BP-${id.toUpperCase()}`),
    price: int(100),
    priceVersion: int(0),
    priceOperationId: text(''),
    details: text(JSON.stringify({ title: 'synthetic part' })),
    locations: list([]),
    threshold: { nullValue: null },
    archived: bool(false),
  })

  const seed = baseSeed()
  delete seed[`liveGenerations/${epoch}/publicHeads/products-${productOne}`]
  Object.assign(seed, {
    [`roomCatalogEdits/${epoch}`]: { revision: int(1) },
    [`roomCatalogEdits/${epoch}/records/products-${productOne}`]: {
      revision: int(1),
      row: rowOf(productOne),
    },
    [`roomCatalogEdits/${epoch}/receipts/${legacyCatalogOp}`]: {
      datasetId: text(datasetA),
      revision: int(1),
      recordKeys: list([text(`products-${productOne}`)]),
    },
  })
  const exported = roomExport(datasetA, '9', [product(productOne)])
  const catalogPath = `liveGenerations/${epoch}/publicHeads/products-${productOne}`

  const legacyDb = normalizingDb(fakeDb(seed))
  const legacyRemote = await readRemote(legacyDb)
  const legacy = legacyIntentPlan({ exports: [exported], remote: legacyRemote })
  assert.deepEqual(legacy.blocking, [])
  assert.ok(legacy.operations.some((operation) => operation.path === catalogPath))

  const legacyAppliedSeed = applySeedOperations(seed, legacy.operations)
  const afterLegacyDb = normalizingDb(fakeDb(legacyAppliedSeed))
  const afterLegacyRemote = await readRemote(afterLegacyDb)
  const seedAfterLegacy = seedPlan({ exports: [exported], remote: afterLegacyRemote })
  assert.ok(!seedAfterLegacy.operations.some((operation) => operation.path === catalogPath),
    'the legacy-annotated head is not re-planned by seedPlan')
  assert.ok(seedAfterLegacy.alreadySeeded.includes(catalogPath))
  assert.deepEqual(seedAfterLegacy.blocking, [])

  const seedDb = normalizingDb(fakeDb(seed))
  const seedRemote = await readRemote(seedDb)
  const seedFirst = seedPlan({ exports: [exported], remote: seedRemote })
  assert.deepEqual(seedFirst.blocking, [])
  assert.ok(seedFirst.operations.some((operation) => operation.path === catalogPath))

  const seedAppliedSeed = applySeedOperations(seed, seedFirst.operations)
  const afterSeedDb = normalizingDb(fakeDb(seedAppliedSeed))
  const afterSeedRemote = await readRemote(afterSeedDb)
  const legacyAfterSeed = legacyIntentPlan({ exports: [exported], remote: afterSeedRemote })
  assert.ok(!legacyAfterSeed.operations.some((operation) => operation.path === catalogPath),
    'the plain seed head is not re-planned by legacyIntentPlan')
  assert.ok(legacyAfterSeed.alreadyConverted.includes(catalogPath))
  assert.deepEqual(legacyAfterSeed.blocking, [])

  for (const candidate of [legacyDb, afterLegacyDb, seedDb, afterSeedDb]) {
    assert.deepEqual(candidate.writes, zeroWrites)
  }
})
