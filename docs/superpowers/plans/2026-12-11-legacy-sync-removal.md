# Legacy Sync Removal Implementation Plan

> Historical evidence only. This predates the current strict primary checkout authority and is not an active rollout or stock-write guide. See [ADR 0012](../../adr/0012-primary-checkout-authority.md).

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Delete every v1 "legacy" sync surface — catalog wire, catalog outbox/mutations, selling-price sync, cutover export, legacy Firestore paths and rules — so automatic v2 live sync is the only protocol in the app, backend and tooling.

**Architecture:** v2 already writes a live intent in the same Room transaction as the legacy mutation (`Shop.writeCatalog` calls `queueLiveProductEdit` *and* `insertCatalogMutation`), so removal is four moves: turn on the v2 outbound drain in the production session, delete the legacy write branch, delete the v1 reader/writer/apply stack and its six Room tables via one additive schema-24 migration, then delete the legacy Firestore rules block, cutover tooling, tests, strings and docs. A shrinking allowlist test makes every delete commit verifiable and prevents reintroduction.

**Tech Stack:** Kotlin 2.x / Compose / Room (schema 24) / Hilt / WorkManager; Firebase Auth + Firestore; Cloud Functions Node 22; `node --test`; Gradle.

**Spec:** `docs/adr/0009-automatic-live-sync.md` (decision), `docs/sync/live-protocol.md` §"Legacy `catalog`, `roomCatalogGenerations` and `roomCatalogEdits`…" + the table at §5, `docs/sync/deployment-record-2026-12-11.md` ("Activation still blocked", "Activating flips `legacyWriters → blocked`").

## Global Constraints

- **Phase A (Tasks 1–3) may merge and ship any time.** Phase B (Tasks 4–10) must NOT be installed on a shop device until `shops/bikepart-shop/sync/live` reads `state: active`, `schemaVersion: 2`, `minimumClientProtocol: 2`, and the v2 build is running on every shop phone. Merging the branch is not shipping it.
- Never delete or migrate: `stockBalances`, `stockOperations`, `sales`, `sale_lines`, `stockCheckoutAttempts`, `offline_allocations`, `offline_sale_queue`, `product_photo_sync`, `live_sync_outbox`, `live_record_versions`, `live_sync_inbox`, `live_sync_checkpoint`, `live_sync_clock`, `live_sync_error`, `live_sync_enrollment`. Stock, receipts and v2 state are not legacy.
- No dual-write after Task 2. No new `if (legacy)` switch, feature flag or compatibility shim may be introduced to make this easier.
- Room migrations stay additive-forward only. Do not add `fallbackToDestructiveMigration`. Every migration must be replayable from schema 1–23 fixture databases.
- The working tree has ~138 uncommitted entries from I7/K1–K5. Commit or branch from them before Task 1; do not stash-and-drop.
- Build/verify commands (from repo root):
  - `./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug --console=plain`
  - `./gradlew :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=<Class>#<method>"` with `catalogAuthPort`/`catalogFirestorePort` (or `liveAuthPort`/`liveFirestorePort`) as the test requires.
  - `npm --prefix functions run test:unit`, `node --test tools/firestore/live-sync-migrate.test.mjs`
  - `npx --yes firebase-tools emulators:exec --only firestore --project demo-bikepart-permissions 'node --test tools/firestore/permissions.test.mjs'`

## Review Focus

1. **A shop phone still on the pre-v2 build** when the marker goes active loses catalog and photo writes with nothing to replace them → production outage. Gate: Task 0.
2. **A stock operation submitted before the v2 baseline exists** creates an orphan balance or a rejected receipt with no retry → Task 3 pins both the enrolled and not-enrolled outcomes.
3. **An edit made between Task 1 and Task 2** that lands in `catalog_mutations` only, then gets deleted with the table → silently unsynced work. Task 2 asserts the legacy row is never created.
4. **A schema-23 backup restored after the tables are gone** whose validation still reads `catalog_stock_confirmations` → restore crashes or silently drops the backup. Task 7 pins: 23 accepted and migrated, 24 accepted as-is, neither reads a dropped table.
5. **An aged device database that never had a legacy table** (fresh install at 24, or one restored from 21) hitting `DROP TABLE`/`SELECT` on a missing table → crash on open. Task 6 pins `IF EXISTS` plus a no-reference assertion.

---

### Task 0: Precondition gate (verification only, no code)

**Files:** none. Record the evidence in `docs/sync/legacy-removal-gate.md` (create).

**Interfaces:**
- Consumes: nothing.
- Produces: a go/no-go decision consumed by Tasks 4–10. If any check fails, stop after Task 3.

- [ ] **Step 1: Read the marker (Console, not CLI — `firebase firestore:get` does not exist and `gcloud` is not installed on this host)**

