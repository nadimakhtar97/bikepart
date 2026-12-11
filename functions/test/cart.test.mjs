import assert from 'node:assert/strict'
import { test } from 'node:test'
import { randomUUID } from 'node:crypto'
import { db, fixture, productFields } from './helpers.mjs'
import { processRequest } from '../src/process-request.mjs'
import { validateRequest } from '../src/validate.mjs'

const stamp = (time, operationId = randomUUID()) => ({
  editedAtMillis: String(time), counter: '0', actorId: 'admin', operationId,
})

async function seedProduct(base, categoryId) {
  const productId = randomUUID()
  const key = `products-${productId}`
  const fields = productFields(key, categoryId)
  const stamps = Object.fromEntries(Object.keys(fields).map(field => [field, stamp(400)]))
  await base.collection('publicHeads').doc(key).set({
    recordKey: key, fields, stamps, deleted: false, dependencies: [`categories-${categoryId}`],
  })
  return productId
}

function cartFields(cartId, originDeviceId, overrides = {}) {
  return {
    cartId, number: '1', customer: '', lines: [], originDeviceId,
    originLabel: 'Synthetic origin', editVersion: '0', terminal: false, ...overrides,
  }
}

function cartRequest(f, kind, fields, time, groups) {
  const change = {
    audience: 'cart', recordKey: `carts-${fields.cartId}`, fields, dependencies: [],
    ...(groups === undefined ? {} : { groups }),
  }
  return {
    schemaVersion: 2, datasetId: f.datasetId, epoch: f.epoch, operationId: randomUUID(),
    actorUid: 'admin', deviceId: 'phone', kind, editedAtMillis: String(time), counter: '0',
    changes: [change],
  }
}

const line = (productId, quantity, quotedPriceRupees) => ({ productId, quantity, quotedPriceRupees })

test('sameLineGroupLwwAndIndependentHeaderMerge', async () => {
  const f = await fixture()
  const productId = await seedProduct(f.base, f.categoryId)
  const cartId = randomUUID()
  const originDeviceId = randomUUID()
  const head = f.base.collection('cartHeads').doc(`carts-${cartId}`)

  const created = await processRequest(db, f.shopId, cartRequest(f, 'create', cartFields(cartId, originDeviceId), 1000))
  assert.equal(created.status, 'applied')
  assert.equal(created.revisions.cart, 1)

  const header = cartRequest(f, 'edit', cartFields(cartId, originDeviceId, {
    customer: 'Ann', editVersion: '1', lines: [line(productId, '9', '99')],
  }), 1001, ['header'])
  const lineFields = [line(productId, '2', '25')]
  const lines = cartRequest(f, 'edit', cartFields(cartId, originDeviceId, {
    customer: 'Synthetic origin', editVersion: '2', lines: lineFields,
  }), 1002, ['lines'])

  const headerResult = await processRequest(db, f.shopId, header)
  const linesResult = await processRequest(db, f.shopId, lines)
  assert.equal(headerResult.status, 'applied')
  assert.equal(linesResult.status, 'applied')

  const merged = (await head.get()).data()
  assert.equal(merged.fields.customer, 'Ann')
  assert.deepEqual(merged.fields.lines, lineFields)
  assert.equal(Object.hasOwn(merged.fields, 'total'), false)
  assert.equal(Object.hasOwn(merged, 'groups'), false)

  const cartCommits = await f.base.collection('cartCommits').get()
  assert.equal(cartCommits.size, 3)
  assert.equal((await f.base.collection('publicCommits').get()).size, 0)
  assert.equal((await f.base.collection('head').doc('cart').get()).data().revision, 3)

  const loser = [line(productId, '3', '30')]
  const winner = [line(productId, '4', '40')]
  const olderStamp = cartRequest(f, 'edit', cartFields(cartId, originDeviceId, {
    customer: 'Ann', editVersion: '3', lines: loser,
  }), 1003, ['lines'])
  const newerStamp = cartRequest(f, 'edit', cartFields(cartId, originDeviceId, {
    customer: 'Ann', editVersion: '4', lines: winner,
  }), 1004, ['lines'])

  const newerResult = await processRequest(db, f.shopId, newerStamp)
  const olderResult = await processRequest(db, f.shopId, olderStamp)
  assert.equal(newerResult.status, 'applied')
  const afterOutOfOrder = (await head.get()).data()
  assert.deepEqual(afterOutOfOrder.fields.lines, winner)
  assert.ok(olderResult.superseded.some(entry => entry.startsWith(`carts-${cartId}:lines`)))

  const withTotal = cartRequest(f, 'edit', cartFields(cartId, originDeviceId, {
    customer: 'Ann', totalRupees: '100', editVersion: '5', lines: winner,
  }), 1005, ['header'])
  assert.throws(() => validateRequest(withTotal, 2000), /invalid-shape|invalid-key/)
  await assert.rejects(processRequest(db, f.shopId, withTotal), /invalid-shape|invalid-key|unsupported-record/)
})
