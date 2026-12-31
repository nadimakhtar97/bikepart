import assert from 'node:assert/strict'
import { readFileSync, mkdtempSync, mkdirSync, cpSync, writeFileSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { fileURLToPath, pathToFileURL } from 'node:url'
import { spawnSync } from 'node:child_process'
import test from 'node:test'

const root = fileURLToPath(new URL('../../', import.meta.url))
const registryPath = 'contracts/iam/permission-registry.json'
const generatorPath = 'tools/iam/generate-permission-registry.mjs'
const generatedPath = 'contracts/iam/generated'
const capabilityIds = ['editProducts', 'receiveStock', 'correctStock', 'checkout', 'readSales']
const roles = ['admin', 'owner', 'staff', 'pendingApproval']
const expectedLabels = ['shop_grant_edit_products', 'shop_grant_receive_stock', 'shop_grant_correct_stock', 'shop_grant_checkout', 'shop_grant_read_sales']
const read = path => readFileSync(resolve(root, path), 'utf8')
const getRegistry = () => JSON.parse(read(registryPath))
const getGenerator = () => import(pathToFileURL(resolve(root, generatorPath)))
const getCandidate = () => import(pathToFileURL(resolve(root, generatedPath, 'permission-registry.mjs')))

test('registry retains current wire IDs, role defaults and Android label references', () => {
  const registry = getRegistry()
  assert.equal(registry.schemaVersion, 1)
  assert.deepEqual(registry.permissions.map(p => p.id), capabilityIds)
  assert.deepEqual(registry.roles.map(r => r.id), roles)
  assert.deepEqual(registry.roles.map(r => r.defaultPermissions), [capabilityIds, ['checkout'], [], []])
  assert.deepEqual(registry.permissions.map(p => p.androidLabel), expectedLabels)
  assert.ok(registry.permissions.every(p => p.requestable && p.grantedBy.length === 1 && p.grantedBy[0] === 'admin'))
  const strings = read('app/src/main/res/values/strings.xml')
  for (const label of expectedLabels) assert.ok(strings.includes('<string name="' + label + '">'), 'existing label: ' + label)
})

test('generated JS candidate preserves every valid existing role/grant combination', async () => {
  const { allowsPermission, isKnownPermission } = await getCandidate()
  for (const active of [true, false]) for (const role of roles) for (let mask = 0; mask < 32; mask++) {
    const permissions = capabilityIds.filter((_, index) => mask & (1 << index))
    for (const permission of capabilityIds) {
      const expected = active && role !== 'pendingApproval' &&
        (role === 'admin' || role === 'owner' && permission === 'checkout' || permissions.includes(permission))
      assert.equal(allowsPermission({ active, role, permissions }, permission), expected,
        active + '/' + role + '/' + mask + '/' + permission)
      assert.equal(isKnownPermission(permission), true)
    }
  }
})

test('candidate fails closed on unknown capability and malformed membership including an Admin', async () => {
  const { allowsPermission, isKnownPermission } = await getCandidate()
  const admin = { active: true, role: 'admin', permissions: [] }
  for (const permission of ['futurePermission', 'toString', 'constructor', '', null]) {
    assert.equal(isKnownPermission(permission), false)
    assert.equal(allowsPermission(admin, permission), false)
  }
  for (const member of [undefined, null, { ...admin, role: 'superadmin' }, { ...admin, active: 'true' },
    { ...admin, active: false }, { ...admin, permissions: 'checkout' }, { ...admin, permissions: ['futurePermission'] },
    { ...admin, permissions: ['editProducts', 'editProducts'] }, { ...admin, permissions: Array(1) }]) {
    assert.equal(allowsPermission(member, 'checkout'), false)
  }
  assert.equal(allowsPermission({ active: true, role: 'pendingApproval', permissions: ['checkout'] }, 'checkout'), false)
})

test('registry validation rejects duplicates, unknown IDs/references, unsupported role logic and unsafe source names', async () => {
  const { validateRegistry } = await getGenerator()
  const invalidEdits = [
    r => { r.schemaVersion = 2 },
    r => { r.extra = true },
    r => { r.roles.push(structuredClone(r.roles[0])) },
    r => { r.permissions.push(structuredClone(r.permissions[0])) },
    r => { r.permissions[0].id = "x'); allow write: if true; //"},
    r => { r.permissions[0].androidLabel = 'foo.bar' },
    r => { r.permissions[0].kotlinName = 'class' },
    r => { r.permissions[0].category = 'unknown' },
    r => { r.permissions[0].grantedBy = ['owner'] },
    r => { r.permissions[0].requestable = 'true' },
    r => { r.roles[1].defaultPermissions = ['unknown'] },
    r => { r.roles[0].defaultPermissions = ['checkout'] },
    r => { r.roles[3].defaultPermissions = ['checkout'] },
    r => { r.roles[2].acceptsExplicitGrants = false },
    r => { r.permissions[1].kotlinName = r.permissions[0].kotlinName },
  ]
  for (const edit of invalidEdits) {
    const registry = getRegistry()
    edit(registry)
    assert.throws(() => validateRegistry(registry), /invalid permission registry/i)
  }
  assert.doesNotThrow(() => validateRegistry(getRegistry()))
})

test('regeneration is byte deterministic and matches all three checked-in inactive candidate files', async () => {
  const { renderRegistry } = await getGenerator()
  const registry = getRegistry()
  const first = renderRegistry(registry)
  assert.deepEqual([...first.keys()].sort(), ['PermissionRegistry.kt', 'permission-registry.mjs', 'permission-registry.rules'].sort())
  assert.deepEqual(renderRegistry(JSON.parse(JSON.stringify(registry))), first)
  for (const [name, content] of first) assert.equal(read(generatedPath + '/' + name), content)
})

test('CLI check refuses stale or missing candidates without rewriting, generation restores exact bytes', t => {
  const temp = mkdtempSync(join(tmpdir(), 'bikepart-iam-'))
  t.after(() => rmSync(temp, { recursive: true, force: true }))
  mkdirSync(join(temp, 'tools/iam'), { recursive: true })
  mkdirSync(join(temp, 'contracts/iam'), { recursive: true })
  cpSync(resolve(root, generatorPath), join(temp, generatorPath))
  cpSync(resolve(root, registryPath), join(temp, registryPath))
  const ruleFile = join(temp, 'firestore.rules')
  const ruleTemplate = "rules_version = '2';\nservice cloud.firestore {\n  match /databases/{database}/documents {\n    // before: unrelated rules stay untouched\n    // BEGIN GENERATED IAM PERMISSION REGISTRY\n    // END GENERATED IAM PERMISSION REGISTRY\n    // after: unrelated rules stay untouched\n  }\n}\n"
  writeFileSync(ruleFile, ruleTemplate)
  const run = (...args) => spawnSync(process.execPath, [join(temp, generatorPath), ...args], { encoding: 'utf8', cwd: temp })
  assert.notEqual(run('--check').status, 0)
  assert.equal(run().status, 0)
  assert.equal(run('--check').status, 0)
  const file = join(temp, generatedPath, 'permission-registry.mjs')
  const original = readFileSync(file, 'utf8')
  writeFileSync(file, 'stale candidate\n')
  assert.notEqual(run('--check').status, 0)
  assert.equal(readFileSync(file, 'utf8'), 'stale candidate\n')
  assert.equal(run().status, 0)
  assert.equal(readFileSync(file, 'utf8'), original)
  assert.equal(run('--check').status, 0)
  const runtime = join(temp, 'functions/src/permission-registry.mjs')
  assert.equal(readFileSync(runtime, 'utf8'), original)
  writeFileSync(runtime, 'stale runtime copy\n')
  assert.notEqual(run('--check').status, 0)
  assert.equal(readFileSync(runtime, 'utf8'), 'stale runtime copy\n')
  assert.equal(run().status, 0)
  assert.equal(readFileSync(runtime, 'utf8'), original)
  rmSync(runtime)
  assert.notEqual(run('--check').status, 0)
  assert.equal(run().status, 0)
  assert.equal(run('--check').status, 0)
  const kotlin = join(temp, 'app/src/main/java/com/nadim/bikepart/sync/PermissionRegistry.kt')
  const kotlinOriginal = readFileSync(join(temp, generatedPath, 'PermissionRegistry.kt'), 'utf8')
  assert.equal(readFileSync(kotlin, 'utf8'), kotlinOriginal)
  writeFileSync(kotlin, 'stale Kotlin runtime copy\n')
  assert.notEqual(run('--check').status, 0)
  assert.equal(readFileSync(kotlin, 'utf8'), 'stale Kotlin runtime copy\n')
  assert.equal(run().status, 0)
  assert.equal(readFileSync(kotlin, 'utf8'), kotlinOriginal)
  rmSync(kotlin)
  assert.notEqual(run('--check').status, 0)
  assert.equal(run().status, 0)
  assert.equal(run('--check').status, 0)
  const rulesOriginal = readFileSync(ruleFile, 'utf8')
  assert.ok(rulesOriginal.includes('function iamKnownPermission('))
  assert.ok(rulesOriginal.includes('// before: unrelated rules stay untouched'))
  assert.ok(rulesOriginal.includes('// after: unrelated rules stay untouched'))
  const rulesStale = rulesOriginal.replace('function iamKnownPermission(', 'function staleKnownPermission(')
  writeFileSync(ruleFile, rulesStale)
  assert.notEqual(run('--check').status, 0)
  assert.equal(readFileSync(ruleFile, 'utf8'), rulesStale)
  assert.equal(run().status, 0)
  assert.equal(readFileSync(ruleFile, 'utf8'), rulesOriginal)

  const unrelatedChange = rulesOriginal.replace('before: unrelated', 'before: changed unrelated')
  writeFileSync(ruleFile, unrelatedChange)
  assert.equal(run('--check').status, 0)
  assert.equal(run().status, 0)
  assert.equal(readFileSync(ruleFile, 'utf8'), unrelatedChange)
  for (const invalidMarkers of [
    rulesOriginal.replace('    // END GENERATED IAM PERMISSION REGISTRY\n', ''),
    rulesOriginal.replace('    // BEGIN GENERATED IAM PERMISSION REGISTRY\n',
      '    // BEGIN GENERATED IAM PERMISSION REGISTRY\n    // BEGIN GENERATED IAM PERMISSION REGISTRY\n'),
  ]) {
    writeFileSync(ruleFile, invalidMarkers)
    assert.notEqual(run('--check').status, 0)
    assert.notEqual(run().status, 0)
    assert.equal(readFileSync(ruleFile, 'utf8'), invalidMarkers)
  }
  writeFileSync(ruleFile, rulesOriginal)
  assert.equal(run('--check').status, 0)
  assert.notEqual(run('--unknown').status, 0)
})

test('baseline Kotlin wire enum and active-generated Rules allowlist match the reviewed registry', () => {
  const kotlin = read('app/src/main/java/com/nadim/bikepart/sync/FirebaseShopAccess.kt')
  const oldNames = name => [...kotlin.match(new RegExp('enum class ' + name + '[^{]*\\{([^}]*)\\}'))[1].matchAll(/([A-Z][A-Za-z0-9]*)\("([a-zA-Z]+)"\)/g)]
    .map(match => [match[1], match[2]])
  assert.deepEqual(oldNames('ShopRole'), getRegistry().roles.map(r => [r.kotlinName, r.id]))
  assert.deepEqual(oldNames('ShopPermission'), getRegistry().permissions.map(p => [p.kotlinName, p.id]))
  const rules = read('firestore.rules')
  const allowlist = rules.match(/grants\.hasOnly\(\[([^\]]+)\]\)/)[1]
  assert.deepEqual([...allowlist.matchAll(/'([a-zA-Z]+)'/g)].map(match => match[1]), capabilityIds)
})