Open the Firebase Console → Firestore Database → `shops/bikepart-shop/sync/live`.
Expected to proceed: `state: active`, `schemaVersion: 2`, `minimumClientProtocol: 2`.
Expected today: the document does not exist → **Phase B is blocked; record it and stop after Task 3.**
For a scripted read instead, use the existing read-only path `tools/firestore/live-sync-migrate.mjs --dry-run` with `BIKEPART_CUTOVER_TOKEN` (see `tools/firestore/README.md` §"Read-only v2 migration inventory"); it prints the `liveDocument` fields and writes nothing.

- [ ] **Step 2: Confirm no unsettled legacy intent remains**

Console → Firestore → `shops/bikepart-shop/roomCatalogEdits` (and each document's `records` / `receipts` subcollections).
Expected to proceed: no document, or every document has a matching settled receipt and no pending `records` entry.

- [ ] **Step 3: Confirm every shop device runs a v2 build**

```bash
adb devices
adb -s <shop-serial> shell dumpsys package com.nadim.bikepart | grep versionName
```
Expected to proceed: `versionName` is the build containing Tasks 1–3, and the device shows an enrolled `live_sync_enrollment` row (More → Sync status shows no pending legacy catalog changes).

- [ ] **Step 4: Record the decision**

Write `docs/sync/legacy-removal-gate.md` with the three command outputs, the date, the operator name, and one line: `Phase B authorized: yes|no`.

- [ ] **Step 5: Commit the record**

```bash
git add docs/sync/legacy-removal-gate.md
git commit -m "docs(sync): record legacy-removal precondition gate"
```

---

### Task 1: Enable the v2 outbound drain in the production session

**Files:**
- Modify: `app/src/main/java/com/nadim/bikepart/ShopSession.kt:48-63` (interface) and `:65-81` (`DefaultShopSession`)
- Test: `app/src/androidTest/java/com/nadim/bikepart/LiveProductOutboundProductionTest.kt` (create)

**Interfaces:**
- Consumes: `LiveProductOutboxDrain(remoteShop: DocumentReference, auth: FirebaseAuth, pageFetched: suspend () -> Unit = {}, privatePhotoBlobs: … = null)` (`sync/LiveProductOutboxDrain.kt:20`); `SharedShop.shop(): DocumentReference`.
- Produces: `ShopSession.liveProductOutboxRemote(): LiveProductOutboxDrain?` is non-null for the production binding; `OutboxSyncCoordinator` (`:59-90`) then enrolls and drains automatically. Later tasks rely on `DefaultShopSession.liveProductOutboxRemote()` existing.

- [ ] **Step 1: Write the failing test**

```kotlin
@Test fun productEditReachesLiveGenerationNotLegacyCollection() = runBlocking {
    // enrolled v2 shop on the emulator, marker active, one product edit through shop.editProduct
    // then: assert liveGenerations/{epoch}/requests contains one document
    // and:  assert roomCatalogEdits has no new document
}
```

- [ ] **Step 2: Run it to verify it fails**

Run: `./gradlew :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.LiveProductOutboundProductionTest#productEditReachesLiveGenerationNotLegacyCollection" "-Pandroid.testInstrumentationRunnerArguments.liveAuthPort=9099" "-Pandroid.testInstrumentationRunnerArguments.liveFirestorePort=8080"`
Expected: FAIL — zero request documents (the production session returns `null`, so no drain runs).

- [ ] **Step 3: Implement the override in `DefaultShopSession`**

Add next to the existing `liveShopSync()` override:

```kotlin
private val liveOutbox by lazy { LiveProductOutboxDrain(sharedShop.shop(), auth) }
override fun liveProductOutboxRemote(): LiveProductOutboxDrain = liveOutbox
```

Keep the interface default (`null`) so test doubles are unaffected.

- [ ] **Step 4: Run the test to verify it passes**

Same command. Expected: PASS, with exactly one request document and unchanged `roomCatalogEdits`.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/nadim/bikepart/ShopSession.kt app/src/androidTest/java/com/nadim/bikepart/LiveProductOutboundProductionTest.kt
git commit -m "feat(sync): run the v2 product outbox drain in the production session"
```

---

### Task 2: Make `Shop.writeCatalog` v2-only

**Files:**
- Modify: `app/src/main/java/com/nadim/bikepart/shop/Shop.kt:184-200`
- Test: `app/src/androidTest/java/com/nadim/bikepart/CatalogWriteNoLegacyMutationTest.kt` (create)

**Interfaces:**
- Consumes: `ShopDao.queueLiveProductEdit(before, after, actorUid, operation, includePrivateCost = true)` (`shop/LiveSyncWrites.kt:81`).
- Produces: `Shop.writeCatalog(actorUid: String, action: suspend Shop.() -> T): T` keeps its signature and its single-transaction contract, but writes no `catalog_mutations` row. Every existing caller (`editProduct`, `deleteProduct`, `restoreProduct`, `deleteCategory`, `restoreCategory`, `setSellingPrice`, `receiveStock`) is unchanged.

- [ ] **Step 1: Write the failing test**

```kotlin
@Test fun editingAProductQueuesLiveIntentAndNoLegacyMutation() = runBlocking {
    withShop { shop -> /* edit one product through shop.editProduct */ 
        assertEquals(0, shop.catalogMutations().size)
        assertEquals(1, shop.snapshot().let { it.products.count { p -> p.pending } }) // live intent queued
    }
}
```

- [ ] **Step 2: Run it to verify it fails**

Run: `./gradlew :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.CatalogWriteNoLegacyMutationTest"`
Expected: FAIL — `expected:<0> but was:<1>` for `catalogMutations()`.

- [ ] **Step 3: Delete the legacy branch**

In `writeCatalog`, remove the `hasLegacyCheckpoint` read, the early `return`, the `catalogRecordEdits`/`encodeCatalogEdits` call, the `insertCatalogMutation` call and the `deleteLegacyCatalogChangesAfter` call. What remains is: read `before`, run `action`, read `after`, mint `operationId`, `dao.queueLiveProductEdit(before, after, actorUid, operationId)`, return the result.

- [ ] **Step 4: Run the test to verify it passes**

Same command. Expected: PASS. Then run `./gradlew :app:testDebugUnitTest :app:lintDebug --console=plain` and expect no new failures.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/nadim/bikepart/shop/Shop.kt app/src/androidTest/java/com/nadim/bikepart/CatalogWriteNoLegacyMutationTest.kt
git commit -m "refactor(sync): make catalog writes v2-only"
```

---

### Task 3: Replace the legacy readiness gate in the stock drain

**Files:**
- Modify: `app/src/main/java/com/nadim/bikepart/shop/ShopDatabase.kt:167` (replace `observeCatalogReady`), `app/src/main/java/com/nadim/bikepart/shop/Shop.kt:459`, `app/src/main/java/com/nadim/bikepart/sync/StockOutboxDrain.kt:61,75,82,113,119`, `app/src/main/java/com/nadim/bikepart/OutboxSyncCoordinator.kt:107-108`, `app/src/main/java/com/nadim/bikepart/sync/StockSync.kt:202,220`
- Test: `app/src/test/java/com/nadim/bikepart/sync/StockBaselineGateTest.kt` (create)

**Interfaces:**
- Consumes: `live_sync_enrollment` table; `Shop.liveProductEnrollment(actorUid: String)`.
- Produces: `ShopDao.observeLiveBaselineReady(): Flow<Boolean>` and `Shop.observeLiveBaselineReady(): Flow<Boolean>`; `StockOutboxDrain.run(shop, actorUid, datasetId, membership, baselineReady: Boolean, current)` — the fifth parameter is renamed from `catalogReady` with identical semantics ("the catalog baseline for this shop has been received on this device").

- [ ] **Step 1: Write the failing test**

```kotlin
@Test fun stockDrainWaitsWithoutEnrollment() = runBlocking { /* no live_sync_enrollment row */
    assertEquals(false, shop.observeLiveBaselineReady().first())
}
@Test fun stockDrainProceedsOnceEnrolled() = runBlocking { /* one enrollment row */
    assertEquals(true, shop.observeLiveBaselineReady().first())
}
```

- [ ] **Step 2: Run it to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "com.nadim.bikepart.sync.StockBaselineGateTest"`
Expected: FAIL — `observeLiveBaselineReady` unresolved.

- [ ] **Step 3: Implement the gate**

Add to `ShopDao`:
```kotlin
@Query("SELECT COUNT(*) > 0 FROM live_sync_enrollment") fun observeLiveBaselineReady(): kotlinx.coroutines.flow.Flow<Boolean>
```
Add `internal fun Shop.observeLiveBaselineReady() = dao.observeLiveBaselineReady()`. Rename the `catalogReady` parameter in `StockOutboxDrain.run`/`submit` to `baselineReady` and change the three call sites to `shop.observeLiveBaselineReady().first()`. Enrollment is the v2 analogue of "the catalog arrived": a stock operation for an unknown product is still rejected server-side by `missing-existing-product`, so this gate need not wait for a specific revision.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :app:testDebugUnitTest --tests "com.nadim.bikepart.sync.StockBaselineGateTest"` then `./gradlew :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.StockSyncOutboxTest"`.
Expected: PASS both; no `catalogReady` symbol remains (`search_files` for `catalogReady` returns nothing).

- [ ] **Step 5: Commit**

```bash
git add -A app/src/main/java/com/nadim/bikepart app/src/test/java/com/nadim/bikepart/sync/StockBaselineGateTest.kt
git commit -m "refactor(sync): gate stock submissions on v2 enrollment, not the legacy checkpoint"
```

---

### Task 4: Delete the v1 inbound reader, wire and apply stack

**Files:**
- Delete: `app/src/main/java/com/nadim/bikepart/sync/RoomCatalogSync.kt`, `.../sync/RoomCatalogWire.kt`, `.../sync/RoomCatalogEdits.kt`, `.../sync/CatalogConflictReview.kt`, `.../shop/CatalogMutations.kt`, `.../shop/CatalogSyncOutbox.kt`, `.../shop/ConfirmedCatalog.kt`, `.../shop/CatalogCutover.kt`, `.../shop/ApplyCatalogRecords.kt`
- Modify: `ShopSession.kt` (drop `roomCatalogSync()`), `ShopSyncCoordinator.kt` (drop `catalogReceiver`, `observeCatalogOverview`, `resolveCatalogConflict`, `CatalogSyncOverview`), `OutboxSyncCoordinator.kt:62-66,91-105` (drop the `catalog` branch), `OutboxSyncWorker.kt:64`, `ShopViewModel.kt`, `ui/settings/SyncStatusRoute.kt`, `ui/settings/MoreScreen.kt` (drop the catalog rows of the status screen), `ui/products/ProductDetailRoute.kt:38`, `ui/products/ProductDetails.kt:65,103-104` (drop the `sellingPriceStatus` parameter and its two branches), `sync/PrivateProductPhotoSync.kt:220` (delete the legacy `photoSync/{datasetId}` read that decides `legacyWritersBlocked`; use the v2 marker only), `Shop.kt` (`applyConfirmedCatalog`, `validateSyncCatalog`, `lastSuccessfulCatalogSync`, `recordSuccessfulCatalogSync`, `retryCatalogMutations`, `markCatalogMutationConflicts`, `appliedCatalogSequence`, `retireSeededLegacyProductEdits`)
- Test: `app/src/test/java/com/nadim/bikepart/LegacySurfaceAllowlistTest.kt` (create — **JVM unit test**: it reads repo files, which an on-device test cannot; follow `findRepoRoot()` in `LiveTableCoverageTest`)

> `CatalogSyncOutbox.kt` also declares `enum class SellingPriceSyncStatus`, so the detail-screen parameter retires **here**, not in Task 5. Task 5 then removes the sync engine and DAO behind it.

**Interfaces:**
- Consumes: `LiveShopSync` (inbound) and `LiveProductOutboxDrain` (outbound), both already wired in `ShopSyncCoordinator`/`OutboxSyncCoordinator`.
- Produces: `ShopSession` has no `roomCatalogSync()`; `Shop` has no `ConfirmedCatalog`-typed member. Nothing later depends on this task.

- [ ] **Step 1: Write the failing allowlist test**

```kotlin
private val EXPECTED = setOf("sync/RoomCatalogSync.kt", "sync/RoomCatalogWire.kt", ...) // one entry per deleted file
@Test fun legacySourceFilesAreGone() {
    val root = File(repoRoot, "app/src/main/java/com/nadim/bikepart")
    val remaining = root.walk().filter { it.isFile }
        .filter { f -> EXPECTED.any { rel -> f.relativeTo(root).path.replace('\\','/') == rel } }.toSet()
    assertEquals(emptySet<File>(), remaining)
}
```

- [ ] **Step 2: Run it to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "com.nadim.bikepart.LegacySurfaceAllowlistTest"`
Expected: FAIL listing all nine files.

- [ ] **Step 3: Delete the files and the call sites**

Delete the nine files, then remove every now-unresolved reference until `./gradlew :app:compileDebugKotlin` is clean. In `SyncStatusRoute`, keep `sync_status_automatic_help`, photo status, and the offline-checkout controls; delete the `CatalogSyncOverview` parameter and the catalog pending/last-sync lines. In `ShopSyncCoordinator.observe`, delete the `Catalog status` launch and its job (the `Selling price` one is Task 5). Empty the `EXPECTED` set in the test.

- [ ] **Step 4: Run to verify it passes**

Run the Task 4 test command; expect PASS with an empty set. Then `./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug --console=plain` and `./gradlew :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.AutomaticLiveSyncTest"`.
Expected: PASS. Lint reports unused resources — leave them for Task 10.

- [ ] **Step 5: Commit**

```bash
git add -A app/src
git commit -m "refactor(sync): delete the v1 catalog reader, wire and apply stack"
```

---

### Task 5: Delete the legacy selling-price sync and its status UI

**Files:**
- Delete: `app/src/main/java/com/nadim/bikepart/sync/SellingPriceSync.kt`
- Modify: `AppModule.kt:45` (remove the provider), `ShopSyncCoordinator.kt` (`sellingPriceSync`, `_sellingPriceStatuses`, `sellingPriceStatuses`), `Shop.kt:717-760` and `:165-166`, `shop/ShopDatabase.kt` (legacy selling-price queries)
- Test: extend `LegacySurfaceAllowlistTest` with the file

**Interfaces:**
- Consumes: nothing from Task 4.
- Produces: no `SellingPriceSync` engine, Hilt provider or DAO surface remains; `ShopViewModel` exposes no price-sync status. Task 6 drops the two tables behind it.

- [ ] **Step 1: Add the file to the allowlist test (failing)**

```kotlin
private val EXPECTED = setOf("sync/SellingPriceSync.kt")   // the nine Task 4 entries are already gone
```

- [ ] **Step 2: Run it to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "com.nadim.bikepart.LegacySurfaceAllowlistTest"`
Expected: FAIL listing `sync/SellingPriceSync.kt`.

- [ ] **Step 3: Delete the sync engine, provider and DAO**

Delete `SellingPriceSync.kt`, the `AppModule.sellingPriceSync` provider, the `sellingPriceSync` constructor parameter plus `_sellingPriceStatuses`/`sellingPriceStatuses` in `ShopSyncCoordinator.observe` (its `Selling price` launch and `Selling price status` launch too), and the `sellingPriceStatuses`/`confirmedSellingPrices`/`allPendingSellingPrices`/`pendingSellingPrices`/`latestPendingSellingPrice`/`resolveSellingPrice` DAO methods with the `Shop` wrappers at `:165-166` and `:717-760`. The `SellingPriceSyncStatus` enum and its UI branches are already gone from Task 4.

- [ ] **Step 4: Run to verify it passes**

Run the allowlist command (expect PASS with an empty `EXPECTED`), then `./gradlew :app:assembleDebug :app:testDebugUnitTest --console=plain`.
Expected: PASS; `search_files` for `SellingPriceSync` under `app/src/main` returns nothing.

- [ ] **Step 5: Commit**

```bash
git add -A app/src
git commit -m "refactor(sync): delete legacy selling-price sync and its detail-screen status"
```

---

### Task 6: Drop the six legacy Room tables (schema 24)

**Files:**
- Modify: `app/src/main/java/com/nadim/bikepart/shop/ShopDatabase.kt` (`SHOP_SCHEMA_VERSION = 24`, `@Database(entities = …)` minus six rows, delete the six entity classes and their DAO methods), `app/src/main/java/com/nadim/bikepart/shop/Shop.kt:2106-2108` (add `SHOP_SCHEMA_23_24`), `app/src/test/java/com/nadim/bikepart/sync/LiveTableCoverageTest.kt:57-62,100-105,155,159,161`, `docs/sync/table-coverage.md` (six rows + four counts), `docs/sync/live-protocol.md` §5 (six rows)
- Test: `app/src/androidTest/java/com/nadim/bikepart/Schema24LegacyTableDropTest.kt` (create)
- Generated: `app/schemas/com.nadim.bikepart.shop.ShopDatabase/24.json` (auto-exported by KSP; `app/build.gradle.kts:28-29` already exposes `schemas/` as both main and androidTest assets, so no asset copy step)

**Interfaces:**
- Consumes: Task 4/5 having removed every reader/writer of these tables; `HistoricalSchemaFixture.reconstruct(context, sourceName, version, targetName)` for the pre-migration fixture.
- Produces: `SHOP_SCHEMA_VERSION = 24`; `internal val SHOP_SCHEMA_23_24: Migration` in `Shop.kt`. Task 7 and 10 rely on both names.

- [ ] **Step 1: Write the failing test**

```kotlin
private val LEGACY = setOf("catalog_sync_outbox","catalog_confirmed_prices","catalog_receive_checkpoint",
    "catalog_stock_confirmations","catalog_confirmed_aliases","catalog_mutations")

@Test fun migrationFrom23DropsLegacyTablesAndKeepsData() = runBlocking {
    HistoricalSchemaFixture.reconstruct(context, name, version = 23)   // real 23 DDL + rows
    val shop = Shop.open(context, name)                                // triggers 23→24
    val balances = shop.snapshot().balances
    shop.close()

    val db = Shop.openDatabase(context, name)                          // reopen at 24
    val evidence = try { db.dao().liveRecordVersions() } finally { db.close() }
    assertTrue("v2 evidence must survive the drop", evidence.isNotEmpty())

    val tables = SQLiteDatabase.openDatabase(
        context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { raw ->
        raw.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c ->
            buildSet { while (c.moveToNext()) add(c.getString(0)) }
        }
    }
    assertEquals(emptySet<String>(), tables intersect LEGACY)
    assertEquals(seededBalances, balances)                             // stock untouched
}
```

The static half ("the exported schema declares no legacy table") is already covered on the JVM by `LiveTableCoverageTest.everySchemaTableIsClassified`, which Step 3 points at `24.json`.

- [ ] **Step 2: Run it to verify it fails**

Run: `./gradlew :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.Schema24LegacyTableDropTest"`
Expected: FAIL — `24.json` does not exist yet (first test) / the six tables are still present after open (second test).

- [ ] **Step 3: Implement the migration**

Bump `SHOP_SCHEMA_VERSION` to `24`, delete the six `@Entity` classes from the entity list and from the file, and add:

```kotlin
internal val SHOP_SCHEMA_23_24 = object : Migration(23, 24) {
    override fun migrate(db: SupportSQLiteDatabase) {
        listOf("catalog_sync_outbox","catalog_confirmed_prices","catalog_receive_checkpoint",
               "catalog_stock_confirmations","catalog_confirmed_aliases","catalog_mutations")
            .forEach { db.execSQL("DROP TABLE IF EXISTS `$it`") }
    }
}
```

Register it in `addMigrations(...)`. Then update the coverage gate — it hardcodes schema 23 and a table total:
- `LiveTableCoverageTest.kt:100` path `23.json` → `24.json`; `:102` assert `24`; `:105` table count `43` → `37`.
- delete the six `TableCoverage(LOCAL)` rows at `:57-62`; `:155` and `:159` `legacy-immutable` counts `6` → `0`.
- `docs/sync/table-coverage.md`: delete the same six rows and change `Total 43` → `37`, `legacy-immutable 6` → `0` (the test parses this file).
- `docs/sync/live-protocol.md` §5: delete the same six rows for consistency.

- [ ] **Step 4: Run to verify it passes**

`./gradlew :app:connectedDebugAndroidTest "-P...class=com.nadim.bikepart.Schema24LegacyTableDropTest"`, `./gradlew :app:testDebugUnitTest --tests "com.nadim.bikepart.sync.LiveTableCoverageTest"`, and `git diff --check`.
Expected: PASS; `24.json` written with 37 tables; `LiveSyncMigrationTest` (which validates 20→21→22→23 chains) still passes.

- [ ] **Step 5: Commit**

```bash
git add app/src app/schemas docs/sync/table-coverage.md docs/sync/live-protocol.md
git commit -m "feat(db): drop the six legacy sync tables in schema 24"
```

---

### Task 7: Update backup and restore for schema 24

**Files:**
- Modify: `app/src/main/java/com/nadim/bikepart/shop/LocalBackup.kt:39,44`, `app/src/main/java/com/nadim/bikepart/shop/RestoreValidation.kt` (`catalogStockConfirmations()` usage)
- Test: `app/src/androidTest/java/com/nadim/bikepart/LocalBackupTest.kt`, `app/src/androidTest/java/com/nadim/bikepart/RestoreValidationTest.kt` (extend)

**Interfaces:**
- Consumes: `SHOP_SCHEMA_VERSION = 24`; `SHOP_SCHEMA_23_24`.
- Produces: `LocalBackup.deviceTables` without the five device-only legacy names; `LocalBackup.portableTables` without `catalog_stock_confirmations`. Restore validation no longer requires legacy evidence.

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun portableBackupOmitsLegacyTables() { /* build a backup; assert the table list has no
   catalog_* name and still contains live_record_versions */ }
@Test fun restoreAcceptsSchema23PayloadAndMigrates() { /* hand-built 23 payload including
   catalog_mutations → assert RestoreValidation accepts it, applies SHOP_SCHEMA_23_24,
   and the restored shop opens with no legacy table */ }
```

- [ ] **Step 2: Run them to verify they fail**

Run: `./gradlew :app:connectedDebugAndroidTest "-P...class=com.nadim.bikepart.LocalBackupTest"` and the same for `RestoreValidationTest`.
Expected: FAIL on the legacy names still being listed/required.

- [ ] **Step 3: Implement**

Remove `catalog_sync_outbox`, `catalog_confirmed_prices`, `catalog_receive_checkpoint`, `catalog_mutations`, `catalog_confirmed_aliases` from `deviceTables`; remove `catalog_stock_confirmations` from the portable list. Delete the `catalogStockConfirmations()` read in `RestoreValidation` and its validation branch; a backup whose schema version is below 24 is validated against its own schema version and then migrated by `SHOP_SCHEMA_23_24`, never rejected for a missing legacy table.

- [ ] **Step 4: Run to verify they pass**

Same two commands, plus `./gradlew :app:connectedDebugAndroidTest "-P...class=com.nadim.bikepart.RestoreActivationTest"`.
Expected: PASS; a 23 backup restores, migrates to 24 and keeps `sales`/`balances`/`live_record_versions` counts identical.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/nadim/bikepart/shop app/src/androidTest/java/com/nadim/bikepart
git commit -m "feat(backup): carry schema 24 without legacy sync tables"
```

---

### Task 8: Delete the legacy Firestore rules surface

**Files:**
- Modify: `firestore.rules` (delete `match /catalog/{productId}` `:131-140`, `match /roomCatalog/cutover` `:143-145`, `match /roomCatalog/active` `:147-149`, `match /roomCatalogGenerations/…` `:151-153`, `match /roomCatalogEdits/{generation}` `:155-310`, `match /sync/sellingPrices` `:312-314`, `match /priceEdits/{operationId}` `:316-321`, `match /imports/initialCatalog` `:323-337`, `match /photoSync/{datasetId}` `:906-953`; delete helpers `legacyCatalogOpen`, `catalogImportPath`, `priceSyncPath`, `catalogProductPath`, `activeSeed`, `memberCanEdit`, `priorRevision`, `validProduct`, `photoOwner`, and their receipt/record helpers)
- Test: `tools/firestore/permissions.test.mjs` (delete the legacy cases, add denial cases)

**Interfaces:**
- Consumes: Task 4/5 client no longer reads or writes any of these paths.
- Produces: a ruleset where only `shops/{shopId}/sync/live` (get), `liveGenerations/...`, `roomCatalog/active|cutover` and generation pages (get, retained as seed evidence), the stock/sales/checkout paths and `members` remain.

- [ ] **Step 1: Write the failing test**

```javascript
test('legacy catalog write paths are gone', async () => {
  await assertFails(db.doc(`shops/${shop}/roomCatalogEdits/${gen}`).set({revision: 1}));   // no longer a rule
  await assertFails(db.doc(`shops/${shop}/catalog/p1`).set({title:'x'}));
  await assertFails(db.doc(`shops/${shop}/priceEdits/op1`).set({}));
  await assertFails(db.doc(`shops/${shop}/imports/initialCatalog`).set({}));
  await assertFails(db.doc(`shops/${shop}/sync/sellingPrices`).set({}));
});
test('roomCatalog seed evidence stays member-readable', async () => { await assertSucceeds(active).get(`shops/${shop}/roomCatalog/active`)); });
```

- [ ] **Step 2: Run it to verify it fails**

Run: `npx --yes firebase-tools emulators:exec --only firestore --project demo-bikepart-permissions 'node --test tools/firestore/permissions.test.mjs'`
Expected: FAIL — `roomCatalogEdits` still accepts the write.

- [ ] **Step 3: Delete the blocks and compile**

Remove the match blocks and helpers listed above, then `firebase deploy --only firestore:rules --project demo-bikepart-permissions --dry-run` (or `emulators:exec`) to confirm the ruleset compiles. Do not deploy to `bikepart-e0528` in this task.

- [ ] **Step 4: Run to verify it passes**

Same command. Expected: PASS, including the retained read assertions and the unchanged stock/checkout/permission cases. Also `npm --prefix functions run test:unit` → PASS.

- [ ] **Step 5: Commit**

```bash
git add firestore.rules tools/firestore/permissions.test.mjs
git commit -m "feat(rules): delete the legacy catalog and price sync surface"
```

---

### Task 9: Delete the cutover tooling and the legacy-intent migration mode

**Files:**
- Delete: `tools/firestore/catalog-cutover.mjs`, `tools/firestore/catalog-cutover.test.mjs`
- Modify: `tools/firestore/live-sync-migrate.mjs` (remove `legacyIntentPlan`, the `--legacy-intents` mode, the `legacy-intents-settled` activation gate, and `legacyQueues` reporting), `tools/firestore/live-sync-migrate.test.mjs` (remove those cases), `tools/firestore/README.md` (§"Pre-release catalog cutover", §"Read-only v2 legacy-intent plan", and the remaining legacy mentions)

**Interfaces:**
- Consumes: none at runtime; the activation that used these modes is complete (Task 0 gate).
- Produces: `live-sync-migrate.mjs` modes become `--dry-run`, `--seed-plan`, `--activation` only; the activation plan's `preserved.legacyEditGenerations` field disappears.

- [ ] **Step 1: Write the failing test**

```javascript
test('legacy-intents mode is rejected', async () => {
  const r = await run(['--legacy-intents','proj','shop','a.json','b.json']);
  assert.equal(r.code, 2); // usage error, unknown mode
});
test('catalog cutover tool is deleted', () => {
  assert.equal(existsSync('tools/firestore/catalog-cutover.mjs'), false);
});
```

- [ ] **Step 2: Run it to verify it fails**

Run: `node --test tools/firestore/live-sync-migrate.test.mjs`
Expected: FAIL — `--legacy-intents` is still accepted and the cutover tool still exists.

- [ ] **Step 3: Delete the mode and the tool**

Remove the mode dispatch and `legacyIntentPlan` export; keep `inventory`, `seedPlan`, `activationPlan` intact. Delete the two cutover files. Update the README sections to say the legacy generation is read-only seed evidence with no tooling.

- [ ] **Step 4: Run to verify it passes**

Run: `node --test tools/firestore/live-sync-migrate.test.mjs` then `node --test tools/firestore/live-sync.test.mjs`.
Expected: PASS both. Also `grep -r "catalog-cutover" .` returns no hit outside `docs/superpowers/plans/`.

- [ ] **Step 5: Commit**

```bash
git add -A tools/firestore
git commit -m "feat(tools): delete the legacy catalog cutover tooling and migration mode"
```

---

### Task 10: Delete legacy tests, strings, docs — and prove zero references

**Files:**
- Delete: `app/src/androidTest/java/com/nadim/bikepart/CatalogSyncOutboxTest.kt`, `RoomCatalogSyncTest.kt`, `RoomCatalogEmulatorTest.kt`, `SellingPriceSyncTest.kt`, `J8CutoverExportTest.kt`
- Modify: `app/src/androidTest/java/com/nadim/bikepart/HiltShopTest.kt`, `OutboxSyncWorkerTest.kt`, `OutboxPeriodicRecoveryTest.kt`, `PrivateProductPhotoSyncTest.kt`, `StockSyncOutboxTest.kt` (remove legacy fixture setup and assertions only), `app/src/main/res/values/strings.xml` (remove strings that `lintDebug` reports unused), `docs/sync/console-editing.md`, `docs/sync/implementation-status.md`, `docs/sync/live-rollout.md` (drop activation/rollback steps that reference deleted tooling; keep the activation record as history)
- Create: `docs/adr/0010-remove-legacy-sync-protocol.md`
- Test: `app/src/test/java/com/nadim/bikepart/LegacySurfaceAllowlistTest.kt` (final form, same JVM test file)

**Interfaces:**
- Consumes: Tasks 4–9 complete.
- Produces: a permanent guard: `LegacySurfaceAllowlistTest` with an empty allowlist plus symbol/table/rule/tool assertions, so any reintroduction of a legacy symbol fails CI.

- [ ] **Step 1: Write the final guard**

```kotlin
private val FORBIDDEN_SYMBOLS = listOf("RoomCatalogSync","RoomCatalogWire","CatalogMutation","CatalogSyncOutbox",
    "SellingPriceSync","ConfirmedCatalog","CatalogCutover","ApplyCatalogRecords","catalogRecordEdits")
private val FORBIDDEN_TABLES = listOf("catalog_sync_outbox","catalog_confirmed_prices","catalog_receive_checkpoint",
    "catalog_stock_confirmations","catalog_confirmed_aliases","catalog_mutations")

@Test fun noLegacySymbolsInMainSources() { /* walk src/main/java, assert no file text contains any symbol */ }
@Test fun noLegacyTablesInDatabase() { /* read ShopDatabase.kt, assert no forbidden table name */ }
@Test fun noLegacyRulePaths() { /* read ../../firestore.rules, assert no match on /catalog, /roomCatalogEdits,
    /priceEdits, /imports/initialCatalog, /sync/sellingPrices */ }
@Test fun noLegacyTooling() { /* assert catalog-cutover.mjs absent and live-sync-migrate.mjs has no --legacy-intents */ }
@Test fun schemaIs24() { /* SHOP_SCHEMA_VERSION == 24 and 24.json exists */ }
```

- [ ] **Step 2: Run it to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "com.nadim.bikepart.LegacySurfaceAllowlistTest"`
Expected: FAIL on whichever surface Task 4/9 left behind (strings, docs or a straggler reference). Fix the reference or delete the file; do not weaken the assertion.

- [ ] **Step 3: Delete the remaining tests, strings and docs**

Delete the five test files. In the five modified tests, remove only the legacy fixture/drain lines. Delete strings that `lintDebug` flags as unused after Task 4/5. Write `docs/adr/0010-remove-legacy-sync-protocol.md` recording: v1 catalog/price/cutover removed, schema 24, v2 is the only protocol, legacy data stays as read-only Firestore evidence. Add a one-line "superseded by 0010" note at the top of ADR 0009 rather than editing its decision text.

- [ ] **Step 4: Run the full gate and verify green**

```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug :app:assembleDebugAndroidTest --console=plain
./gradlew :app:testDebugUnitTest --tests "com.nadim.bikepart.LegacySurfaceAllowlistTest"
./gradlew :app:connectedDebugAndroidTest "-P...class=com.nadim.bikepart.StockSyncOutboxTest"
./gradlew :app:connectedDebugAndroidTest "-P...class=com.nadim.bikepart.AutomaticLiveSyncTest"
npm --prefix functions run test:unit
node --test tools/firestore/live-sync-migrate.test.mjs
git diff --check
```
Expected: all PASS, lint reports **0 errors**, and `grep -rn "RoomCatalogWire\|SellingPriceSync\|catalog-cutover" app/src tools firestore.rules` returns nothing.

- [ ] **Step 5: Commit**

```bash
git add -A app/src docs
git commit -m "test(sync): prove the legacy protocol is gone; document ADR 0010"
```

---

## Self-Review

- **Spec coverage:** ADR 0009 §Decision 1–5 and the protocol's legacy paragraph are implemented by Tasks 2 (single write path), 4 (no second reader), 6 (no legacy local state), 8 (no legacy server API), 9 (no legacy tooling). The supersession boundary ("legacy stays read-only, never a second writer") is Task 8's retained `roomCatalog/active` read. Rollback guidance is preserved in `docs/sync/live-rollout.md` by Task 10, not deleted.
- **Proportion:** 10 tasks, ~5 files touched per task, no function bodies transcribed except the two-line migration and the DAO query, which the surrounding text does not determine.
- **Type consistency:** `liveProductOutboxRemote()` (Task 1) matches `ShopSession`/`OutboxSyncCoordinator`; `observeLiveBaselineReady()` (Task 3) is used with the same name in `StockSync` and `StockOutboxDrain`; `SHOP_SCHEMA_VERSION`/`SHOP_SCHEMA_23_24` (Task 6) are the names Task 7 and 10 assert on; `LegacySurfaceAllowlistTest` is created in Task 4 and finished in Task 10.
- **Known gap, deliberately not a task:** enabling v2 *stock* routing (`stockBalances` through the v2 commit path) is out of scope — Tasks 3, 6 and 7 keep the existing transactional stock engine untouched, which is what the protocol requires.
