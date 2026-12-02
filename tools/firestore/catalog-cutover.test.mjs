import assert from 'node:assert/strict'
import { test } from 'node:test'
import { mkdtemp, readFile, rm, writeFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { randomUUID } from 'node:crypto'
import { cutover, firestore } from './catalog-cutover.mjs'

function authToken(uid) {
  const json = (value) => Buffer.from(JSON.stringify(value)).toString('base64url')
  const now = Math.floor(Date.now() / 1000)
  return `${json({ alg: 'none', typ: 'JWT' })}.${json({
    aud: 'demo-bikepart-cutover', iss: 'https://securetoken.google.com/demo-bikepart-cutover',
    sub: uid, user_id: uid, iat: now, exp: now + 3600, auth_time: now,
    firebase: { sign_in_provider: 'custom' },
  })}.`
}

test('an isolated shop can recover a reset and resume publication with the same seed', async () => {
  const host = process.env.FIRESTORE_EMULATOR_HOST
  assert.match(host ?? '', /^(localhost|127\.0\.0\.1):\d+$/)
  const db = firestore({ project: 'demo-bikepart-cutover', shop: randomUUID(), host })
  const work = await mkdtemp(join(tmpdir(), 'bikepart-cutover-'))
  try {
    const original = {
      '': { name: { stringValue: 'Spare parts' } },
      'catalog/discontinued': { title: { stringValue: 'Old listing' } },
      'catalog/old-lever': { title: { stringValue: 'Old lever' } },
      'imports/initialCatalog': { complete: { booleanValue: false } },
      'imports/keep': { updated: { timestampValue: '2026-11-01T01:00:00Z' } },
      'members/admin': { active: { booleanValue: true }, role: { stringValue: 'admin' } },
      'sales/archive': { total: { integerValue: '9223372036854775807' } },
    }
    for (const [path, fields] of Object.entries(original)) await db.put(path, fields)
    const id = randomUUID()
    const category = randomUUID()
    const catalog = { categories: [{ id: category, name: 'Parts' }], products: [{
      id, sku: `BP-${id.toUpperCase()}`, price: 270, priceVersion: 0, priceOperationId: '',
      details: JSON.stringify({ title: 'Lever', category }), locations: [], quantity: 3, threshold: null, archived: false,
    }], attributes: [], options: [], makes: [], models: [], locations: [], templates: [], aliases: [] }
    const datasetId = randomUUID()
    const unmatched = randomUUID()
    const primary = { datasetId, revision: '12', payload: JSON.stringify(catalog) }
    const secondary = { datasetId: randomUUID(), revision: '6', payload: JSON.stringify({
      ...catalog, products: [...catalog.products, { ...catalog.products[0], id: unmatched,
        sku: `BP-${unmatched.toUpperCase()}`, details: JSON.stringify({ title: 'Second lever', category }) }],
    }) }
    const archive = join(work, 'archive.json')
    const run = (phase, extra) => cutover(db, { phase, primary, secondary, archive, adminUid: 'admin', ...extra })

    await run('prepare')
    const request = (path, method, uid, fields) => fetch(`http://${host}/v1/${db.name(path)}`, {
      method, headers: { Authorization: `Bearer ${authToken(uid)}`, 'Content-Type': 'application/json' },
      body: fields && JSON.stringify({ fields }), signal: AbortSignal.timeout(10_000),
    })
    assert.equal((await request('roomCatalog/cutover', 'GET', 'admin')).status, 200)
    assert.equal((await request('roomCatalog/cutover', 'GET', 'not-a-member')).status, 403)
    assert.equal((await request('roomCatalog/cutover', 'PATCH', 'admin', { phase: { stringValue: 'retired' } })).status, 403)
    assert.equal((await request('imports/initialCatalog', 'PATCH', 'admin',
      { complete: { booleanValue: true } })).status, 403)
    await assert.rejects(run('activate'))
    const saved = await readFile(archive, 'utf8')
    const report = JSON.parse(saved)
    assert.equal(report.review.unmatched[0].id, unmatched)
    assert.deepEqual((await db.get('catalog/discontinued')).fields, original['catalog/discontinued'])
    await writeFile(archive, saved + ' ')
    await assert.rejects(run('reset'), /verified archive/)
    await writeFile(archive, saved)

    // Interrupt the reset after one archived record has been deleted.
    const prepared = await db.get('roomCatalog/cutover')
    const first = await db.get('catalog/discontinued')
    await db.commit([
      db.set('roomCatalog/cutover', { ...prepared.fields, phase: { stringValue: 'resetting' } },
        { updateTime: prepared.updateTime }),
      { delete: first.name, currentDocument: { updateTime: first.updateTime } },
    ])
    await run('reset')
    assert.equal(await db.get('catalog/discontinued'), null)
    assert.equal(await db.get('catalog/old-lever'), null)
    assert.equal(await db.get('imports/initialCatalog'), null)
    assert.equal(await db.get('roomCatalog/active'), null)
    for (const path of ['', 'imports/keep', 'members/admin', 'sales/archive']) {
      assert.deepEqual((await db.get(path)).fields, original[path])
    }
    await run('recover')
    await run('recover')
    for (const [path, fields] of Object.entries(original)) assert.deepEqual((await db.get(path)).fields, fields)

    await run('prepare')
    await run('prepare')
    await run('reset')
    await run('reset')
    await run('activate')
    const published = await db.get('roomCatalog/active')
    assert.deepEqual((await db.get(`stockBalances/${id}`)).fields, {
      datasetId: { stringValue: datasetId }, onHand: { integerValue: '3' },
      revision: { integerValue: '0' }, operationId: { stringValue: '' },
      allocationDesignationId: { stringValue: '' }, allocatedQuantity: { integerValue: '0' },
    })
    await run('activate')
    assert.equal((await db.get('roomCatalog/active')).updateTime, published.updateTime)
    assert.equal(published.fields.datasetId.stringValue, datasetId)
    await assert.rejects(run('recover'))
    await assert.rejects(run('retire'))
    await run('retire', { screensVerified: true })
    const lock = await db.get('roomCatalog/cutover')
    assert.equal(lock.fields.phase.stringValue, 'retired')
  } finally {
    await rm(work, { recursive: true, force: true })
  }
})
