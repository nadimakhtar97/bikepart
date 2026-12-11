import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { readFile } from 'node:fs/promises'
import { pathToFileURL } from 'node:url'

const uuidPattern = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/
const maxPayloadBytes = 64 * 1024 * 1024
const terminalStates = new Set([
  'complete', 'completed', 'committed', 'resolved', 'rejected', 'failed',
  'cancelled', 'canceled', 'abandoned', 'expired', 'void', 'retired',
])
const bindingIdentityMismatches = new Set([
  'sku-identity-mismatch',
  'alias-identity-conflict',
  'catalog-identity-duplicate',
  'catalog-identity-missing',
  'catalog-identity-unknown',
])
const reconciliationIdentityMismatches = new Set([
  'sku-identity-mismatch',
  'alias-identity-conflict',
  'catalog-identity-duplicate',
])

export function firestoreReader({ project, shop, host, token }) {
  assert.match(project, /^[a-z][a-z0-9-]+$/)
  assert.match(shop, /^[A-Za-z0-9_-]+$/)
  if (host) {
    assert.match(host, /^(localhost|127\.0\.0\.1):\d+$/)
    assert.match(project, /^demo-/)
  } else {
    assert(token, 'Supply a Google Cloud OAuth access token in BIKEPART_CUTOVER_TOKEN')
  }
  const database = `projects/${project}/databases/(default)`
  const root = `${database}/documents/shops/${shop}`
  const service = host ? `http://${host}` : 'https://firestore.googleapis.com'
  const name = (path) => (path ? `${root}/${path}` : root)

  async function request(path, { missing = false } = {}) {
    const response = await fetch(`${service}/v1/${path}`, {
      method: 'GET',
      headers: {
        Authorization: `Bearer ${host ? 'owner' : token}`,
        'Content-Type': 'application/json',
      },
      signal: AbortSignal.timeout(30_000),
    })
    if (missing && response.status === 404) return null
    if (!response.ok) throw new Error(`Firestore GET ${path}: ${response.status} ${await response.text()}`)
    return response.json()
  }

  return {
    root,
    name,
    get: (path) => request(name(path), { missing: true }),
    async list(path) {
      const documents = []
      let pageToken
      do {
        const query = new URLSearchParams({ pageSize: '100' })
        if (pageToken) query.set('pageToken', pageToken)
        const page = await request(`${name(path)}?${query}`)
        documents.push(...(page.documents ?? []))
        pageToken = page.nextPageToken
      } while (pageToken)
      return documents
    },
  }
}

function decodeValue(value) {
  if (!value || typeof value !== 'object') return undefined
  if ('stringValue' in value) return value.stringValue
  if ('integerValue' in value) return Number(value.integerValue)
  if ('doubleValue' in value) return value.doubleValue
  if ('booleanValue' in value) return value.booleanValue
  if ('nullValue' in value) return null
  if ('timestampValue' in value) return value.timestampValue
  if ('referenceValue' in value) return value.referenceValue
  return undefined
}

function decodeMap(fields) {
  if (!fields || typeof fields !== 'object') return {}
  const result = {}
  for (const key of Object.keys(fields)) {
    const decoded = decodeFields(fields[key])
    if (decoded !== undefined) result[key] = decoded
  }
  return result
}

function decodeFields(value) {
  if (!value || typeof value !== 'object') return undefined
  if ('stringValue' in value) return value.stringValue
  if ('integerValue' in value) return Number(value.integerValue)
  if ('doubleValue' in value) return value.doubleValue
  if ('booleanValue' in value) return value.booleanValue
  if ('nullValue' in value) return null
  if ('timestampValue' in value) return value.timestampValue
  if ('referenceValue' in value) return value.referenceValue
  if ('arrayValue' in value) return (value.arrayValue.values ?? []).map(decodeFields)
  if ('mapValue' in value) return decodeMap(value.mapValue.fields)
  return undefined
}

const scalar = (document, key) => decodeValue(document?.fields?.[key])
const mapFields = (document, key) => document?.fields?.[key]?.mapValue?.fields ?? null
const mapScalar = (fields, key) => decodeValue(fields?.[key])
const arrayValues = (document, key) => document?.fields?.[key]?.arrayValue?.values ?? []

function documentId(db, parent, document) {
  const prefix = `${db.name(parent)}/`
  const fullName = document?.name ?? ''
  return fullName.startsWith(prefix) ? fullName.slice(prefix.length) : ''
}

function productIdFromKey(key) {
  if (uuidPattern.test(key)) return key
  const suffix = /([0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})$/.exec(key)
  return suffix ? suffix[1] : undefined
}

function lineProductId(value) {
  if (!value || typeof value !== 'object') return decodeValue(value)
  return mapScalar(value?.mapValue?.fields, 'productId')
}

const cartFieldsOf = (document) => mapFields(document, 'fields') ?? document?.fields ?? {}

function privateProductId(key) {
  if (!key.startsWith('productCosts-') && !key.startsWith('products-')) return undefined
  return productIdFromKey(key)
}

function stockLineProductIds(document) {
  const stockLines = mapFields(document, 'stockLines')
  if (stockLines) return Object.keys(stockLines)
  return arrayValues(document, 'stockLines').map(lineProductId).filter(Boolean)
}

