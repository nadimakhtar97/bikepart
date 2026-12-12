// One-shot erasure of legacy sync collections for ONE shop.
// Usage: node tools/firestore/erase-legacy.mjs <projectId> <shopId> --confirm-erase
const [projectId, shopId, ...flags] = process.argv.slice(2);
if (!flags.includes('--confirm-erase')) { console.error('refusing: pass --confirm-erase'); process.exit(2); }
if (projectId !== 'bikepart-e0528') { console.error('refusing: this script is pinned to bikepart-e0528'); process.exit(2); }
if (!shopId) { console.error('refusing: pass a shopId'); process.exit(2); }

// Dynamic imports after the refusal guards so misuse exits 2 even without dependencies installed.
const { initializeApp, applicationDefault } = await import('firebase-admin/app');
const { getFirestore, FieldValue } = await import('firebase-admin/firestore');
initializeApp({ credential: applicationDefault(), projectId });
const db = getFirestore();
const root = db.collection('shops').doc(shopId);

// sync is NOT deleted wholesale: sync/live stays, only sync/sellingPrices goes (below).
const LEGACY_COLLECTIONS = [
  'roomCatalog',            // cutover + active docs; subcollections deleted recursively
  'roomCatalogEdits',       // head + records + receipts
  'roomCatalogGenerations', // pages
  'catalog', 'priceEdits', 'imports',
];

async function deleteSubcollections(ref) {
  for (const sub of await ref.listCollections()) {
    let snap = await sub.limit(100).get();
    while (!snap.empty) {
      const b = db.batch();
      for (const d of snap.docs) { await deleteSubcollections(d.ref); b.delete(d.ref); }
      await b.commit();
      snap = await sub.limit(100).get();
    }
  }
}

async function deleteCollection(collection, batchSize = 100) {
  let total = 0;
  for (;;) {
    const snap = await collection.limit(batchSize).get();
    if (snap.empty) break;
    const batch = db.batch();
    for (const doc of snap.docs) {
      await deleteSubcollections(doc.ref);
      batch.delete(doc.ref);
    }
    await batch.commit();
    total += snap.size;
    console.log(`deleted ${total} from ${collection.id}`);
  }
  return total;
}

try {
  for (const name of LEGACY_COLLECTIONS) {
    await deleteCollection(root.collection(name));
  }

  const sellingPricesRef = root.collection('sync').doc('sellingPrices');
  if ((await sellingPricesRef.get()).exists) {
    await sellingPricesRef.delete();
    console.log('deleted sync/sellingPrices');
  }

  const liveRef = root.collection('sync').doc('live');
  const live = await liveRef.get();
  if (live.exists) {
    await liveRef.update({
      legacyWriters: FieldValue.delete(),
      legacyCollections: FieldValue.delete(),
      convertedDigest: FieldValue.delete(),
    });
    console.log('stripped legacy marker fields');
  }

  for (const name of LEGACY_COLLECTIONS) {
    const snap = await root.collection(name).limit(1).get();
    if (!snap.empty) { console.error(`FAIL: ${name} not empty`); process.exit(1); }
  }
  if ((await sellingPricesRef.get()).exists) {
    console.error('FAIL: sync/sellingPrices not deleted');
    process.exit(1);
  }
  console.log('erasure complete: zero legacy documents');
} catch (error) {
  console.error(error);
  process.exit(1);
}
