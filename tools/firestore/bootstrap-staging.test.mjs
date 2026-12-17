import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { test } from 'node:test'
import { randomUUID } from 'node:crypto'

const project = 'demo-bikepart-bootstrap'
const target = ['--project', project, '--database', '(default)']
const hosts = { FIREBASE_AUTH_EMULATOR_HOST: '127.0.0.1:9099', FIRESTORE_EMULATOR_HOST: '127.0.0.1:8080' }
const documents = 'http://127.0.0.1:8080/v1/projects/' + project + '/databases/(default)/documents'
const shop = documents + '/shops/bikepart-shop'
const email = () => randomUUID() + '@example.test'

function cli(admin, expected, args = [...target, '--apply'], overrides = {}) {
  const result = spawnSync(process.execPath, ['tools/firestore/bootstrap-staging.mjs', ...args], {
    env: { ...process.env, ...hosts, BIKEPART_TEST_ADMIN: admin, ...overrides },
    encoding: 'utf8', timeout: 30000,
  })
  const output = (result.stdout + result.stderr).trim()
  assert.ok(!output.includes(admin))
  assert.equal(output, 'step=bootstrap outcome=' + expected)
  assert.equal(result.status, expected.startsWith('refused') ? 1 : 0)
}

async function account(address) {
  const response = await fetch('http://127.0.0.1:9099/identitytoolkit.googleapis.com/v1/accounts:signInWithIdp?key=demo', {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({
      requestUri: 'http://localhost', returnSecureToken: true,
      postBody: new URLSearchParams({ providerId: 'google.com',
        id_token: JSON.stringify({ sub: randomUUID(), email: address, email_verified: true }) }).toString(),
    }),
  })
  assert.equal(response.status, 200)
  return response.json()
}

function request(path, token = 'owner', method = 'GET', fields) {
  return fetch(shop + path, { method, headers: { Authorization: 'Bearer ' + token, 'Content-Type': 'application/json' },
    body: fields && JSON.stringify({ fields }) })
}

test('target must be explicit and both endpoints must be isolated', () => {
  for (const args of [[], ['--project', project], ['--project', 'other', '--database', '(default)'],
    [...target, '--project', project], ['--project', project, '--database', 'other']]) {
    cli(email(), 'refused reason=target', args)
  }
  cli(email(), 'refused reason=target', target, { FIRESTORE_EMULATOR_HOST: 'example.invalid:8080' })
  cli(email(), 'refused reason=target', target, { FIREBASE_AUTH_EMULATOR_HOST: undefined })
  cli(email(), 'refused reason=credential', target, { GOOGLE_APPLICATION_CREDENTIALS: 'unexpected' })
})

test('only an intact first commit can be replayed', async () => {
  for (const [key, value] of Object.entries(hosts)) assert.equal(process.env[key], value)
  assert.equal(process.env.GCLOUD_PROJECT, project)
  const admin = email(), other = email()
  const user = await account(admin)
  const stranger = await account(other)
  cli(email(), 'refused reason=identity')
  cli(admin, 'dry_run', target)
  const member = '/members/' + user.localId
  for (const path of ['', member, '/sync/live']) assert.equal((await request(path)).status, 404)

  // An orphaned descendant, even without the parent shop, blocks initialization.
  const orphan = '/liveGenerations/orphan/head/public'
  assert.ok((await request(orphan, 'owner', 'PATCH', { revision: { integerValue: '1' } })).ok)
  cli(admin, 'refused reason=inventory')
  assert.equal((await request('/sync/live')).status, 404)
  assert.ok((await request(orphan, 'owner', 'DELETE')).ok)

  assert.ok((await request('/sync/live', 'owner', 'PATCH', { state: { stringValue: 'blocked' } })).ok)
  cli(admin, 'refused reason=inventory')
  assert.equal((await request(member)).status, 404)
  assert.ok((await request('/sync/live', 'owner', 'DELETE')).ok)
  cli(admin, 'created')
  const read = async path => {
    const response = await request(path, user.idToken)
    assert.equal(response.status, 200)
    return response.json()
  }
  const membership = await read(member)
  assert.equal(membership.fields.role.stringValue, 'admin')
  assert.equal(membership.fields.active.booleanValue, true)
  const marker = await read('/sync/live')
  assert.equal(marker.fields.state.stringValue, 'active')
  assert.equal(marker.fields.datasetId.stringValue, (await read('')).fields.datasetId.stringValue)
  for (const field of ['seedDigest', 'parityDigest']) assert.match(marker.fields[field].stringValue, /^[a-f0-9]{64}$/)
  assert.equal((await request('/sync/live', stranger.idToken)).status, 403)
  cli(admin, 'unchanged')
  cli(other, 'refused reason=inventory')
  assert.ok((await read('/sync/live')).updateTime === marker.updateTime)
  assert.ok((await request('/sync/live', 'owner', 'PATCH', {
    ...marker.fields, state: { stringValue: 'blocked' },
  })).ok)
  cli(admin, 'refused reason=transaction')
  assert.equal((await read('/sync/live')).fields.state.stringValue, 'blocked')
  assert.ok((await request('/sync/live', 'owner', 'DELETE')).ok)
  cli(admin, 'refused reason=inventory')
  assert.equal((await request('/sync/live')).status, 404)
})