export async function readRemote(db) {
  const list = async (path) => (await db.list(path)) ?? []
  const get = (path) => db.get(path)

  const liveDocument = await get('sync/live')
  const live = liveDocument ? {
    datasetId: scalar(liveDocument, 'datasetId'),
    epoch: scalar(liveDocument, 'epoch'),
    state: scalar(liveDocument, 'state'),
    schemaVersion: scalar(liveDocument, 'schemaVersion'),
    minimumClientProtocol: scalar(liveDocument, 'minimumClientProtocol'),
    activationId: scalar(liveDocument, 'activationId'),
    seedDigest: scalar(liveDocument, 'seedDigest'),
    convertedDigest: scalar(liveDocument, 'convertedDigest'),
    parityDigest: scalar(liveDocument, 'parityDigest'),
  } : null

  const activeDocument = await get('roomCatalog/active')
  const active = activeDocument ? {
    datasetId: scalar(activeDocument, 'datasetId'),
    generation: scalar(activeDocument, 'generation'),
    sequence: scalar(activeDocument, 'sequence'),
    pageCount: scalar(activeDocument, 'pageCount'),
    size: scalar(activeDocument, 'size'),
    sha256: scalar(activeDocument, 'sha256'),
  } : null

  const cutoverDocument = await get('roomCatalog/cutover')
  const cutover = cutoverDocument ? {
    datasetId: scalar(cutoverDocument, 'datasetId'),
    secondaryDatasetId: scalar(cutoverDocument, 'secondaryDatasetId'),
    datasets: [scalar(cutoverDocument, 'datasetId'), scalar(cutoverDocument, 'secondaryDatasetId')]
      .filter(Boolean),
    phase: scalar(cutoverDocument, 'phase') ?? null,
  } : null

  const offlineDocument = await get('offlineCheckout/current')
  const offline = offlineDocument ? {
    datasetId: scalar(offlineDocument, 'datasetId'),
    designationId: scalar(offlineDocument, 'designationId'),
    retired: Boolean(scalar(offlineDocument, 'retiredBy') ?? scalar(offlineDocument, 'retiredAt')),
  } : null

  const initialImport = Boolean(await get('imports/initialCatalog'))

  const catalogDocuments = await list('catalog')
  const editGenerationDocuments = await list('roomCatalogEdits')
  const editGenerations = []
  for (const document of editGenerationDocuments) {
    const generation = documentId(db, 'roomCatalogEdits', document)
    const recordDocuments = await list(`roomCatalogEdits/${generation}/records`)
    const receiptDocuments = await list(`roomCatalogEdits/${generation}/receipts`)
    editGenerations.push({
      generation,
      revision: scalar(document, 'revision') ?? null,
      records: recordDocuments.length,
      receipts: receiptDocuments.length,
      receiptDatasets: receiptDocuments.map((receipt) => scalar(receipt, 'datasetId')).filter(Boolean),
      edits: recordDocuments.map((record) => ({
        recordKey: documentId(db, `roomCatalogEdits/${generation}/records`, record),
        revision: scalar(record, 'revision') ?? null,
        row: decodeMap(mapFields(record, 'row')),
      })),
      receiptsDetail: receiptDocuments.map((receipt) => {
        const conflict = scalar(receipt, 'conflict')
        return {
          key: documentId(db, `roomCatalogEdits/${generation}/receipts`, receipt),
          actorUid: scalar(receipt, 'actorUid') ?? null,
          datasetId: scalar(receipt, 'datasetId') ?? null,
          revision: scalar(receipt, 'revision') ?? null,
          recordKeys: arrayValues(receipt, 'recordKeys')
            .map(decodeValue)
            .filter((value) => typeof value === 'string'),
          conflict: conflict ? String(conflict) : null,
          resolved: Boolean(mapFields(receipt, 'resolution')),
        }
      }),
    })
  }

  const generationIds = new Set((await list('roomCatalogGenerations')).map((document) => (
    documentId(db, 'roomCatalogGenerations', document)
  )))
  if (active?.generation && active.pageCount !== 0) {
    const page = await get(`roomCatalogGenerations/${active.generation}/pages/0`)
    if (page) generationIds.add(active.generation)
  }
  const generations = [...generationIds]
  const epochs = [...new Set([
    ...(await list('liveGenerations')).map((document) => documentId(db, 'liveGenerations', document)),
    ...(live?.epoch ? [live.epoch] : []),
    ...(active?.generation ? [active.generation] : []),
  ])].sort()
  const epoch = live?.epoch ?? active?.generation ?? null

  let publicHeads = []
  let privateHeads = []
  let privateRecords = []
  let cartRecords = []
  let cartHeads = []
  let publicRevision = null
  let privateRevision = null
  let requests = []
  let results = []

  const headsByEpoch = {}
  const readPublicHeads = async (targetEpoch) => (await list(`liveGenerations/${targetEpoch}/publicHeads`)).map((document) => {
    const recordKey = scalar(document, 'recordKey') ?? documentId(db, `liveGenerations/${targetEpoch}/publicHeads`, document)
    const productId = recordKey.startsWith('products-')
      ? (mapScalar(mapFields(document, 'fields'), 'id') ?? productIdFromKey(recordKey))
      : undefined
    return { recordKey, productId, deleted: Boolean(scalar(document, 'deleted')), fields: document.fields }
  })
  const readPrivateHeads = async (targetEpoch) => (await list(`liveGenerations/${targetEpoch}/privateHeads`)).map((document) => {
    const key = documentId(db, `liveGenerations/${targetEpoch}/privateHeads`, document)
    return { key, productId: privateProductId(key), fields: document.fields }
  })

  if (epoch) {
    publicHeads = await readPublicHeads(epoch)
    privateHeads = await readPrivateHeads(epoch)
    headsByEpoch[epoch] = { publicHeads, privateHeads }
    const migrationDatasetId = live?.datasetId ?? active?.datasetId
    const migrationEpoch = migrationDatasetId
      ? migrationOperationId(migrationDatasetId, 'epoch', migrationDatasetId)
      : null
    if (migrationEpoch && !headsByEpoch[migrationEpoch]) {
      headsByEpoch[migrationEpoch] = {
        publicHeads: await readPublicHeads(migrationEpoch),
        privateHeads: await readPrivateHeads(migrationEpoch),
      }
    }
    privateRecords = (await list(`liveGenerations/${epoch}/privateRecords`)).map((document) => {
      const key = documentId(db, `liveGenerations/${epoch}/privateRecords`, document)
      return { key, productId: privateProductId(key) }
    })
    cartRecords = (await list(`liveGenerations/${epoch}/cartRecords`)).map((document) => {
      const key = documentId(db, `liveGenerations/${epoch}/cartRecords`, document)
      const fields = cartFieldsOf(document)
      return {
        key,
        cartId: mapScalar(fields, 'cartId'),
        number: mapScalar(fields, 'number'),
        originDeviceId: mapScalar(fields, 'originDeviceId'),
        originLabel: mapScalar(fields, 'originLabel'),
        editVersion: mapScalar(fields, 'editVersion'),
        terminal: mapScalar(fields, 'terminal'),
        lines: (fields?.lines?.arrayValue?.values ?? []).map((line) => ({ productId: lineProductId(line) })),
      }
    })
    cartHeads = (await list(`liveGenerations/${epoch}/cartHeads`)).map((document) => {
      const key = documentId(db, `liveGenerations/${epoch}/cartHeads`, document)
      const fields = cartFieldsOf(document)
      return {
        key,
        cartId: mapScalar(fields, 'cartId'),
        number: mapScalar(fields, 'number'),
        originDeviceId: mapScalar(fields, 'originDeviceId'),
        originLabel: mapScalar(fields, 'originLabel'),
        editVersion: mapScalar(fields, 'editVersion'),
        terminal: mapScalar(fields, 'terminal'),
      }
    })
    for (const document of await list(`liveGenerations/${epoch}/head`)) {
      const id = documentId(db, `liveGenerations/${epoch}/head`, document)
      const revision = scalar(document, 'revision')
      if (id === 'public') publicRevision = revision ?? publicRevision
      else if (id === 'private') privateRevision = revision ?? privateRevision
      if (id !== 'public' && id !== 'private') {
        const publicValue = mapScalar(mapFields(document, 'public'), 'revision')
        const privateValue = mapScalar(mapFields(document, 'private'), 'revision')
        publicRevision = publicValue ?? publicRevision
        privateRevision = privateValue ?? privateRevision
      }
    }
    requests = (await list(`liveGenerations/${epoch}/requests`)).map((document) => ({
      key: documentId(db, `liveGenerations/${epoch}/requests`, document),
      fields: document.fields,
    }))
    results = (await list(`liveGenerations/${epoch}/results`)).map((document) => ({
      key: documentId(db, `liveGenerations/${epoch}/results`, document),
      fields: document.fields,
    }))
  }

  const stockBalances = (await list('stockBalances')).map((document) => {
    const productId = documentId(db, 'stockBalances', document)
    return {
      productId,
      datasetId: scalar(document, 'datasetId'),
      onHand: scalar(document, 'onHand'),
      revision: scalar(document, 'revision'),
      operationId: scalar(document, 'operationId'),
      allocationDesignationId: scalar(document, 'allocationDesignationId') ?? '',
      allocatedQuantity: scalar(document, 'allocatedQuantity'),
    }
  })

  const stockOperations = (await list('stockOperations')).map((document) => {
    const key = documentId(db, 'stockOperations', document)
    return {
      key,
      datasetId: scalar(document, 'datasetId'),
      productId: scalar(document, 'productId'),
      kind: scalar(document, 'kind'),
      operationId: scalar(document, 'operationId'),
      saleId: scalar(document, 'saleId'),
      designationId: scalar(document, 'designationId'),
      resultRevision: scalar(document, 'resultRevision'),
      fields: document.fields,
    }
  })

  const sales = (await list('sales')).map((document) => {
    const key = documentId(db, 'sales', document)
    return {
      key,
      datasetId: scalar(document, 'datasetId'),
      operationId: scalar(document, 'operationId'),
      saleId: scalar(document, 'saleId'),
      outcome: scalar(document, 'outcome'),
      primaryProductId: scalar(document, 'primaryProductId'),
      stockLines: stockLineProductIds(document),
      fields: document.fields,
    }
  })

  const checkoutAttempts = (await list('stockCheckoutAttempts')).map((document) => ({
    key: documentId(db, 'stockCheckoutAttempts', document),
    saleId: scalar(document, 'saleId'),
    datasetId: scalar(document, 'datasetId'),
    state: scalar(document, 'state'),
    designationId: scalar(document, 'designationId'),
  }))
  const checkoutProofs = (await list('stockCheckoutProofs')).map((document) => ({
    key: documentId(db, 'stockCheckoutProofs', document),
    state: scalar(document, 'state'),
  }))
  const reviews = (await list('offlineSaleReviews')).map((document) => ({
    key: documentId(db, 'offlineSaleReviews', document),
    saleId: scalar(document, 'saleId'),
    datasetId: scalar(document, 'datasetId'),
    state: scalar(document, 'state'),
    designationId: scalar(document, 'designationId'),
  }))

  const manifests = []
  for (const document of await list('photoSync')) {
    const datasetId = documentId(db, 'photoSync', document)
    const productDocuments = await list(`photoSync/${datasetId}/products`)
    const receiptDocuments = await list(`photoSync/${datasetId}/receipts`)
    manifests.push({
      datasetId,
      ownerPresent: Boolean(scalar(document, 'ownerUid')),
      ownerUid: scalar(document, 'ownerUid') ?? null,
      productIds: productDocuments.map((entry) => (
        documentId(db, `photoSync/${datasetId}/products`, entry)
      )),
      receiptKeys: receiptDocuments.map((entry) => (
        documentId(db, `photoSync/${datasetId}/receipts`, entry)
      )),
      products: productDocuments.map((entry) => ({
        productId: documentId(db, `photoSync/${datasetId}/products`, entry),
        operationId: scalar(entry, 'operationId') ?? null,
        version: scalar(entry, 'version') ?? null,
        photos: arrayValues(entry, 'photos').map(decodeFields),
        recordedAtMillis: integerOrNull(scalar(entry, 'recordedAtMillis')),
        editedAtMillis: integerOrNull(scalar(entry, 'editedAtMillis')),
      })),
    })
  }

  return {
    live,
    active,
    cutover,
    offline,
    initialImport,
    catalogCount: catalogDocuments.length,
    editGenerations,
    generations,
    epochs,
    epoch,
    headsByEpoch,
    publicHeads,
    privateHeads,
    privateRecords,
    cartRecords,
    cartHeads,
    publicRevision,
    privateRevision,
    stockBalances,
    stockOperations,
    sales,
    checkoutAttempts,
    checkoutProofs,
    reviews,
    manifests,
    requests,
    results,
  }
}

function catalogOf(exported) {
  if (exported?.catalog) return exported.catalog
  if (typeof exported?.payload === 'string') return JSON.parse(exported.payload)
  return null
}

function unique(values) {
  return [...new Set(values.filter((value) => value !== undefined && value !== null && value !== ''))]
}

function integerOrNull(value) {
  if (typeof value === 'number' && Number.isInteger(value)) return value
  if (typeof value === 'string' && /^-?\d+$/.test(value)) return Number(value)
  return null
}

function compareMismatches(left, right) {
  return left.area.localeCompare(right.area)
    || left.code.localeCompare(right.code)
    || left.detail.localeCompare(right.detail)
}

function compareDecimalStrings(left, right) {
  const normalizedLeft = left.replace(/^0+(?=\d)/, '')
  const normalizedRight = right.replace(/^0+(?=\d)/, '')
  return normalizedLeft.length - normalizedRight.length
    || normalizedLeft.localeCompare(normalizedRight)
}