test('actual catalog admission still requires public scope or Admin even for an eligible grant', async () => {
  const { canWrite } = await import(pathToFileURL(resolve(root, 'functions/src/validate.mjs')))
  const { allowsPermission } = await getCandidate()
  for (const active of [true, false]) for (const role of roles) for (let mask = 0; mask < 32; mask++) {
    const permissions = capabilityIds.filter((_, index) => mask & (1 << index))
    const member = { active, role, permissions }
    assert.equal(canWrite(member, 'public'), allowsPermission(member, 'editProducts'))
    assert.equal(canWrite(member, 'private'), active && role === 'admin')
  }
})

test('new reviewed capability renders into all candidates but does not imply a Staff grant', async () => {
  const { renderRegistry } = await getGenerator()
  const registry = getRegistry()
  registry.permissions.push({ id: 'applyDiscount', kotlinName: 'ApplyDiscount', category: 'sales',
    androidLabel: 'shop_grant_apply_discount', requestable: false, grantedBy: ['admin'] })
  registry.roles[0].defaultPermissions.push('applyDiscount')
  const outputs = renderRegistry(registry)
  assert.ok([...outputs.values()].every(content => content.includes('applyDiscount')))
  const candidate = await import('data:text/javascript;base64,' + Buffer.from(outputs.get('permission-registry.mjs')).toString('base64'))
  assert.equal(candidate.allowsPermission({ active: true, role: 'staff', permissions: [] }, 'applyDiscount'), false)
  assert.equal(candidate.allowsPermission({ active: true, role: 'owner', permissions: [] }, 'applyDiscount'), false)
  assert.equal(candidate.allowsPermission({ active: true, role: 'admin', permissions: [] }, 'applyDiscount'), true)
  assert.equal(candidate.allowsPermission({ active: true, role: 'staff', permissions: ['applyDiscount'] }, 'applyDiscount'), true)
})

