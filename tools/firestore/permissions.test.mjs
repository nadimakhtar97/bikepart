import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { after, before, test } from 'node:test'
import { assertFails, assertSucceeds, initializeTestEnvironment } from '@firebase/rules-unit-testing'
import { collection, doc, getDoc, getDocs, setDoc, updateDoc } from 'firebase/firestore'

const projectId = 'demo-bikepart-permissions'
const shop = 'shops/test-shop'
let environment

const membership = (role, permissions = [], active = true) => ({ active, role, permissions })
const access = (uid) => environment.authenticatedContext(uid).firestore()
const member = (db, uid) => doc(db, shop, 'members', uid)
const operation = (db, operationId, actorUid, kind) =>
  setDoc(doc(db, shop, 'operations', operationId), { actorUid, deviceId: 'check-phone', kind, payload: {} })

before(async () => {
  assert.ok(process.env.FIRESTORE_EMULATOR_HOST, 'Run against the Firestore emulator')
  const rules = await readFile(new URL('../../firestore.rules', import.meta.url), 'utf8')
  environment = await initializeTestEnvironment({ projectId, firestore: { rules } })
  await environment.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore()
    await Promise.all([
      setDoc(doc(db, shop), {}),
      setDoc(member(db, 'admin'), membership('admin')),
      setDoc(member(db, 'owner'), membership('owner')),
      setDoc(member(db, 'staff'), membership('staff')),
      setDoc(member(db, 'inactive'), membership('staff', ['readSales', 'checkout'], false)),
      setDoc(doc(db, shop, 'catalog', 'part'), {
        title: 'Brake pads', sku: 'PART-1', priceRupees: 100, onHand: 2, locationNames: ['Shelf 1'],
      }),
      setDoc(doc(db, shop, 'privateProducts', 'part'), { buyingPriceRupees: 65 }),
      setDoc(doc(db, shop, 'sales', 'admin-receipt'), { actorUid: 'admin', cashRupees: 100 }),
      setDoc(doc(db, shop, 'sales', 'owner-receipt'), { actorUid: 'owner', cashRupees: 100 }),
    ])
  })
})

after(async () => {
  await environment?.cleanup()
})

test('catalog and sensitive documents enforce the active role and specific read grants', async () => {
  for (const uid of ['admin', 'owner', 'staff']) {
    await assertSucceeds(getDoc(doc(access(uid), shop, 'catalog', 'part')))
  }
  for (const uid of ['inactive', 'non-member']) {
    await assertFails(getDoc(doc(access(uid), shop, 'catalog', 'part')))
    await assertFails(getDoc(doc(access(uid), shop, 'sales', 'admin-receipt')))
  }
  const admin = access('admin')
  const owner = access('owner')
  const staff = access('staff')
  await assertSucceeds(getDoc(doc(admin, shop, 'privateProducts', 'part')))
  await assertFails(getDoc(doc(owner, shop, 'privateProducts', 'part')))
  await assertFails(getDoc(doc(staff, shop, 'privateProducts', 'part')))
  await assertSucceeds(getDoc(doc(owner, shop, 'sales', 'owner-receipt')))
  await assertFails(getDoc(doc(owner, shop, 'sales', 'admin-receipt')))
  await assertFails(getDoc(doc(staff, shop, 'sales', 'admin-receipt')))
  await assertFails(getDocs(collection(staff, shop, 'members')))
  await assertSucceeds(getDocs(collection(admin, shop, 'members')))
})

test('Admin grants and revokes rights while server checks reject stale or impersonated writes', async () => {
  const admin = access('admin')
  const owner = access('owner')
  const staff = access('staff')
  await assertSucceeds(operation(owner, 'owner-checkout', 'owner', 'checkout'))
  await assertFails(operation(owner, 'owner-edit', 'owner', 'editProduct'))
  await assertFails(operation(staff, 'staff-before-grant', 'staff', 'checkout'))
  await assertFails(updateDoc(member(staff, 'staff'), { permissions: ['checkout'] }))
  await assertFails(updateDoc(member(admin, 'admin'), { active: false }))

  await assertSucceeds(updateDoc(member(admin, 'staff'), { permissions: ['checkout', 'readSales'] }))
  await assertSucceeds(operation(staff, 'staff-permitted', 'staff', 'checkout'))
  await assertSucceeds(getDoc(doc(staff, shop, 'sales', 'admin-receipt')))
  await assertFails(operation(staff, 'staff-impersonation', 'admin', 'checkout'))

  await assertSucceeds(updateDoc(member(admin, 'staff'), { permissions: [] }))
  await assertFails(getDoc(doc(staff, shop, 'sales', 'admin-receipt')))
  await assertFails(getDoc(doc(staff, shop, 'operations', 'staff-permitted')))
  await assertFails(operation(staff, 'staff-stale-grant', 'staff', 'checkout'))

  await assertSucceeds(updateDoc(member(admin, 'owner'), { active: false }))
  await assertFails(operation(owner, 'owner-stale-role', 'owner', 'checkout'))
  await assertFails(getDoc(doc(owner, shop, 'sales', 'owner-receipt')))
})