export function inventory({ exports, remote }) {
  const mismatches = []
  const notes = []
  const add = (area, code, detail) => mismatches.push({ area, code, detail: String(detail) })
  const note = (area, code, detail) => notes.push({ area, code, detail: String(detail) })

  const rooms = (exports ?? []).map((exported) => {
    const catalog = catalogOf(exported)
    assert(catalog && Array.isArray(catalog.products), 'Room export payload must contain products')
    return {
      datasetId: exported.datasetId,
      revision: String(exported.revision),
      products: catalog.products,
      aliases: Array.isArray(catalog.aliases) ? catalog.aliases : [],
    }
  })

  const roomDatasets = unique(rooms.map((room) => room.datasetId))
  const roomDataset = roomDatasets[0]
  const consistent = roomDatasets.length <= 1
  if (!consistent) add('datasets', 'room-dataset-mismatch', roomDatasets.join(','))

  const productIds = new Set()
  const firstSku = new Map()
  const duplicateIds = []
  for (const room of rooms) {
    const seen = new Set()
    for (const product of room.products) {
      if (seen.has(product.id)) {
        const detail = `${room.datasetId}:${product.id}`
        if (!duplicateIds.includes(detail)) {
          duplicateIds.push(detail)
          add('catalog', 'catalog-identity-duplicate', detail)
        }
      }
      seen.add(product.id)
      productIds.add(product.id)
      if (!firstSku.has(product.id)) firstSku.set(product.id, product.sku)
    }
  }

  const skuMismatches = []
  for (const [id, sku] of firstSku) {
    if (sku !== `BP-${String(id).toUpperCase()}`) {
      skuMismatches.push(id)
      add('catalog', 'sku-identity-mismatch', id)
    }
  }

  const aliasMap = new Map()
  const aliasConflicts = []
  for (const room of rooms) {
    for (const alias of room.aliases) {
      const key = `${alias.namespace}\u0000${alias.code}`
      const previous = aliasMap.get(key)
      if (previous && (previous.kind !== alias.kind || previous.target !== alias.target)) {
        const detail = `${alias.namespace}:${alias.code}`
        if (!aliasConflicts.includes(detail)) {
          aliasConflicts.push(detail)
          add('catalog', 'alias-identity-conflict', detail)
        }
      } else if (!previous) {
        aliasMap.set(key, alias)
      }
    }
  }

  const remoteReferences = []
  if (remote.live?.datasetId) remoteReferences.push(['live', remote.live.datasetId])
  if (remote.active?.datasetId) remoteReferences.push(['active', remote.active.datasetId])
  if (remote.cutover?.datasetId) remoteReferences.push(['cutover', remote.cutover.datasetId])
  if (remote.offline?.datasetId) remoteReferences.push(['offline', remote.offline.datasetId])
  if (roomDataset) {
    for (const [where, datasetId] of remoteReferences) {
      if (datasetId !== roomDataset) add('datasets', 'remote-dataset-mismatch', `${where}:${datasetId}`)
    }
  }
  if (roomDataset && remote.cutover?.secondaryDatasetId
    && remote.cutover.secondaryDatasetId !== roomDataset) {
    note('datasets', 'cutover-secondary-dataset', remote.cutover.secondaryDatasetId)
  }

  if (remote.active && !remote.live) {
    add('datasets', 'live-marker-missing', 'roomCatalog/active exists without sync/live')
  }
  if (!remote.active && !remote.live) {
    note('datasets', 'not-activated', 'no sync/live marker or active seed')
  }
  if (remote.live?.epoch && remote.active?.generation && remote.live.epoch !== remote.active.generation) {
    add('generation', 'epoch-generation-mismatch', `${remote.live.epoch} != ${remote.active.generation}`)
  }
  if (remote.active?.generation && !remote.generations.includes(remote.active.generation)) {
    add('generation', 'active-generation-pages-missing', remote.active.generation)
  }
  for (const edit of remote.editGenerations) {
    if (remote.active?.generation && edit.generation !== remote.active.generation) {
      add('legacy', 'legacy-edit-generation-mismatch', edit.generation)
    }
    if (roomDataset) {
      for (const datasetId of edit.receiptDatasets) {
        if (datasetId !== roomDataset) {
          add('legacy', 'legacy-queue-dataset-mismatch', `${edit.generation}:${datasetId}`)
        }
      }
    }
  }
  if (remote.catalogCount > 0) note('legacy', 'legacy-catalog-present', `${remote.catalogCount} documents`)
  if (remote.initialImport) note('legacy', 'legacy-import-marker-present', 'imports/initialCatalog')
  if (remote.epochs.some((id) => id !== remote.epoch)) {
    note('generation', 'other-epochs-present', remote.epochs.join(','))
  }

  const publicProductIds = new Set(remote.publicHeads.map((head) => head.productId).filter(Boolean))
  const liveActive = remote.live?.state === 'active'
  const missingCatalog = liveActive ? [...productIds].filter((id) => !publicProductIds.has(id)) : []
  const unknownCatalog = [...publicProductIds].filter((id) => !productIds.has(id))
  for (const id of missingCatalog) add('catalog', 'catalog-identity-missing', id)
  for (const id of unknownCatalog) add('catalog', 'catalog-identity-unknown', id)

  const stockDatasetMismatches = []
  const saleDatasetMismatches = []
  const operationIdMismatches = []
  const saleIdMismatches = []
  const unknownStockProducts = []
  const unknownSaleProducts = []

  for (const balance of remote.stockBalances) {
    if (roomDataset && balance.datasetId && balance.datasetId !== roomDataset) {
      const detail = `${balance.productId}:${balance.datasetId}`
      stockDatasetMismatches.push(detail)
      add('stock', 'stock-dataset-mismatch', detail)
    }
    if (!productIds.has(balance.productId)) {
      unknownStockProducts.push(balance.productId)
      add('stock', 'stock-identity-unknown', balance.productId)
    }
  }
  for (const operation of remote.stockOperations) {
    if (operation.key !== operation.operationId) {
      const detail = `${operation.key}:${operation.operationId}`
      operationIdMismatches.push(detail)
      add('stock', 'operation-identity-mismatch', detail)
    }
    if (roomDataset && operation.datasetId && operation.datasetId !== roomDataset) {
      const detail = `${operation.key}:${operation.datasetId}`
      stockDatasetMismatches.push(detail)
      add('stock', 'stock-dataset-mismatch', detail)
    }
    if (operation.productId && !productIds.has(operation.productId)) {
      unknownStockProducts.push(operation.productId)
      add('stock', 'stock-identity-unknown', operation.productId)
    }
  }
  for (const sale of remote.sales) {
    if (sale.key !== sale.saleId) {
      const detail = `${sale.key}:${sale.saleId}`
      saleIdMismatches.push(detail)
      add('sales', 'sale-identity-mismatch', detail)
    }
    if (roomDataset && sale.datasetId && sale.datasetId !== roomDataset) {
      const detail = `${sale.key}:${sale.datasetId}`
      saleDatasetMismatches.push(detail)
      add('sales', 'sale-dataset-mismatch', detail)
    }
    const saleProducts = [sale.primaryProductId, ...sale.stockLines].filter(Boolean)
    for (const productId of saleProducts) {
      if (!productIds.has(productId)) {
        unknownSaleProducts.push(productId)
        add('sales', 'sale-identity-unknown', productId)
      }
    }
  }

  const pendingAttempts = remote.checkoutAttempts.filter((attempt) => (
    !terminalStates.has(String(attempt.state ?? '').toLowerCase())
  ))
  const pendingReviews = remote.reviews.filter((review) => (
    !terminalStates.has(String(review.state ?? '').toLowerCase())
  ))
  for (const attempt of remote.checkoutAttempts) {
    if (roomDataset && attempt.datasetId && attempt.datasetId !== roomDataset) {
      add('checkout', 'checkout-dataset-mismatch', `attempt:${attempt.saleId ?? attempt.key}`)
    }
  }
  for (const review of remote.reviews) {
    if (roomDataset && review.datasetId && review.datasetId !== roomDataset) {
      add('checkout', 'checkout-dataset-mismatch', `review:${review.saleId ?? review.key}`)
    }
  }
  if (pendingAttempts.length > 0) note('checkout', 'pending-checkouts', `${pendingAttempts.length} attempts`)
  if (pendingReviews.length > 0) note('checkout', 'pending-reviews', `${pendingReviews.length} reviews`)

  if (remote.offline?.datasetId) {
    for (const balance of remote.stockBalances) {
      if (balance.datasetId !== remote.offline.datasetId) continue
      if (!balance.allocationDesignationId) continue
      if (!remote.offline.designationId) continue
      if (balance.allocationDesignationId !== remote.offline.designationId) {
        add('stock', 'allocation-designation-mismatch', `${balance.productId}:${balance.allocationDesignationId}`)
      }
    }
  }

  const nonEmptyManifests = remote.manifests.filter((manifest) => (
    manifest.productIds.length > 0 || manifest.receiptKeys.length > 0
  ))
  const manifestWrongDataset = []
  const manifestUnknownProducts = []
  const privateUnknownHeads = []
  for (const manifest of remote.manifests) {
    const multiple = nonEmptyManifests.length > 1 && nonEmptyManifests.includes(manifest)
    if (multiple || (roomDataset && manifest.datasetId !== roomDataset)) {
      manifestWrongDataset.push(manifest.datasetId)
      add('private', 'private-manifest-dataset-mismatch', manifest.datasetId)
    }
    for (const productId of manifest.productIds) {
      if (!productIds.has(productId)) {
        manifestUnknownProducts.push(productId)
        add('private', 'private-identity-unknown', productId)
      }
    }
  }
  for (const head of [...remote.privateHeads, ...remote.privateRecords]) {
    if (head.productId && !productIds.has(head.productId)) {
      privateUnknownHeads.push(head.key)
      add('private', 'private-identity-unknown', head.key)
    }
  }
  if (remote.manifests.length > 0) note('private', 'private-manifest-present', `${remote.manifests.length} manifests`)

  const cartHeadsByKey = new Map(remote.cartHeads.map((head) => [head.key, head]))
  const cartMissingHeads = []
  const cartIdentityMismatches = []
  const cartMissingOrigins = []
  const cartDuplicateOriginNumbers = []
  const cartTerminalMismatches = []
  const cartUnknownProducts = []
  const originNumbers = new Map()

  const checkCartIdentity = (cart) => {
    const match = /^carts-(.+)$/.exec(cart.key)
    const suffix = match?.[1]
    if (!match || !uuidPattern.test(suffix) || cart.cartId !== suffix) {
      cartIdentityMismatches.push(cart.key)
      add('carts', 'cart-identity-mismatch', cart.key)
    }
  }

  for (const record of remote.cartRecords) {
    checkCartIdentity(record)
    const head = cartHeadsByKey.get(record.key)
    if (!head) {
      cartMissingHeads.push(record.key)
      add('carts', 'cart-head-missing', record.key)
    }
    if (!record.originDeviceId) {
      cartMissingOrigins.push(record.key)
      add('carts', 'cart-origin-missing', record.key)
    }
    if (record.originDeviceId && record.number != null) {
      const key = `${record.originDeviceId}\u0000${record.number}`
      const keys = originNumbers.get(key) ?? []
      keys.push(record.key)
      originNumbers.set(key, keys)
    }
    if (head && record.terminal !== undefined && head.terminal !== undefined
      && Boolean(record.terminal) !== Boolean(head.terminal)) {
      cartTerminalMismatches.push(record.key)
      add('carts', 'cart-terminal-mismatch', record.key)
    }
    for (const line of record.lines) {
      if (line.productId && !productIds.has(line.productId)) {
        cartUnknownProducts.push(`${record.key}:${line.productId}`)
        add('carts', 'cart-identity-unknown', `${record.key}:${line.productId}`)
      }
    }
  }
  for (const head of remote.cartHeads) checkCartIdentity(head)
  for (const [key, keys] of originNumbers) {
    if (keys.length <= 1) continue
    const [origin, number] = key.split('\u0000')
    const detail = `${origin}:${number}`
    cartDuplicateOriginNumbers.push(detail)
    add('carts', 'cart-origin-duplicate-number', detail)
  }

  mismatches.sort(compareMismatches)
  notes.sort(compareMismatches)

  const roomCandidatesByDataset = new Map()
  for (const room of rooms) {
    const candidate = roomCandidatesByDataset.get(room.datasetId) ?? {
      source: 'room',
      datasetId: room.datasetId,
      revision: room.revision,
      productIds: new Set(),
    }
    if (compareDecimalStrings(room.revision, candidate.revision) > 0) {
      candidate.revision = room.revision
    }
    for (const product of room.products) candidate.productIds.add(product.id)
    roomCandidatesByDataset.set(room.datasetId, candidate)
  }

  const bindingCandidates = [...roomCandidatesByDataset.values()].map((candidate) => ({
    source: 'room',
    datasetId: candidate.datasetId,
    revision: candidate.revision,
    productCount: candidate.productIds.size,
    nonEmpty: candidate.productIds.size > 0,
  }))
  const remoteDataset = remote.live?.datasetId ?? remote.active?.datasetId ?? null
  const remoteNonEmpty = remote.live?.state === 'active'
    || [
      remote.publicHeads,
      remote.privateHeads,
      remote.cartRecords,
      remote.cartHeads,
      remote.stockBalances,
      remote.stockOperations,
      remote.sales,
      remote.checkoutAttempts,
      remote.reviews,
      remote.manifests,
    ].some((entries) => entries.length > 0)
    || remote.catalogCount > 0
    || (remote.active?.pageCount ?? 0) > 0
  if (remoteDataset) {
    bindingCandidates.push({
      source: 'remote',
      datasetId: remoteDataset,
      revision: null,
      productCount: null,
      nonEmpty: remoteNonEmpty,
    })
  }
  bindingCandidates.sort((left, right) => (
    left.source.localeCompare(right.source) || left.datasetId.localeCompare(right.datasetId)
  ))

  const bindingReasons = new Set()
  if (roomDatasets.length === 0) bindingReasons.add('room-dataset-missing')
  if (roomDatasets.length > 1) bindingReasons.add('independent-room-datasets')
  const roomNonEmpty = bindingCandidates.some((candidate) => candidate.source === 'room' && candidate.nonEmpty)
  if (remoteDataset && !roomDatasets.includes(remoteDataset)) {
    bindingReasons.add(roomNonEmpty && remoteNonEmpty
      ? 'independent-nonempty-datasets'
      : 'remote-dataset-claim')
  }

  const mismatchCodes = new Set(mismatches.map((entry) => entry.code))
  if ([...bindingIdentityMismatches].some((code) => mismatchCodes.has(code))) {
    bindingReasons.add('identity-reconciliation-required')
  }
  const identityReconciliationRequired = [...reconciliationIdentityMismatches]
    .some((code) => mismatchCodes.has(code))
  const reasons = [...bindingReasons].sort()
  const decision = reasons.length > 0
    ? 'blocked'
    : (!remoteDataset && roomNonEmpty ? 'activation-required' : 'bindable')

  const editGenerations = remote.editGenerations.map((edit) => ({
    generation: edit.generation,
    revision: edit.revision,
    records: edit.records,
    receipts: edit.receipts,
  }))
  const description = (value) => (value === undefined ? null : value)

  const report = {
    mode: 'dry-run',
    writes: 0,
    binding: {
      decision,
      reasons,
      candidates: bindingCandidates,
      selectedDatasetId: null,
      identityReconciliationRequired,
    },
    sources: {
      room: {
        exports: rooms.map((room) => ({
          datasetId: room.datasetId,
          revision: room.revision,
          productCount: room.products.length,
        })),
        datasets: roomDatasets,
        consistent,
      },
      remote: {
        live: remote.live ? {
          datasetId: description(remote.live.datasetId),
          epoch: description(remote.live.epoch),
          state: description(remote.live.state),
          schemaVersion: description(remote.live.schemaVersion),
          minimumClientProtocol: description(remote.live.minimumClientProtocol),
        } : null,
        active: remote.active ? {
          datasetId: description(remote.active.datasetId),
          generation: description(remote.active.generation),
          sequence: description(remote.active.sequence),
          pageCount: description(remote.active.pageCount),
          size: description(remote.active.size),
          sha256: description(remote.active.sha256),
        } : null,
        cutover: remote.cutover ? { datasets: remote.cutover.datasets, phase: remote.cutover.phase } : null,
        epochs: remote.epochs,
        legacy: {
          catalog: remote.catalogCount,
          editGenerations,
          initialImport: remote.initialImport,
        },
        generations: remote.generations,
        heads: {
          public: remote.publicHeads.length,
          private: remote.privateHeads.length,
          publicRevision: description(remote.publicRevision),
          privateRevision: description(remote.privateRevision),
        },
        stock: {
          balances: remote.stockBalances.length,
          operations: remote.stockOperations.length,
          sales: remote.sales.length,
        },
        checkouts: {
          attempts: remote.checkoutAttempts.length,
          pendingAttempts: pendingAttempts.length,
          proofs: remote.checkoutProofs.length,
          reviews: remote.reviews.length,
          pendingReviews: pendingReviews.length,
        },
        privateManifests: remote.manifests.map((manifest) => ({
          datasetId: manifest.datasetId,
          products: manifest.productIds.length,
          receipts: manifest.receiptKeys.length,
        })),
        carts: {
          records: remote.cartRecords.length,
          heads: remote.cartHeads.length,
        },
      },
    },
    domains: {
      datasets: {
        room: roomDatasets,
        live: description(remote.live?.datasetId),
        active: description(remote.active?.datasetId),
        cutover: remote.cutover?.datasets ?? [],
        offline: description(remote.offline?.datasetId),
        stock: unique(remote.stockBalances.map((balance) => balance.datasetId)),
        sales: unique(remote.sales.map((sale) => sale.datasetId)),
        checkouts: unique([
          ...remote.checkoutAttempts.map((attempt) => attempt.datasetId),
          ...remote.reviews.map((review) => review.datasetId),
        ]),
      },
      generation: {
        live: description(remote.live?.epoch),
        active: description(remote.active?.generation),
        pages: remote.generations,
        epochs: remote.epochs,
        consistent: (remote.live?.epoch ?? null) === (remote.active?.generation ?? null)
          && (!remote.active?.generation || remote.generations.includes(remote.active.generation)),
      },
      legacyQueues: {
        catalog: remote.catalogCount,
        initialImport: remote.initialImport,
        editGenerations,
        receiptDatasets: unique(remote.editGenerations.flatMap((edit) => edit.receiptDatasets)),
      },
      catalogIdentities: {
        exported: productIds.size,
        publicHeads: remote.publicHeads.length,
        missing: missingCatalog,
        unknown: unknownCatalog,
        skuMismatches,
        duplicateIds,
        aliasConflicts,
      },
      stockSales: {
        unknownStockProducts: unique(unknownStockProducts),
        unknownSaleProducts: unique(unknownSaleProducts),
        datasetMismatches: unique([...stockDatasetMismatches, ...saleDatasetMismatches]),
        operationIdMismatches: unique(operationIdMismatches),
        saleIdMismatches: unique(saleIdMismatches),
      },
      privateManifests: {
        wrongDataset: unique(manifestWrongDataset),
        unknownProducts: unique(manifestUnknownProducts),
        unknownHeads: unique(privateUnknownHeads),
      },
      carts: {
        missingHeads: unique(cartMissingHeads),
        identityMismatches: unique(cartIdentityMismatches),
        missingOrigins: unique(cartMissingOrigins),
        duplicateOriginNumbers: unique(cartDuplicateOriginNumbers),
        terminalMismatches: unique(cartTerminalMismatches),
        unknownProducts: unique(cartUnknownProducts),
      },
    },
    mismatches,
    notes,
  }
  return report
}

