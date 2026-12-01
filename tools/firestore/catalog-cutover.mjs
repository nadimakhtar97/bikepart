import assert from 'node:assert/strict'
import { createHash, randomUUID } from 'node:crypto'
import { link, readFile, unlink, writeFile } from 'node:fs/promises'
import { pathToFileURL } from 'node:url'

const cutoverPath = 'roomCatalog/cutover'
const activePath = 'roomCatalog/active'
const markerPath = 'imports/initialCatalog'
const pageSize = 512 * 1024
const uuid = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/
const text = (value) => ({ stringValue: value })
const count = (value) => ({ integerValue: String(value) })
const hash = (value) => createHash('sha256').update(value).digest('hex')

export function firestore({ project, shop, host, token }) {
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
  const name = (path) => path ? `${root}/${path}` : root

  async function request(path, { method = 'GET', body, missing = false } = {}) {
    const response = await fetch(`${service}/v1/${path}`, {
      method, body: body && JSON.stringify(body),
      headers: { Authorization: `Bearer ${host ? 'owner' : token}`, 'Content-Type': 'application/json' },
      signal: AbortSignal.timeout(30_000),
    })
    if (missing && response.status === 404) return null
    if (!response.ok) throw new Error(`Firestore ${method} ${path}: ${response.status} ${await response.text()}`)
    return response.json()
  }

  const commit = (writes) => request(`${database}/documents:commit`, { method: 'POST', body: { writes } })
  const set = (path, fields, currentDocument) => ({ update: { name: name(path), fields }, currentDocument })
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
    commit,
    set,
    put: (path, fields, condition) => commit([set(path, fields, condition)]),
  }
}

function productIndex(catalog) {
  const products = new Map()
  for (const product of catalog.products) {
    assert.match(product.id, uuid)
    assert.equal(product.sku, `BP-${product.id.toUpperCase()}`)
    assert(!products.has(product.id), 'Duplicate product identity')
    products.set(product.id, { id: product.id, sku: product.sku, title: JSON.parse(product.details).title })
  }
  return products
}

function inputs(primary, secondary) {
  for (const phone of [primary, secondary]) {
    assert.match(phone.datasetId, uuid)
    assert.match(phone.revision, /^\d+$/)
    assert.equal(typeof phone.payload, 'string')
  }
  const payload = Buffer.from(primary.payload)
  assert(payload.length > 0 && payload.length <= 64 * 1024 * 1024)
  // Keep the original wire bytes. Rounding JSON numbers here could corrupt whole-rupee amounts.
  const source = JSON.parse(primary.payload)
  const other = JSON.parse(secondary.payload)
  const sourceProducts = productIndex(source)
  const secondaryProducts = productIndex(other)
  const aliases = new Map(source.aliases.map((alias) => [JSON.stringify([alias.namespace, alias.code]), alias]))
  for (const alias of other.aliases) {
    const shared = aliases.get(JSON.stringify([alias.namespace, alias.code]))
    assert(!shared || shared.kind === alias.kind && shared.target === alias.target,
      `Barcode ${alias.code} needs Admin reconciliation before cutover`)
  }
  return {
    payload,
    identity: {
      datasetId: text(primary.datasetId), secondaryDatasetId: text(secondary.datasetId),
      seedSha256: text(hash(payload)), secondarySha256: text(hash(secondary.payload)),
      sourceRevision: text(primary.revision), secondaryRevision: text(secondary.revision),
    },
    review: {
      matched: [...secondaryProducts.values()].filter(({ id }) => sourceProducts.has(id)),
      unmatched: [...secondaryProducts.values()].filter(({ id }) => !sourceProducts.has(id)),
    },
  }
}

async function legacy(db) {
  const products = await db.list('catalog')
  const marker = await db.get(markerPath)
  return [...products, ...(marker ? [marker] : [])].sort((left, right) => left.name.localeCompare(right.name))
}

function validateArchive(db, lock, saved) {
  assert.equal(saved.root, db.root)
  assert.deepEqual(saved.identity, Object.fromEntries(Object.keys(saved.identity).map((key) => [key, lock.fields[key]])))
  const seen = new Set()
  for (const entry of saved.legacy) {
    const path = entry.name.slice(db.root.length + 1)
    assert(entry.name.startsWith(db.root + '/') && (path === markerPath || /^catalog\/[^/]+$/.test(path)))
    assert(!seen.has(entry.name) && entry.fields && entry.updateTime, 'Invalid archived document')
    seen.add(entry.name)
  }
}

