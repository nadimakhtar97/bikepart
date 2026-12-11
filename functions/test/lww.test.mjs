import assert from 'node:assert/strict'
import { test } from 'node:test'
import { compareStamp, winner } from '../src/lww.mjs'
const stamp = (time, counter = '0', actorId = 'a', operationId = 'a') => ({editedAtMillis: time, counter, actorId, operationId})
const value = (text, time) => ({ value: text, stamp: stamp(time) })
test('older offline edits cannot replace newer edits; numeric comparison is exact', () => {
  assert.equal(compareStamp(stamp('9'), stamp('10')), -1)
  assert.equal(compareStamp(stamp('9007199254740992'), stamp('9007199254740993')), -1)
})
test('delivery order does not decide winner', () => {
  const a = value('a', '100'), b = value('b', '200')
  assert.deepEqual(winner(a, b), winner(b, a))
})
test('equal times use counter then lexical actor and operation', () => {
  assert.equal(compareStamp(stamp('100', '1'), stamp('100', '0', 'z')), 1)
  assert.equal(compareStamp(stamp('100', '0', 'a'), stamp('100', '0', 'b')), -1)
  assert.equal(compareStamp(stamp('100', '0', 'a', 'a'), stamp('100', '0', 'a', 'b')), -1)
})
test('duplicate delivery is idempotent', () => {
  const a = value('a', '100')
  assert.deepEqual(winner(a, a), a)
})
test('equal stamp with changed payload is rejected', () => {
  assert.throws(() => winner(value('a', '100'), value('b', '100')), /identity-reuse/)
})
test('invalid decimals and outside signed long fail closed', () => {
  for (const n of ['01', '-1', '1.0', '9223372036854775808', 1]) {
    assert.throws(() => compareStamp(stamp(n), stamp('1')))
  }
})