function invalid(path, message) {
  throw new Error(`Invalid Room export ${path}: ${message}`)
}

const exportStockKinds = new Set(['opening', 'arrival', 'correction', 'sale'])

function exportQuantity(value, label, path, required = false) {
  if (value === undefined || value === null) {
    if (required) invalid(path, `${label} must be a non-negative integer`)
    return
  }
  if (typeof value !== 'number' || !Number.isFinite(value) || value < 0 || !Number.isInteger(value)) {
    invalid(path, `${label} must be a non-negative integer`)
  }
}

function exportString(value, label, path, required = false) {
  if (value === undefined || value === null) {
    if (required) invalid(path, `${label} must be a non-empty string`)
    return
  }
  if (typeof value !== 'string' || (required && value.length === 0)) {
    invalid(path, `${label} must be a non-empty string`)
  }
}

function validateExportSections(source, path) {
  let stock
  if (source.stock !== undefined) {
    if (!source.stock || typeof source.stock !== 'object' || Array.isArray(source.stock)) {
      invalid(path, 'stock must be an object')
    }
    const balances = source.stock.balances ?? []
    const operations = source.stock.operations ?? []
    if (!Array.isArray(balances)) invalid(path, 'stock.balances must be an array')
    if (!Array.isArray(operations)) invalid(path, 'stock.operations must be an array')
    balances.forEach((row, index) => {
      const label = `stock.balances[${index}]`
      if (!row || typeof row !== 'object' || Array.isArray(row)) invalid(path, `${label} must be an object`)
      exportString(row.productId, 'productId', path, true)
      exportQuantity(row.onHand, 'onHand', path, true)
      exportQuantity(row.revision, 'revision', path)
      exportString(row.operationId, 'operationId', path)
    })
    operations.forEach((row, index) => {
      const label = `stock.operations[${index}]`
      if (!row || typeof row !== 'object' || Array.isArray(row)) invalid(path, `${label} must be an object`)
      exportString(row.productId, 'productId', path, true)
      exportString(row.operationId, 'operationId', path)
      if (typeof row.kind !== 'string' || !exportStockKinds.has(row.kind)) {
        invalid(path, `${label}.kind must be one of ${[...exportStockKinds].join(', ')}`)
      }
      exportQuantity(row.quantity, 'quantity', path, true)
      exportQuantity(row.recordedAtMillis, 'recordedAtMillis', path)
      exportQuantity(row.expectedBefore, 'expectedBefore', path)
      exportQuantity(row.beforeBalance, 'beforeBalance', path)
      exportQuantity(row.resultBalance, 'resultBalance', path)
      exportQuantity(row.resultRevision, 'resultRevision', path)
      exportString(row.saleId, 'saleId', path)
      if (row.saleId !== undefined && row.saleId !== null && row.kind !== 'sale') {
        invalid(path, `${label} has saleId but kind is not sale`)
      }
      if (row.kind === 'sale') exportString(row.saleId, 'saleId', path, true)
    })
    stock = { balances, operations }
  }
  let sales
  if (source.sales !== undefined) {
    if (!Array.isArray(source.sales)) invalid(path, 'sales must be an array')
    source.sales.forEach((row, index) => {
      const label = `sales[${index}]`
      if (!row || typeof row !== 'object' || Array.isArray(row)) invalid(path, `${label} must be an object`)
      exportString(row.saleId, 'saleId', path, true)
      exportString(row.operationId, 'operationId', path)
      exportString(row.outcome, 'outcome', path)
      exportQuantity(row.recordedAtMillis, 'recordedAtMillis', path)
      if (row.datasetId !== undefined && row.datasetId !== null
        && (typeof row.datasetId !== 'string' || !uuidPattern.test(row.datasetId))) {
        invalid(path, `${label}.datasetId must be a lowercase UUID`)
      }
      if (row.stockLines !== undefined && !Array.isArray(row.stockLines) && (typeof row.stockLines !== 'object' || row.stockLines === null)) {
        invalid(path, `${label}.stockLines must be an array or object`)
      }
    })
    sales = source.sales
  }
  return { stock, sales }
}

export function parseRoomExport(source, path = '<memory>') {
  if (!source || typeof source !== 'object' || Array.isArray(source)) {
    invalid(path, 'expected a JSON object')
  }
  if (typeof source.datasetId !== 'string' || !uuidPattern.test(source.datasetId)) {
    invalid(path, 'datasetId must be a lowercase UUID')
  }
  if (typeof source.revision !== 'string' || !/^\d+$/.test(source.revision)) {
    invalid(path, 'revision must be a decimal string')
  }
  if (typeof source.payload !== 'string' || source.payload.length === 0) {
    invalid(path, 'payload must be a non-empty JSON string')
  }
  if (Buffer.byteLength(source.payload) > maxPayloadBytes) {
    invalid(path, 'payload must be at most 64 MiB')
  }
  let catalog
  try {
    catalog = JSON.parse(source.payload)
  } catch {
    invalid(path, 'payload is not valid JSON')
  }
  if (!catalog || typeof catalog !== 'object' || !Array.isArray(catalog.products)) {
    invalid(path, 'payload must contain a products array')
  }
  const sections = validateExportSections(source, path)
  return {
    datasetId: source.datasetId,
    revision: source.revision,
    catalog,
    ...(sections.stock ? { stock: sections.stock } : {}),
    ...(sections.sales ? { sales: sections.sales } : {}),
  }
}

export async function loadExports(paths) {
  const exports = []
  for (const path of paths) {
    let source
    try {
      source = JSON.parse(await readFile(path, 'utf8'))
    } catch (error) {
      invalid(path, error instanceof SyntaxError ? 'source is not valid JSON' : `cannot read source (${error.code ?? error.message})`)
    }
    exports.push(parseRoomExport(source, path))
  }
  return exports
}

function sha256Text(value) {
  return createHash('sha256').update(String(value), 'utf8').digest('hex')
}