test('Kotlin runtime adapter is generated byte-for-byte from the registry', () => {
  assert.equal(read('app/src/main/java/com/nadim/bikepart/sync/PermissionRegistry.kt'), read(generatedPath + '/PermissionRegistry.kt'))
})

test('Rules runtime contains the exact generated fragment and can preserve unrelated source', async () => {
  const { renderRulesFile } = await getGenerator()
  const source = read('firestore.rules')
  const fragment = read(generatedPath + '/permission-registry.rules')
  assert.equal(renderRulesFile(source, fragment), source)
  const extra = source.replace("rules_version = '2';", "// unrelated comment\nrules_version = '2';")
  assert.equal(renderRulesFile(extra, fragment), extra)
})

test('generated Node requestability and grantor metadata agree with reviewed contract and deny unknown IDs',async()=>{
  const candidate=await getCandidate(),runtime=await import('../../functions/src/permission-registry.mjs')
  for(const api of [candidate,runtime]) {
    for(const permission of getRegistry().permissions) {
      assert.equal(api.isRequestablePermission(permission.id),permission.requestable)
      for(const role of roles) assert.equal(api.mayGrantPermission(role,permission.id),permission.grantedBy.includes(role))
    }
    for(const invalid of [null,'unknown','__proto__',[],42]) {
      assert.equal(api.isRequestablePermission(invalid),false)
      assert.equal(api.mayGrantPermission('admin',invalid),false)
    }
  }
})