const archivedContents = (documents) => documents.map(({ name, fields }) => ({ name, fields }))

async function writeArchive(path, archive) {
  const temporary = `${path}.${randomUUID()}.tmp`
  await writeFile(temporary, JSON.stringify(archive, null, 2) + '\n', { mode: 0o600, flush: true, flag: 'wx' })
  try {
    await link(temporary, path)
  } catch (error) {
    if (error.code !== 'EEXIST') throw error
  } finally {
    await unlink(temporary)
  }
}

function pagesFor(lock, seed) {
  const pages = []
  const generation = lock.fields.generation.stringValue
  for (let start = 0; start < seed.payload.length; start += pageSize) {
    const path = `roomCatalogGenerations/${generation}/pages/${pages.length}`
    const bytesValue = seed.payload.subarray(start, start + pageSize).toString('base64')
    pages.push({ path, fields: { payload: { bytesValue } } })
  }
  return pages
}

async function verifyPages(db, lock, seed, stage = false) {
  const pages = pagesFor(lock, seed)
  for (const { path, fields } of pages) {
    const page = await db.get(path)
    if (stage && !page) await db.commit([verifyLock(lock), db.set(path, fields, { exists: false })])
    assert.deepEqual((await db.get(path))?.fields, fields, 'Staged seed page differs')
  }
  return pages.length
}

const phaseOf = (lock) => lock.fields.phase.stringValue
const verifyLock = (lock) => ({ verify: lock.name, currentDocument: { updateTime: lock.updateTime } })

async function transition(db, lock, phase, additional = {}) {
  const expected = { ...lock.fields, ...additional, phase: text(phase) }
  await db.put(cutoverPath, expected, { updateTime: lock.updateTime })
  const result = await db.get(cutoverPath)
  assert.deepEqual(result?.fields, expected, 'A concurrent operator advanced the cutover')
  return result
}

async function ensureStockBalances(db, seed, lock) {
  const products = JSON.parse(Buffer.from(seed.payload).toString('utf8')).products
  const missing = []
  for (const product of products) {
    const path = `stockBalances/${product.id}`
    const expected = { datasetId: seed.identity.datasetId, onHand: count(product.quantity), revision: count(0),
      operationId: text(''), allocationDesignationId: text(''), allocatedQuantity: count(0) }
    const current = await db.get(path)
    if (current) assert.deepEqual(current.fields, expected, `Stock baseline differs for ${product.id}`)
    else missing.push(db.set(path, expected))
  }
  for (const write of missing) await db.commit([write])
}