export function migrationOperationId(datasetId, kind, identity) {
  const digest = createHash('sha256')
    .update(`bikepart-migration:v1|${datasetId}|${kind}|${identity}`, 'utf8')
    .digest()
  const bytes = Buffer.from(digest.subarray(0, 16))
  bytes[6] = (bytes[6] & 0x0f) | 0x50
  bytes[8] = (bytes[8] & 0x3f) | 0x80
  const hex = bytes.toString('hex')
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20, 32)}`
}

function canonicalValue(value) {
  if (Array.isArray(value)) return value.map(canonicalValue)
  if (value && typeof value === 'object') {
    const result = {}
    for (const key of Object.keys(value).sort()) result[key] = canonicalValue(value[key])
    return result
  }
  return value
}

function canonicalJson(value) {
  return JSON.stringify(canonicalValue(value))
}

function normalizeRestReadValue(value) {
  if (Array.isArray(value)) return value.map(normalizeRestReadValue)
  if (!value || typeof value !== 'object') return value
  const normalized = {}
  for (const [key, child] of Object.entries(value)) {
    normalized[key] = normalizeRestReadValue(child)
  }
  const mapValue = normalized.mapValue
  if (mapValue && typeof mapValue === 'object' && !Array.isArray(mapValue)) {
    const fields = mapValue.fields
    if (fields && typeof fields === 'object' && !Array.isArray(fields) && Object.keys(fields).length === 0) {
      delete mapValue.fields
    }
  }
  const arrayValue = normalized.arrayValue
  if (arrayValue && typeof arrayValue === 'object' && !Array.isArray(arrayValue)) {
    if (Array.isArray(arrayValue.values) && arrayValue.values.length === 0) {
      delete arrayValue.values
    }
  }
  return normalized
}

function normalizedRestJson(value) {
  return canonicalJson(normalizeRestReadValue(value))
}

function comparableHeadJson(value) {
  const normalized = normalizeRestReadValue(value)
  if (!normalized || typeof normalized !== 'object' || Array.isArray(normalized)) return canonicalJson(normalized)
  const business = {}
  for (const [key, child] of Object.entries(normalized)) {
    if (key.startsWith('legacy')) continue
    business[key] = child
  }
  return canonicalJson(business)
}

function digestJson(value) {
  return sha256Text(canonicalJson(value))
}

const rest = {
  text: (value) => ({ stringValue: value }),
  int: (value) => ({ integerValue: String(value) }),
  bool: (value) => ({ booleanValue: value }),
  list: (values) => ({ arrayValue: { values } }),
  map: (fields) => ({ mapValue: { fields } }),
}

function encodeRest(value) {
  if (value === null) return { nullValue: null }
  if (typeof value === 'string') return rest.text(value)
  if (typeof value === 'boolean') return rest.bool(value)
  if (typeof value === 'number') {
    if (!Number.isFinite(value)) throw new Error('Invalid Room export: non-finite numeric value')
    return Number.isInteger(value) ? rest.int(value) : { doubleValue: value }
  }
  if (Array.isArray(value)) return rest.list(value.map(encodeRest))
  if (value && typeof value === 'object') {
    const fields = {}
    for (const key of Object.keys(value).sort()) {
      if (value[key] === undefined) continue
      fields[key] = encodeRest(value[key])
    }
    return rest.map(fields)
  }
  return rest.text(String(value))
}

function encodeRecordFields(record, excluded) {
  const fields = {}
  for (const key of Object.keys(record).sort()) {
    if (excluded.has(key) || record[key] === undefined) continue
    fields[key] = encodeRest(record[key])
  }
  return fields
}

const publicRecordFamilies = [
  'products', 'categories', 'attributes', 'options', 'makes', 'models', 'locations', 'templates', 'aliases',
]
const headExcludedFields = new Set([
  'quantity', 'onHand', 'openingStock', 'allocatedQuantity', 'allocationDesignationId',
  'buyingPrice', 'buyingPriceRupees',
])

function headStamps(recordKey, fields, recordedAtMillis, datasetId, actorId = 'migration') {
  if (!Number.isInteger(recordedAtMillis)) return {}
  const operationId = migrationOperationId(datasetId, 'head-stamp', recordKey)
  const stamps = {}
  for (const field of Object.keys(fields)) {
    stamps[field] = rest.map({
      editedAtMillis: rest.text(String(recordedAtMillis)),
      counter: rest.text('0'),
      actorId: rest.text(actorId),
      operationId: rest.text(operationId),
    })
  }
  return stamps
}

function headDocument(recordKey, recordFields, recordedAtMillis, dependencies, datasetId) {
  const document = {
    recordKey: rest.text(recordKey),
    fields: rest.map(recordFields),
    stamps: rest.map(headStamps(recordKey, recordFields, recordedAtMillis, datasetId)),
    deleted: rest.bool(false),
    dependencies: rest.list(dependencies.map(rest.text)),
  }
  if (Number.isInteger(recordedAtMillis)) document.recordedAtMillis = rest.int(recordedAtMillis)
  else document.legacyUnversioned = rest.bool(true)
  return document
}

function stockSourceIdentity(row) {
  return `stock:${[
    row.productId, row.kind, row.saleId ?? '', row.recordedAtMillis ?? '', row.quantity,
    row.expectedBefore ?? '', row.beforeBalance ?? '', row.resultBalance ?? '', row.resultRevision ?? '',
  ].join('|')}`
}

function stockReceiptFields(row, operationId, datasetId) {
  const quantity = row.quantity
  const expectedBefore = row.expectedBefore ?? row.beforeBalance ?? 0
  const beforeBalance = row.beforeBalance ?? expectedBefore
  const resultBalance = row.resultBalance ?? beforeBalance
  const resultRevision = row.resultRevision ?? 0
  const payloadJson = canonicalJson({
    quantity,
    before: beforeBalance,
    after: resultBalance,
    kind: row.correctionKind ?? '',
    reason: row.reason ?? '',
    saleId: row.saleId ?? '',
    designationId: row.designationId ?? '',
    recordedAt: row.recordedAtMillis ?? null,
  })
  return {
    actorUid: rest.text(row.actorUid ?? 'migration'),
    datasetId: rest.text(row.datasetId ?? datasetId),
    productId: rest.text(row.productId),
    kind: rest.text(row.kind),
    payloadJson: rest.text(payloadJson),
    operationId: rest.text(operationId),
    quantity: rest.int(quantity),
    expectedBefore: rest.int(expectedBefore),
    beforeBalance: rest.int(beforeBalance),
    correctionKind: rest.text(row.correctionKind ?? ''),
    reason: rest.text(row.reason ?? ''),
    saleId: rest.text(row.saleId ?? ''),
    designationId: rest.text(row.designationId ?? ''),
    outcome: rest.text(row.outcome ?? 'confirmed'),
    conflict: rest.text(row.conflict ?? ''),
    resultBalance: rest.int(resultBalance),
    resultRevision: rest.int(resultRevision),
    migration: rest.text('imported-history'),
    historical: rest.bool(true),
  }
}

export function seedPlan({ exports, remote, includePrivate = false }) {
  const rooms = exports ?? []
  if (rooms.length === 0) throw new Error('At least one Room export is required')
  const first = rooms[0]
  const datasetId = first.datasetId
  const revision = String(first.revision)
  const epoch = remote.live?.epoch ?? migrationOperationId(datasetId, 'epoch', datasetId)
  const blocking = new Set()
  const notes = []

  const exportsByDataset = new Map()
  for (const room of rooms) {
    const group = exportsByDataset.get(room.datasetId) ?? []
    group.push(room)
    exportsByDataset.set(room.datasetId, group)
  }
  const duplicateDatasetConflicts = new Set()
  for (const [groupDatasetId, group] of exportsByDataset) {
    if (group.length < 2) continue
    const reference = canonicalJson(catalogOf(group[0]))
    if (group.some((room) => canonicalJson(catalogOf(room)) !== reference)) {
      duplicateDatasetConflicts.add(groupDatasetId)
    } else {
      notes.push({ area: 'datasets', code: 'duplicate-export-identical', detail: groupDatasetId })
    }
  }
  if (duplicateDatasetConflicts.size > 0) {
    blocking.add('duplicate-export-dataset')
    for (const duplicateDatasetId of duplicateDatasetConflicts) {
      notes.push({ area: 'datasets', code: 'duplicate-export-dataset', detail: duplicateDatasetId })
    }
  }
  const ambiguousSeed = duplicateDatasetConflicts.has(datasetId)
  const catalog = ambiguousSeed ? {} : catalogOf(first) ?? {}
  const stock = ambiguousSeed ? {} : first.stock ?? {}
  const sales = ambiguousSeed ? [] : first.sales ?? []

  if (rooms.some((room) => room.datasetId !== datasetId)) {
    blocking.add('export-dataset-mismatch')
    notes.push({ area: 'datasets', code: 'export-dataset-mismatch', detail: unique(rooms.map((room) => room.datasetId)).join(',') })
  }

  const intended = []
  const addIntended = (operation) => {
    intended.push(operation)
    return operation
  }

  const addHead = (recordKey, recordFields, recordedAtMillis, dependencies, audience) => {
    const path = `liveGenerations/${epoch}/${audience === 'private' ? 'privateHeads' : 'publicHeads'}/${recordKey}`
    const operation = {
      path,
      audience,
      kind: 'head',
      recordKey,
      operationId: migrationOperationId(datasetId, 'head', recordKey),
      documentFields: headDocument(recordKey, recordFields, recordedAtMillis, dependencies, datasetId),
    }
    addIntended(operation)
    if (!Number.isInteger(recordedAtMillis)) {
      notes.push({ area: 'heads', code: 'legacy-unversioned', detail: recordKey })
    }
    return operation
  }

  for (const family of publicRecordFamilies) {
    const records = Array.isArray(catalog[family]) ? catalog[family] : []
    for (const record of records) {
      if (!record || typeof record !== 'object' || typeof record.id !== 'string' || record.id.length === 0) continue
      const recordKey = `${family}-${record.id}`
      addHead(recordKey, encodeRecordFields(record, headExcludedFields), record.recordedAtMillis, [], 'public')
    }
  }

  for (const record of Array.isArray(catalog.products) ? catalog.products : []) {
    if (!record || typeof record.id !== 'string') continue
    const buyingPrice = record.buyingPrice ?? record.buyingPriceRupees
    if (buyingPrice === undefined || buyingPrice === null) continue
    const recordKey = `productCosts-${record.id}`
    addHead(recordKey, { buyingPrice: encodeRest(buyingPrice) }, record.recordedAtMillis,
      [`products-${record.id}`], 'private')
  }

  const remoteBalances = new Map((remote.stockBalances ?? []).map((balance) => [balance.productId, balance]))
  const exportBalances = new Map()
  const balanceRowConflicts = new Set()
  for (const row of stock.balances ?? []) {
    const prior = exportBalances.get(row.productId)
    if (prior && prior.onHand !== row.onHand) {
      balanceRowConflicts.add(row.productId)
      continue
    }
    if (!prior) exportBalances.set(row.productId, row)
  }
  const productById = new Map((catalog.products ?? []).map((record) => [record.id, record]))
  const intendedBalances = new Map()
  for (const [productId, row] of exportBalances) {
    intendedBalances.set(productId, { productId, onHand: row.onHand })
  }
  for (const record of catalog.products ?? []) {
    if (!record || typeof record.id !== 'string' || intendedBalances.has(record.id)) continue
    if (typeof record.quantity !== 'number' || !Number.isFinite(record.quantity)) continue
    intendedBalances.set(record.id, { productId: record.id, onHand: record.quantity })
  }
  for (const productId of balanceRowConflicts) {
    blocking.add('stock-balance-conflict')
    intendedBalances.delete(productId)
  }

  for (const balance of intendedBalances.values()) {
    addIntended({
      path: `stockBalances/${balance.productId}`,
      audience: 'public',
      kind: 'stock-balance',
      productId: balance.productId,
      onHand: balance.onHand,
      operationId: migrationOperationId(datasetId, 'stock-balance', balance.productId),
      documentFields: {
        datasetId: rest.text(datasetId),
        onHand: rest.int(balance.onHand),
        revision: rest.int(0),
        operationId: rest.text(''),
        allocationDesignationId: rest.text(''),
        allocatedQuantity: rest.int(0),
      },
    })
  }

  const remoteSales = new Map()
  for (const sale of remote.sales ?? []) {
    remoteSales.set(sale.saleId ?? sale.key, sale)
  }
  const exportedSaleIds = new Set()
  for (const sale of sales) {
    exportedSaleIds.add(sale.saleId)
    const existing = remoteSales.get(sale.saleId)
    if (!existing) {
      blocking.add('sale-history-missing')
      continue
    }
    if ((sale.operationId && existing.operationId && sale.operationId !== existing.operationId)
      || (sale.datasetId && existing.datasetId && sale.datasetId !== existing.datasetId)) {
      blocking.add('sale-identity-mismatch')
    }
  }

  for (const row of stock.operations ?? []) {
    if (row.kind === 'sale') {
      const existing = row.saleId ? remoteSales.get(row.saleId) : undefined
      if (!existing) {
        blocking.add('sale-history-missing')
        continue
      }
      if (row.datasetId && existing.datasetId && row.datasetId !== existing.datasetId) {
        blocking.add('sale-identity-mismatch')
      }
      continue
    }
    const operationId = row.operationId || migrationOperationId(datasetId, 'stock', stockSourceIdentity(row))
    addIntended({
      path: `stockOperations/${operationId}`,
      audience: 'public',
      kind: 'stock-history',
      operationId,
      documentFields: stockReceiptFields(row, operationId, datasetId),
    })
  }

  const remoteFieldMap = new Map()
  for (const head of remote.publicHeads ?? []) {
    if (head.recordKey) remoteFieldMap.set(`liveGenerations/${epoch}/publicHeads/${head.recordKey}`, head.fields)
  }
  for (const head of remote.privateHeads ?? []) {
    if (head.key) remoteFieldMap.set(`liveGenerations/${epoch}/privateHeads/${head.key}`, head.fields)
  }
  for (const operation of remote.stockOperations ?? []) {
    if (operation.key) remoteFieldMap.set(`stockOperations/${operation.key}`, operation.fields)
  }

  const alreadySeeded = []
  const pending = []
  for (const operation of intended) {
    if (operation.kind === 'stock-balance') {
      const existing = remoteBalances.get(operation.productId)
      if (existing) {
        if (Number(existing.onHand) === operation.onHand) alreadySeeded.push(operation.path)
        else blocking.add('stock-balance-conflict')
        continue
      }
      pending.push(operation)
      continue
    }
    const existingFields = remoteFieldMap.get(operation.path)
    if (!existingFields) {
      pending.push(operation)
      continue
    }
    const existingJson = operation.kind === 'head'
      ? comparableHeadJson(existingFields)
      : normalizedRestJson(existingFields)
    const intendedJson = operation.kind === 'head'
      ? comparableHeadJson(operation.documentFields)
      : normalizedRestJson(operation.documentFields)
    if (existingJson === intendedJson) {
      alreadySeeded.push(operation.path)
    } else {
      blocking.add(`seed-conflict:${operation.path}`)
    }
  }

  for (const edit of remote.editGenerations ?? []) {
    if ((edit.receiptDatasets ?? []).some((value) => value !== datasetId)) {
      blocking.add('queue-identity-mismatch')
    }
  }

  const digestOperation = (operation) => ({
    path: operation.path,
    audience: operation.audience,
    kind: operation.kind,
    recordKey: operation.recordKey ?? null,
    operationId: operation.operationId,
    fields: operation.documentFields,
  })
  const digestFor = (operations) => digestJson({
    datasetId,
    revision,
    epoch,
    operations: operations.map(digestOperation).sort((left, right) => left.path.localeCompare(right.path)),
  })
  const seedDigest = digestFor(intended)
  const pendingDigest = digestFor(pending)

  const operations = pending
    .map((operation) => {
      const result = {
        path: operation.path,
        audience: operation.audience,
        kind: operation.kind,
        operationId: operation.operationId,
        createOnly: true,
        fieldsSha256: digestJson(operation.documentFields),
      }
      if (operation.recordKey) result.recordKey = operation.recordKey
      if (operation.audience === 'private' && !includePrivate) {
        result.redacted = true
      } else {
        result.fields = operation.documentFields
      }
      return result
    })
    .sort((left, right) => left.path.localeCompare(right.path))

  const editGenerations = (remote.editGenerations ?? []).map((edit) => ({
    generation: edit.generation,
    revision: edit.revision,
    records: edit.records,
    receipts: edit.receipts,
  }))

  return {
    mode: 'seed-plan',
    writes: 0,
    epoch,
    datasetId,
    revision,
    seedDigest,
    pendingDigest,
    operations,
    alreadySeeded: unique(alreadySeeded).sort(),
    preserved: {
      sales: {
        count: (remote.sales ?? []).length,
        ids: unique((remote.sales ?? []).map((sale) => sale.saleId ?? sale.key)).sort(),
      },
      stockOperations: {
        count: (remote.stockOperations ?? []).length,
        ids: unique((remote.stockOperations ?? []).map((operation) => operation.operationId ?? operation.key)).sort(),
      },
      results: { count: (remote.results ?? []).length },
      legacyQueues: {
        catalog: remote.catalogCount,
        initialImport: remote.initialImport,
        editGenerations,
      },
      privateManifests: (remote.manifests ?? []).map((manifest) => ({
        datasetId: manifest.datasetId,
        ownerPresent: manifest.ownerPresent,
        products: manifest.productIds.length,
        receipts: manifest.receiptKeys.length,
      })),
    },
    blocking: [...blocking].sort(),
    notes: notes.sort(compareMismatches),
  }
}

function trustedRecordedTime(value) {
  const recorded = integerOrNull(value?.recordedAtMillis)
  if (recorded !== null && recorded >= 0) return recorded
  const edited = integerOrNull(value?.editedAtMillis)
  if (edited !== null && edited >= 0) return edited
  return null
}

function newestLegacyReceipt(edit, recordKey) {
  let best = null
  for (const receipt of edit.receiptsDetail ?? []) {
    if (receipt.conflict) continue
    if (!(receipt.recordKeys ?? []).includes(recordKey)) continue
    const revision = integerOrNull(receipt.revision)
    if (revision === null) continue
    if (!best
      || revision > best.revision
      || (revision === best.revision && String(receipt.key).localeCompare(String(best.receipt.key)) > 0)) {
      best = { revision, receipt }
    }
  }
  return best?.receipt ?? null
}

function legacyHeadDocument({
  recordKey,
  recordFields,
  recordedAtMillis,
  dependencies,
  datasetId,
  actorUid,
  generation,
  legacyRevision,
  legacyOperationId,
}) {
  const document = {
    recordKey: rest.text(recordKey),
    fields: rest.map(recordFields),
    stamps: rest.map(recordedAtMillis !== null
      ? headStamps(recordKey, recordFields, recordedAtMillis, datasetId, actorUid ?? 'migration')
      : {}),
    deleted: rest.bool(false),
    dependencies: rest.list(dependencies.map(rest.text)),
    legacyIntent: rest.bool(true),
    legacyGeneration: rest.text(String(generation)),
  }
  if (recordedAtMillis !== null) document.recordedAtMillis = rest.int(recordedAtMillis)
  else document.legacyUnversioned = rest.bool(true)
  if (legacyRevision !== null) document.legacyRevision = rest.int(legacyRevision)
  if (legacyOperationId) document.legacyOperationId = rest.text(legacyOperationId)
  if (actorUid) document.legacyActorUid = rest.text(actorUid)
  return document
}

export function legacyIntentPlan({ exports, remote, includePrivate = false }) {
  const rooms = exports ?? []
  if (rooms.length === 0) throw new Error('At least one Room export is required')
  const datasetId = rooms[0].datasetId
  const epoch = remote.live?.epoch ?? migrationOperationId(datasetId, 'epoch', datasetId)
  const blocking = new Set()
  const notes = []
  const alreadyConverted = []
  const candidates = []
  const note = (code, detail) => notes.push({ area: 'legacy-intents', code, detail: String(detail) })

  if (rooms.some((room) => room.datasetId !== datasetId)) {
    blocking.add('export-dataset-mismatch')
    notes.push({
      area: 'datasets',
      code: 'export-dataset-mismatch',
      detail: unique(rooms.map((room) => room.datasetId)).join(','),
    })
  }

  const catalog = catalogOf(rooms[0]) ?? {}
  const catalogExcluded = new Set([...headExcludedFields, 'recordedAtMillis', 'editedAtMillis'])
  const privateExcluded = new Set(['recordedAtMillis', 'editedAtMillis'])
  const exportRecordFields = new Map()
  for (const family of publicRecordFamilies) {
    const records = Array.isArray(catalog[family]) ? catalog[family] : []
    for (const record of records) {
      if (!record || typeof record !== 'object' || typeof record.id !== 'string' || record.id.length === 0) continue
      exportRecordFields.set(`${family}-${record.id}`, encodeRecordFields(record, catalogExcluded))
    }
  }
  for (const record of Array.isArray(catalog.products) ? catalog.products : []) {
    if (!record || typeof record.id !== 'string') continue
    const buyingPrice = record.buyingPrice ?? record.buyingPriceRupees
    if (buyingPrice === undefined || buyingPrice === null) continue
    exportRecordFields.set(`productCosts-${record.id}`, { buyingPrice: encodeRest(buyingPrice) })
  }

  const activeGeneration = remote.active?.generation
  if (!activeGeneration && (remote.editGenerations ?? []).some((edit) => (edit.edits ?? []).length > 0)) {
    blocking.add('legacy-intent-generation-unknown')
    note('legacy-intent-generation-unknown', 'active legacy generation missing')
  }
  for (const edit of remote.editGenerations ?? []) {
    const edits = edit.edits ?? []
    if (edits.length === 0) continue
    if (!activeGeneration) continue
    if (edit.generation !== activeGeneration) {
      note('legacy-intent-stale-generation', edit.generation)
      continue
    }
    for (const record of edits) {
      const recordKey = record.recordKey
      const row = record.row
      if (typeof recordKey !== 'string' || recordKey.length === 0) continue
      if (!row || typeof row !== 'object' || Array.isArray(row)) continue
      const audience = recordKey.startsWith('productCosts-') ? 'private' : 'public'
      const path = `liveGenerations/${epoch}/${audience === 'private' ? 'privateHeads' : 'publicHeads'}/${recordKey}`
      const recordedAtMillis = trustedRecordedTime(row)
      const recordFields = encodeRecordFields(row, audience === 'private' ? privateExcluded : catalogExcluded)
      const exportFields = exportRecordFields.get(recordKey)
      if (exportFields && canonicalJson(exportFields) !== canonicalJson(recordFields)) {
        blocking.add(`legacy-intent-conflict:${path}`)
        continue
      }
      const receipt = newestLegacyReceipt(edit, recordKey)
      const actorUid = receipt?.actorUid ? String(receipt.actorUid) : null
      const operationId = receipt?.key
        ?? migrationOperationId(datasetId, 'legacy-catalog-intent', `${edit.generation}:${recordKey}`)
      const documentFields = legacyHeadDocument({
        recordKey,
        recordFields,
        recordedAtMillis,
        dependencies: [],
        datasetId,
        actorUid,
        generation: edit.generation,
        legacyRevision: integerOrNull(record.revision),
        legacyOperationId: receipt?.key ?? null,
      })
      candidates.push({
        path,
        audience,
        kind: 'head',
        recordKey,
        operationId,
        source: 'legacy-catalog-intent',
        documentFields,
        hasTrustedTime: recordedAtMillis !== null,
      })
    }
  }

  for (const manifest of remote.manifests ?? []) {
    const productEntries = manifest.products ?? []
    if (manifest.datasetId !== datasetId) {
      if (productEntries.length > 0 || (manifest.productIds ?? []).length > 0) {
        blocking.add('legacy-photo-intent-dataset-mismatch')
        note('legacy-photo-intent-dataset-mismatch', manifest.datasetId)
      }
      continue
    }
    for (const entry of productEntries) {
      const productId = entry.productId
      if (typeof productId !== 'string' || productId.length === 0) continue
      const recordKey = `productPhotos-${productId}`
      const path = `liveGenerations/${epoch}/privateHeads/${recordKey}`
      const recordedAtMillis = trustedRecordedTime(entry)
      const operationId = typeof entry.operationId === 'string' && entry.operationId.length > 0
        ? entry.operationId
        : migrationOperationId(datasetId, 'legacy-photo-intent', `${manifest.datasetId}:${productId}`)
      const version = integerOrNull(entry.version) ?? 0
      const photos = Array.isArray(entry.photos) ? entry.photos : []
      const documentFields = legacyHeadDocument({
        recordKey,
        recordFields: {
          productId: rest.text(productId),
          operationId: rest.text(operationId),
          version: rest.text(String(version)),
          photos: rest.list(photos.map((photo) => rest.map({
            fileId: rest.text(String(photo.fileId)),
            sha256: rest.text(String(photo.sha256)),
            sizeBytes: rest.text(String(photo.sizeBytes)),
          }))),
        },
        recordedAtMillis,
        dependencies: [`products-${productId}`],
        datasetId,
        actorUid: manifest.ownerUid ? String(manifest.ownerUid) : null,
        generation: `photoSync:${manifest.datasetId}`,
        legacyRevision: null,
        legacyOperationId: operationId,
      })
      candidates.push({
        path,
        audience: 'private',
        kind: 'head',
        recordKey,
        operationId,
        source: 'legacy-photo-intent',
        documentFields,
        hasTrustedTime: recordedAtMillis !== null,
      })
    }
  }

  const epochHeads = remote.headsByEpoch?.[epoch]
    ?? (remote.epoch === epoch
      ? { publicHeads: remote.publicHeads, privateHeads: remote.privateHeads }
      : { publicHeads: [], privateHeads: [] })
  const publicByKey = new Map((epochHeads.publicHeads ?? []).map((head) => [head.recordKey, head.fields]))
  const privateByKey = new Map((epochHeads.privateHeads ?? []).map((head) => [head.key, head.fields]))
  const groups = new Map()
  for (const candidate of candidates) {
    const group = groups.get(candidate.path) ?? []
    group.push(candidate)
    groups.set(candidate.path, group)
  }

  const conversions = []
  const pending = []
  for (const path of [...groups.keys()].sort()) {
    const group = groups.get(path)
    const reference = canonicalJson(group[0].documentFields)
    if (group.some((candidate) => canonicalJson(candidate.documentFields) !== reference)) {
      blocking.add(`legacy-intent-duplicate:${path}`)
      continue
    }
    const candidate = group[0]
    const existing = candidate.audience === 'private'
      ? privateByKey.get(candidate.recordKey)
      : publicByKey.get(candidate.recordKey)
    if (existing) {
      if (comparableHeadJson(existing) === comparableHeadJson(candidate.documentFields)) {
        alreadyConverted.push(path)
        conversions.push(candidate)
      } else {
        blocking.add(`legacy-intent-conflict:${path}`)
        continue
      }
    } else {
      pending.push(candidate)
      conversions.push(candidate)
    }
    if (!candidate.hasTrustedTime) note('legacy-unversioned-intent', path)
  }

  const digestOperation = (candidate) => ({
    path: candidate.path,
    audience: candidate.audience,
    kind: candidate.kind,
    recordKey: candidate.recordKey ?? null,
    operationId: candidate.operationId,
    fields: candidate.documentFields,
  })
  const digestFor = (list) => digestJson({
    datasetId,
    epoch,
    operations: list.map(digestOperation).sort((left, right) => left.path.localeCompare(right.path)),
  })
  const convertedDigest = digestFor(conversions)
  const pendingDigest = digestFor(pending)

  const operations = pending
    .map((candidate) => {
      const result = {
        path: candidate.path,
        audience: candidate.audience,
        kind: 'head',
        recordKey: candidate.recordKey,
        operationId: candidate.operationId,
        createOnly: true,
        source: candidate.source,
        fieldsSha256: digestJson(candidate.documentFields),
      }
      if (candidate.audience === 'private' && !includePrivate) {
        result.redacted = true
      } else {
        result.fields = candidate.documentFields
      }
      return result
    })
    .sort((left, right) => left.path.localeCompare(right.path))

  const editGenerations = (remote.editGenerations ?? []).map((edit) => ({
    generation: edit.generation,
    revision: edit.revision,
    records: edit.records,
    receipts: edit.receipts,
  }))

  return {
    mode: 'legacy-intent-plan',
    writes: 0,
    epoch,
    datasetId,
    convertedDigest,
    pendingDigest,
    operations,
    alreadyConverted: unique(alreadyConverted).sort(),
    blocking: [...blocking].sort(),
    notes: notes.sort(compareMismatches),
    preserved: {
      legacyQueues: {
        catalog: remote.catalogCount,
        initialImport: remote.initialImport,
        editGenerations,
      },
      privateManifests: (remote.manifests ?? []).map((manifest) => ({
        datasetId: manifest.datasetId,
        ownerPresent: manifest.ownerPresent,
        products: manifest.productIds.length,
        receipts: manifest.receiptKeys.length,
      })),
    },
  }
}

const activationChecklist = [
  'wire-backend-rules',
  'lww-normalization',
  'durable-deletion',
  'dependencies-atomicity',
  'table-coverage',
  'financial-regression',
  'carts',
  'privacy-photos',
  'lifecycle-restore',
  'ui-end-to-end',
]

export function activationPlan({ exports, remote, preflight }) {
  const inventoryPlan = inventory({ exports, remote })
  const seed = seedPlan({ exports, remote })
  const legacy = legacyIntentPlan({ exports, remote })

  const datasetId = seed.datasetId
  const epoch = seed.epoch
  const revision = seed.revision
  const activationId = migrationOperationId(datasetId, 'activation', epoch)

  // Stage counts come from the seed plan: seeded paths are already in place and
  // pending paths are still intended seed operations. Already-seeded paths have
  // no document fields in the plan, so their deterministic identity string is
  // hashed; pending operations contribute the document field digest directly.
  const categories = [
    ['publicHeads', (path) => path.startsWith(`liveGenerations/${epoch}/publicHeads/`)],
    ['privateHeads', (path) => path.startsWith(`liveGenerations/${epoch}/privateHeads/`)],
    ['stockBalances', (path) => path.startsWith('stockBalances/')],
    ['stockHistory', (path) => path.startsWith('stockOperations/')],
  ]
  const stageCounts = {}
  for (const [name, matches] of categories) {
    const seededPaths = seed.alreadySeeded.filter(matches)
    const pendingOperations = seed.operations.filter((operation) => matches(operation.path))
    const fieldDigests = [
      ...seededPaths.map((path) => `seeded:${path}`),
      ...pendingOperations.map((operation) => operation.fieldsSha256),
    ].sort()
    stageCounts[name] = {
      expected: seededPaths.length + pendingOperations.length,
      seeded: seededPaths.length,
      pending: pendingOperations.length,
      fieldsSha256: digestJson(fieldDigests),
    }
  }

  const salesIds = unique(seed.preserved?.sales?.ids ?? []).sort()
  const salesCount = seed.preserved?.sales?.count ?? salesIds.length
  const originsMissing = inventoryPlan.mismatches.filter((mismatch) => (
    mismatch.code === 'cart-origin-missing'
  )).length
  const legacyUnversioned = legacy.notes.filter((entry) => (
    entry.code === 'legacy-unversioned-intent'
  )).length

  const stage = {
    publicHeads: stageCounts.publicHeads,
    privateHeads: stageCounts.privateHeads,
    stockBalances: stageCounts.stockBalances,
    stockHistory: stageCounts.stockHistory,
    sales: { count: salesCount, ids: salesIds },
    carts: {
      records: (remote.cartRecords ?? []).length,
      heads: (remote.cartHeads ?? []).length,
      originsMissing,
    },
    legacyIntents: {
      converted: legacy.alreadyConverted.length,
      pending: legacy.operations.length,
      unversioned: legacyUnversioned,
    },
  }

  const inventoryDigest = digestJson({
    datasetId,
    epoch,
    mismatches: inventoryPlan.mismatches,
    bindingDecision: inventoryPlan.binding.decision,
    bindingReasons: inventoryPlan.binding.reasons,
    notes: inventoryPlan.notes,
  })
  const seedDigest = seed.seedDigest
  const pendingSeedDigest = seed.pendingDigest
  const convertedDigest = legacy.convertedDigest
  const pendingLegacyDigest = legacy.pendingDigest
  // The parity digest is fixed before any preflight evidence exists so an
  // operator can compute it, run the checks and attach the matching evidence.
  const parityDigest = digestJson({
    datasetId,
    epoch,
    revision,
    inventoryMismatches: inventoryPlan.mismatches,
    bindingDecision: inventoryPlan.binding.decision,
    seedDigest,
    convertedDigest,
    stage: {
      publicHeads: stage.publicHeads.expected,
      privateHeads: stage.privateHeads.expected,
      stockBalances: stage.stockBalances.expected,
      stockHistory: stage.stockHistory.expected,
      sales: stage.sales.count,
      carts: stage.carts,
      legacyIntents: stage.legacyIntents,
    },
    preservedSalesIds: seed.preserved?.sales?.ids ?? [],
    preservedStockIds: seed.preserved?.stockOperations?.ids ?? [],
  })
  const digests = {
    inventoryDigest,
    seedDigest,
    pendingSeedDigest,
    convertedDigest,
    pendingLegacyDigest,
    parityDigest,
  }

  const gates = []
  const mismatchCodes = unique(inventoryPlan.mismatches.map((mismatch) => mismatch.code)).sort()
  gates.push({
    name: 'inventory',
    ok: inventoryPlan.mismatches.length === 0,
    blocking: ['inventory-mismatch'],
    detail: mismatchCodes.join(','),
  })

  const binding = inventoryPlan.binding
  gates.push({
    name: 'dataset-binding',
    ok: binding.decision === 'bindable',
    blocking: ['binding-blocked'],
    detail: [binding.decision, ...(binding.reasons ?? [])].join(','),
  })

  const seedBlocking = seed.blocking ?? []
  const seedOk = seedBlocking.length === 0 && seed.operations.length === 0
  gates.push({
    name: 'seed-complete',
    ok: seedOk,
    blocking: unique(['seed-incomplete', ...seedBlocking]),
    detail: seedOk ? 'complete' : (seedBlocking.join(',') || `${seed.operations.length} pending seed operation(s)`),
  })

  const legacyBlocking = legacy.blocking ?? []
  const legacyOk = legacyBlocking.length === 0 && legacy.operations.length === 0
  gates.push({
    name: 'legacy-intents-settled',
    ok: legacyOk,
    blocking: unique(['legacy-intents-pending', ...legacyBlocking]),
    detail: legacyOk ? 'settled' : (legacyBlocking.join(',') || `${legacy.operations.length} pending legacy intent(s)`),
  })

  const exportedSaleIds = unique((exports ?? []).flatMap((exported) => (
    (exported.sales ?? []).map((sale) => sale.saleId)
  )))
  const remoteSaleIds = new Set((remote.sales ?? []).map((sale) => (
    sale.saleId ?? sale.key
  )).filter(Boolean))
  const missingExportedSales = exportedSaleIds.filter((saleId) => !remoteSaleIds.has(saleId))
  const seedSaleBlocking = seed.blocking.filter((code) => (
    code.startsWith('sale-history-missing') || code.startsWith('sale-identity-mismatch')
  ))
  const unresolvedSaleOperations = (remote.stockOperations ?? [])
    .filter((operation) => operation.kind === 'sale' && (!operation.saleId || !remoteSaleIds.has(operation.saleId)))
    .map((operation) => operation.key ?? operation.operationId ?? operation.saleId ?? '')
    .filter(Boolean)
  const historyIds = unique([
    ...missingExportedSales,
    ...unresolvedSaleOperations,
    ...seedSaleBlocking,
  ]).sort()
  const historyOk = missingExportedSales.length === 0
    && seedSaleBlocking.length === 0
    && unresolvedSaleOperations.length === 0
  gates.push({
    name: 'history-parity',
    ok: historyOk,
    blocking: ['history-parity-mismatch'],
    detail: historyIds.join(','),
  })

  const missingOrigins = inventoryPlan.mismatches.filter((mismatch) => (
    mismatch.code === 'cart-origin-missing'
  ))
  gates.push({
    name: 'origins',
    ok: missingOrigins.length === 0,
    blocking: ['origin-missing'],
    detail: unique(missingOrigins.map((mismatch) => mismatch.detail)).join(','),
  })

  const preflightBlocking = []
  let preflightEvidenceMissing = false
  let preflightDigestStale = false
  let preflightChecklistIncomplete = false
  if (!preflight || typeof preflight !== 'object' || Array.isArray(preflight)) {
    preflightEvidenceMissing = true
  } else {
    for (const key of ['rulesVersion', 'functionsVersion', 'indexesVersion']) {
      if (typeof preflight[key] !== 'string' || preflight[key].trim() === '') preflightEvidenceMissing = true
    }
    for (const key of ['rulesSha256', 'functionsSha256', 'indexesSha256']) {
      if (typeof preflight[key] !== 'string' || !/^[0-9a-f]{64}$/.test(preflight[key])) preflightEvidenceMissing = true
    }
    if (typeof preflight.parityDigest !== 'string') {
      preflightEvidenceMissing = true
    } else if (preflight.parityDigest !== parityDigest) {
      preflightDigestStale = true
    }
    const checklist = preflight.checklist
    if (!checklist || typeof checklist !== 'object' || Array.isArray(checklist)) {
      preflightEvidenceMissing = true
    } else if (activationChecklist.some((key) => checklist[key] !== true)) {
      preflightChecklistIncomplete = true
    }
  }
  if (preflightEvidenceMissing) preflightBlocking.push('preflight-evidence-missing')
  if (preflightDigestStale) preflightBlocking.push('preflight-digest-stale')
  if (preflightChecklistIncomplete) preflightBlocking.push('preflight-checklist-incomplete')
  gates.push({
    name: 'rules-functions',
    ok: preflightBlocking.length === 0,
    blocking: preflightBlocking,
    detail: preflightBlocking.length === 0 ? 'verified' : preflightBlocking.join(','),
  })

  const markerCounts = rest.map({
    publicHeads: rest.int(stage.publicHeads.expected),
    privateHeads: rest.int(stage.privateHeads.expected),
    stockBalances: rest.int(stage.stockBalances.expected),
    stockHistory: rest.int(stage.stockHistory.expected),
    sales: rest.int(stage.sales.count),
    carts: rest.int(stage.carts.records),
  })
  const markerFields = {
    schemaVersion: rest.int(2),
    minimumClientProtocol: rest.int(2),
    datasetId: rest.text(datasetId),
    epoch: rest.text(epoch),
    state: rest.text('active'),
    activationId: rest.text(activationId),
    seedDigest: rest.text(seedDigest),
    convertedDigest: rest.text(convertedDigest),
    parityDigest: rest.text(parityDigest),
    legacyWriters: rest.text('blocked'),
    legacyCollections: rest.text('read-only'),
    counts: markerCounts,
  }

  const live = remote.live ?? null
  const matchesActiveMarker = Boolean(live)
    && live.datasetId === datasetId
    && live.epoch === epoch
    && live.schemaVersion === 2
    && live.minimumClientProtocol === 2
    && live.activationId === activationId
    && live.seedDigest === seedDigest
    && live.convertedDigest === convertedDigest
    && live.parityDigest === parityDigest
  let markerAllowed = false
  let existingMarker = false
  let alreadyActivated = false
  let markerBlocking = []
  let precondition
  if (!live) {
    markerAllowed = true
    existingMarker = false
    precondition = { exists: false, state: null, datasetId, epoch }
  } else if (live.state === 'preparing') {
    existingMarker = true
    precondition = { exists: true, state: 'preparing', datasetId, epoch }
    if (live.datasetId === datasetId && live.epoch === epoch) {
      markerAllowed = true
    } else {
      markerBlocking = ['marker-identity-mismatch']
    }
  } else if (live.state === 'active') {
    existingMarker = true
    precondition = { exists: true, state: 'active', datasetId, epoch }
    if (matchesActiveMarker) {
      markerAllowed = true
      alreadyActivated = true
    } else {
      markerBlocking = ['already-activated-different-marker']
    }
  } else if (live.state === 'blocked') {
    existingMarker = true
    markerBlocking = ['marker-blocked']
    precondition = { exists: true, state: 'blocked', datasetId, epoch }
  } else {
    existingMarker = true
    markerBlocking = ['marker-state-invalid']
    precondition = { exists: true, state: live.state ?? null, datasetId, epoch }
  }
  gates.push({
    name: 'marker',
    ok: markerBlocking.length === 0,
    blocking: markerBlocking,
    detail: markerBlocking.length > 0
      ? markerBlocking.join(',')
      : (alreadyActivated ? 'already-active' : (live ? `state:${live.state}` : 'create')),
  })

  const allGatesOk = gates.every((gate) => gate.ok)
  const writesMarker = allGatesOk && markerAllowed && !alreadyActivated
  const operations = writesMarker ? [{
    path: 'sync/live',
    kind: 'activation-marker',
    atomic: true,
    operationId: activationId,
    createOnly: !existingMarker,
    precondition,
    fields: markerFields,
  }] : []

  const marker = {
    path: 'sync/live',
    atomic: true,
    atomicWriteCount: operations.length,
    alreadyActivated,
    activationId,
    precondition,
    fields: markerAllowed && !alreadyActivated ? markerFields : null,
    fieldsSha256: markerAllowed && !alreadyActivated ? digestJson(markerFields) : null,
  }

  const blocking = unique(gates
    .filter((gate) => !gate.ok)
    .flatMap((gate) => gate.blocking)).sort()

  const notesSeen = new Set()
  const notes = []
  const addNote = (note) => {
    const key = `${note.area}\u0000${note.code}\u0000${note.detail}`
    if (notesSeen.has(key)) return
    notesSeen.add(key)
    notes.push(note)
  }
  for (const note of inventoryPlan.notes ?? []) addNote(note)
  for (const note of seed.notes ?? []) addNote(note)
  for (const note of legacy.notes ?? []) addNote(note)
  for (const gate of gates) {
    if (gate.ok) continue
    for (const code of gate.blocking) {
      addNote({ area: 'activation-gate', code, detail: gate.detail || gate.name })
    }
  }
  notes.sort(compareMismatches)

  const preserved = {
    ...seed.preserved,
    legacyEditGenerations: legacy.preserved?.legacyQueues?.editGenerations ?? [],
  }

  const preflightReport = {
    required: [...activationChecklist],
    provided: Boolean(preflight && typeof preflight === 'object' && !Array.isArray(preflight)),
    rulesVersion: typeof preflight?.rulesVersion === 'string' ? preflight.rulesVersion : null,
    functionsVersion: typeof preflight?.functionsVersion === 'string' ? preflight.functionsVersion : null,
    indexesVersion: typeof preflight?.indexesVersion === 'string' ? preflight.indexesVersion : null,
    parityDigest: typeof preflight?.parityDigest === 'string' ? preflight.parityDigest : null,
  }

  const legacyWriters = {
    blocked: writesMarker || alreadyActivated,
    enforceVia: 'minimumClientProtocol',
    minimumClientProtocol: 2,
    active: [],
    readOnly: ['catalog', 'roomCatalogGenerations', 'roomCatalogEdits', 'photoSync'],
  }

  return {
    mode: 'activation-plan',
    writes: 0,
    datasetId,
    epoch,
    revision,
    stage,
    digests,
    gates,
    preflight: preflightReport,
    marker,
    operations,
    legacyWriters,
    blocking,
    notes,
    preserved,
  }
}

export function parseArgs(argv) {
  const flag = argv[0]
  if ((flag !== '--dry-run' && flag !== '--seed-plan' && flag !== '--legacy-intents' && flag !== '--activation')
    || argv.slice(1).some((value) => value.startsWith('-'))) {
    throw new Error('live-sync-migrate supports only --dry-run and --seed-plan; --legacy-intents adds the legacy-intent plan; --activation produces the activation plan')
  }
  const positionals = argv.slice(1)
  if (positionals.length < 3) {
    throw new Error(`Usage: node tools/firestore/live-sync-migrate.mjs ${flag} PROJECT SHOP SOURCE_JSON [OTHER_JSON ...] (flags: --dry-run, --seed-plan, --legacy-intents, --activation)`)
  }
  const [project, shop, ...sources] = positionals
  const mode = flag === '--seed-plan'
    ? 'seed-plan'
    : flag === '--legacy-intents'
      ? 'legacy-intent-plan'
      : flag === '--activation'
        ? 'activation-plan'
        : 'dry-run'
  return { mode, project, shop, sources }
}

async function readActivationPreflight(value) {
  if (!value || value.trim() === '') return undefined
  const trimmed = value.trim()
  const source = trimmed.startsWith('{') ? trimmed : await readFile(trimmed, 'utf8')
  try {
    return JSON.parse(source)
  } catch {
    throw new Error('BIKEPART_ACTIVATION_PREFLIGHT must be inline JSON or a path to a JSON file')
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  let args
  try {
    args = parseArgs(process.argv.slice(2))
  } catch (error) {
    console.error(error.message)
    process.exit(2)
  }
  try {
    const db = firestoreReader({
      project: args.project,
      shop: args.shop,
      host: process.env.FIRESTORE_EMULATOR_HOST,
      token: process.env.BIKEPART_CUTOVER_TOKEN,
    })
    const exports = await loadExports(args.sources)
    const remote = await readRemote(db)
    if (args.mode === 'seed-plan') {
      const plan = seedPlan({ exports, remote })
      console.log(JSON.stringify(plan, null, 2))
      process.exit(plan.blocking.length === 0 ? 0 : 1)
    }
    if (args.mode === 'legacy-intent-plan') {
      const plan = legacyIntentPlan({ exports, remote })
      console.log(JSON.stringify(plan, null, 2))
      process.exit(plan.blocking.length === 0 ? 0 : 1)
    }
    if (args.mode === 'activation-plan') {
      const preflight = await readActivationPreflight(process.env.BIKEPART_ACTIVATION_PREFLIGHT)
      const plan = activationPlan({ exports, remote, preflight })
      console.log(JSON.stringify(plan, null, 2))
      process.exit(plan.blocking.length === 0 ? 0 : 1)
    }
    const report = inventory({ exports, remote })
    console.log(JSON.stringify(report, null, 2))
    process.exit(report.mismatches.length === 0 && report.binding.decision !== 'blocked' ? 0 : 1)
  } catch (error) {
    console.error(error.message)
    process.exit(2)
  }
}
