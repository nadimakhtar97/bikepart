import { randomUUID, createHash } from 'node:crypto'
import { readFileSync } from 'node:fs'
import { createRequire } from 'node:module'
import { isDeepStrictEqual, parseArgs } from 'node:util'

const require = createRequire(new URL('../../functions/package.json', import.meta.url))
const staging = 'bikepart-staging-97'
const demo = 'demo-bikepart-bootstrap'
const env = process.env
let failure = 'target'

function check(ok) {
  if (!ok) throw new Error('refused')
}

// Keep the stable deterministic identity namespace for an empty baseline.
// It is not a migration or a writer for existing stock.
function baselineOperationId(datasetId, kind, identity) {
  const digest = createHash('sha256')
    .update(`bikepart-migration:v1|${datasetId}|${kind}|${identity}`, 'utf8')
    .digest()
  const bytes = Buffer.from(digest.subarray(0, 16))
  bytes[6] = (bytes[6] & 0x0f) | 0x50
  bytes[8] = (bytes[8] & 0x3f) | 0x80
  const hex = bytes.toString('hex')
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20, 32)}`
}

// Canonical sorted JSON for an empty operation set.
function digest(value) {
  return createHash('sha256').update(JSON.stringify(value, (_, item) =>
    item && typeof item === 'object' && !Array.isArray(item)
      ? Object.fromEntries(Object.keys(item).sort().map(key => [key, item[key]])) : item
  )).digest('hex')
}

function baseline(datasetId) {
  const epoch = baselineOperationId(datasetId, 'epoch', datasetId)
  const identity = { datasetId, epoch, revision: 0 }
  const seedDigest = digest({ ...identity, operations: [] })
  const counts = { publicHeads: 0, privateHeads: 0, stockBalances: 0, stockHistory: 0, sales: 0, carts: 0 }
  const parityDigest = digest({
    ...identity, inventoryMismatches: [], bindingDecision: 'bindable', seedDigest,
    stage: { ...counts, carts: { records: 0, heads: 0, originsMissing: 0 } },
    preservedSalesIds: [], preservedStockIds: [],
  })
  return {
    schemaVersion: 2, minimumClientProtocol: 2, state: 'active', datasetId, epoch,
    activationId: baselineOperationId(datasetId, 'activation', epoch), seedDigest, parityDigest, counts,
  }
}

function options() {
  const { values, tokens } = parseArgs({ tokens: true, options: {
    project: { type: 'string' }, database: { type: 'string' }, apply: { type: 'boolean' },
  } })
  check(tokens.length === Object.keys(values).length)
  const projectId = values.project
  check([demo, staging].includes(projectId) && values.database === '(default)')
  for (const key of ['GOOGLE_CLOUD_PROJECT', 'GCLOUD_PROJECT', 'GCP_PROJECT']) {
    check(!env[key] || env[key] === projectId)
  }
  if (env.FIREBASE_CONFIG) check(JSON.parse(env.FIREBASE_CONFIG).projectId === projectId)
  check(!env.FIRESTORE_HOST && !env.FIREBASE_AUTH_HOST && !env.GOOGLE_CLOUD_UNIVERSE_DOMAIN)
  const local = projectId === demo
  check(env.FIRESTORE_EMULATOR_HOST === (local ? '127.0.0.1:8080' : undefined))
  check(env.FIREBASE_AUTH_EMULATOR_HOST === (local ? '127.0.0.1:9099' : undefined))
  failure = 'credential'
  const { cert, initializeApp } = require('firebase-admin/app')
  let credential
  if (local) {
    check(!env.GOOGLE_APPLICATION_CREDENTIALS)
    // Local emulator endpoints were validated above. The Firestore Admin
    // wrapper requires ADC/certificate types; explicitly disable GCE metadata
    // detection here so no hosted credential discovery is attempted.
    env.METADATA_SERVER_DETECTION = 'none'
    credential = require('firebase-admin/app').applicationDefault()
  } else {
    const key = JSON.parse(readFileSync(env.GOOGLE_APPLICATION_CREDENTIALS, 'utf8'))
    check(key.type === 'service_account' && key.project_id === staging &&
      /^[a-z0-9-]+@bikepart-staging-97\.iam\.gserviceaccount\.com$/.test(key.client_email) &&
      key.token_uri === 'https://oauth2.googleapis.com/token' &&
      (!key.universe_domain || key.universe_domain === 'googleapis.com'))
    credential = cert({ projectId, clientEmail: key.client_email, privateKey: key.private_key })
  }
  return { app: initializeApp({ projectId, credential }), apply: values.apply }
}

async function run() {
  const { app, apply } = options()
  failure = 'identity'
  const email = env.BIKEPART_TEST_ADMIN
  check(email && email === email.trim())
  const user = await require('firebase-admin/auth').getAuth(app).getUserByEmail(email)
  check(!user.disabled && user.emailVerified && user.email.toLowerCase() === email.toLowerCase() &&
    user.providerData.some(p => p.providerId === 'google.com' && p.email?.toLowerCase() === email.toLowerCase()) &&
    /^[a-zA-Z0-9_-]+$/.test(user.uid))

  failure = 'inventory'
  const db = require('firebase-admin/firestore').getFirestore(app)
  const shop = db.doc('shops/bikepart-shop')
  const member = shop.collection('members').doc(user.uid)
  const live = shop.collection('sync').doc('live')
  const admin = { active: true, role: 'admin', permissions: [] }
  // Collection discovery includes orphaned subcollections. IAM writers must be
  // quiescent during this check. Transaction reads fence competing bootstraps.
  const collections = await shop.listCollections()
  const fresh = collections.length === 0
  if (!fresh) {
    check(isDeepStrictEqual(collections.map(c => c.id).sort(), ['members', 'sync']))
    for (const ref of [member, live]) {
      const docs = await ref.parent.listDocuments()
      check(docs.length === 1 && docs[0].path === ref.path && !(await ref.listCollections()).length)
    }
  }
  failure = 'transaction'
  const result = await db.runTransaction(async tx => {
    const [root, account, marker] = await tx.getAll(shop, member, live)
    // Pending signup is possible before activation. Include the membership
    // query in the transaction so an intervening signup cannot be adopted.
    const members = await tx.get(member.parent.limit(2))
    if (fresh ? !members.empty : members.size !== 1 || members.docs[0].id !== user.uid) return null
    const datasetId = fresh ? randomUUID() : root.get('datasetId')
    if (typeof datasetId !== 'string' || !/^[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$/.test(datasetId)) return null
    const receipt = { stagingBootstrap: 1, datasetId, adminDigest: digest([datasetId, user.uid]) }
    const active = baseline(datasetId)
    if (!fresh) {
      if (!isDeepStrictEqual(root.data(), receipt) || !isDeepStrictEqual(account.data(), admin) ||
        !isDeepStrictEqual(marker.data(), active)) return null
      return 'unchanged'
    }
    if (root.exists || account.exists || marker.exists) return null
    if (!apply) return 'dry_run'
    tx.create(shop, receipt)
    tx.create(member, admin)
    tx.create(live, active)
    return 'created'
  })
  check(result)
  return result
}

try {
  console.log('step=bootstrap outcome=' + await run())
  process.exit(0)
} catch {
  console.error('step=bootstrap outcome=refused reason=' + failure)
  process.exit(1)
}