export async function cutover(db, { phase, primary, secondary, archive, adminUid, screensVerified }) {
  assert.match(adminUid, /^[A-Za-z0-9_-]+$/)
  const member = await db.get(`members/${adminUid}`)
  assert.equal(member?.fields.role?.stringValue, 'admin', 'The selected actor must be a shop Admin')
  assert.equal(member?.fields.active?.booleanValue, true, 'The selected Admin is inactive')
  assert(await db.get(''), 'Shop document is missing')
  const seed = inputs(primary, secondary)
  const active = await db.get(activePath)
  let lock = await db.get(cutoverPath)
  if (phase === 'prepare' && !lock) {
    assert(!active, 'The Room catalog is already active')
    await db.put(cutoverPath, { ...seed.identity, generation: text(randomUUID()), phase: text('preparing') }, { exists: false })
    lock = await db.get(cutoverPath)
  }
  if (phase === 'recover' && !lock && !active) {
    const saved = JSON.parse(await readFile(archive, 'utf8'))
    validateArchive(db, { fields: seed.identity }, saved)
    assert.deepEqual(archivedContents(await legacy(db)), archivedContents(saved.legacy), 'Legacy recovery verification failed')
    return
  }
  assert(lock, 'Prepare the cutover first')
  for (const [field, value] of Object.entries(seed.identity)) {
    assert.deepEqual(lock.fields[field], value, 'Use the original exports to resume this cutover')
  }
  const phaseNow = phaseOf(lock)
  if (phase === 'prepare') {
    assert(['preparing', 'prepared'].includes(phaseNow) && !active)
    const documents = await legacy(db)
    await writeArchive(archive, { root: db.root, identity: seed.identity, legacy: documents, review: seed.review })
    const saved = JSON.parse(await readFile(archive, 'utf8'))
    validateArchive(db, lock, saved)
    assert.deepEqual(archivedContents(saved.legacy), archivedContents(documents), 'The archive does not match the frozen catalog')
    await verifyPages(db, lock, seed, true)
    if (phaseNow === 'preparing') {
      // Bind the exact recovery file before any reset can begin.
      await transition(db, lock, 'prepared', { archiveSha256: text(hash(await readFile(archive))) })
    }
    return seed.review
  }
  const recoveryFile = await readFile(archive)
  assert.equal(hash(recoveryFile), lock.fields.archiveSha256?.stringValue, 'The verified archive is required')
  const saved = JSON.parse(recoveryFile)
  validateArchive(db, lock, saved)
  if (phase === 'reset') {
    assert(['prepared', 'resetting', 'reset'].includes(phaseNow) && !active)
    await verifyPages(db, lock, seed)
    if (phaseNow === 'reset') return
    if (phaseNow === 'prepared') lock = await transition(db, lock, 'resetting')
    const expected = new Map(saved.legacy.map((entry) => [entry.name, entry.fields]))
    for (const document of await legacy(db)) {
      assert.deepEqual(document.fields, expected.get(document.name), 'Unexpected change in the frozen legacy catalog')
      await db.commit([verifyLock(lock), { delete: document.name, currentDocument: { updateTime: document.updateTime } }])
    }
    assert.deepEqual(await legacy(db), [], 'The legacy catalog is not empty')
    await transition(db, lock, 'reset')
  } else if (phase === 'activate') {
    const pageCount = await verifyPages(db, lock, seed)
    const manifest = {
      wireVersion: count(1), datasetId: seed.identity.datasetId, generation: lock.fields.generation,
      sequence: count(1), pageCount: count(pageCount), size: count(seed.payload.length), sha256: seed.identity.seedSha256,
    }
    if (['activated', 'retired'].includes(phaseNow)) {
      assert.deepEqual(active?.fields, manifest)
      return
    }
    assert(phaseNow === 'reset' && !active, 'Finish the reset before activation')
    assert.deepEqual(await legacy(db), [], 'The legacy catalog is not empty')
    await ensureStockBalances(db, seed, lock)
    await db.commit([
      db.set(activePath, manifest, { exists: false }),
      db.set(cutoverPath, { ...lock.fields, phase: text('activated') }, { updateTime: lock.updateTime }),
    ])
  } else if (phase === 'recover') {
    assert(!active, 'An active Room catalog requires the shop backup recovery process')
    assert(['prepared', 'resetting', 'reset', 'recovering'].includes(phaseNow))
    if (phaseNow !== 'recovering') lock = await transition(db, lock, 'recovering')
    for (const entry of saved.legacy) {
      const path = entry.name.slice(db.root.length + 1)
      const current = await db.get(path)
      if (current) assert.deepEqual(current.fields, entry.fields, 'A legacy record changed during recovery')
      else await db.commit([verifyLock(lock), db.set(path, entry.fields, { exists: false })])
    }
    assert.deepEqual(archivedContents(await legacy(db)), archivedContents(saved.legacy), 'Legacy recovery verification failed')
    await db.commit([{ delete: lock.name, currentDocument: { updateTime: lock.updateTime } }])
  } else if (phase === 'retire') {
    assert(screensVerified && active && ['activated', 'retired'].includes(phaseNow),
      'Verify the normal Stock, search, details and scanner workflows on both phones before retiring')
    assert.deepEqual(active.fields.generation, lock.fields.generation, 'The active seed changed')
    if (phaseNow !== 'retired') await transition(db, lock, 'retired')
  } else throw new Error('Use prepare, reset, activate, recover or retire')
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const [phase, project, shop, adminUid, sourceFile, otherFile, archive, ...flags] = process.argv.slice(2)
  const host = process.env.FIRESTORE_EMULATOR_HOST
  assert(host || flags.includes('--live-cutover'), 'Use a local emulator or explicitly authorize live cutover')
  if (!host && phase === 'reset') {
    assert(flags.includes('--recovery-verified'), 'Rehearse scoped reset, seed and recovery before the live reset')
  }
  const [primary, secondary] = await Promise.all([sourceFile, otherFile].map(async (path) => JSON.parse(await readFile(path))))
  const db = firestore({ project, shop, host, token: process.env.BIKEPART_CUTOVER_TOKEN })
  const result = await cutover(db, { phase, adminUid, primary, secondary, archive, screensVerified: flags.includes('--screens-verified') })
  console.log(result ? JSON.stringify(result, null, 2) : `Catalog cutover ${phase} complete`)
}
