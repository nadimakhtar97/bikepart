# Automatic Room-first, bidirectional Firestore sync

## Goal
Make every authorized shop-business change durable in the existing Room database first and synchronize it automatically in both directions, without separate catalog/photo connection screens, while preserving safe stock, checkout, receipt, permission, and restore behavior.

## Approved decisions

The user answered **“Use all recommendations”** to these decisions:

1. Sync all shop business records, **including unfinished carts**; leave device settings, credentials, internal queues, and checkpoints local.
2. Use **last-write-wins for editable data**; retain transactional stock movements and immutable completed receipts.
3. Product deletion means a **synced deletion marker**, not erasing related business history.
4. Keep private Google Drive photo storage; request consent during account setup, then synchronize automatically. Remove the separate “Connect photo sync” action.
5. Order LWW by the **recorded actual edit time**, not the time an offline operation finally uploads. Use deterministic tie-breaking.

These are requirements, not options for the implementer to reinterpret.

## Current context / assumptions

### Workspace and safety

- Workspace: `C:/Users/somyp/AndroidStudioProjects/bikepart`.
- Read-only inspection for this plan found branch `develop` and a clean `git status --short`. Recheck before implementation; do not rely on an earlier conversation's dirty branch snapshot.
- This turn is planning only. No application, schema, rules, infrastructure, package, or configuration files were modified; no build, install, deployment, or emulator provisioning was performed.
- Read `AGENTS.md`, `SETUP.md`, `GLOSSARY.md`, `docs/agents/domain.md`, `docs/ui-guidelines.md`, `app/schemas/README.md`, and ADRs 0005–0008 before editing.
- Implementation is a substantial data-protocol migration, not a cosmetic settings change. Do not deploy rules/functions, activate migration, change billing, or publish an APK against production without separate explicit authorization.
- Normal work belongs on `feature/automatic-live-sync` based on `develop`. Create/switch branches and commit only when authorized; never include unrelated user changes. No push/merge is part of this plan.

### Guidance followed

Primary reference: https://developer.android.com/topic/architecture/data-layer/offline-first

Apply its **lazy writes** strategy: save the business change and durable outgoing intent in one local transaction; synchronize at the earliest opportunity. Room remains the exclusive source read by UI/domain observers. Firestore's SDK cache is a transport cache, not a second UI source of truth.

Additional references:

- https://firebase.google.com/docs/firestore/manage-data/enable-offline — SDK offline caching does not replace the Room outbox or implement recorded-edit-time LWW across two stores.
- https://firebase.google.com/docs/functions/firestore-events — document triggers can capture console creates/updates/deletes; handlers must tolerate duplicate and out-of-order delivery.
- https://firebase.google.com/docs/functions/get-started — Node 22 is supported; deploying Cloud Functions requires the Blaze plan. Local emulation is possible without deploying.

**Deployment prerequisite:** seamless raw-console edits/deletes, durable tombstones while all phones are offline, and trusted normalization require a backend bridge. This plan selects Cloud Functions for Firebase. ADR 0006 currently mentions Spark: this is an explicit infrastructure change. Do not silently upgrade billing. Code/emulator implementation can proceed; production activation is blocked until backend deployment, region, billing, IAM and rollback approval are obtained. A client-only alternative cannot honestly provide all the requested guarantees.

### Existing implementation: read these exact files

| Concern | Existing source / observation |
| --- | --- |
| Room lifecycle and checkout routing | `app/src/main/java/com/nadim/bikepart/ShopRepository.kt`; owns one active Room generation, validated-connectivity checkout routing, restore guards |
| Foreground sync | `app/src/main/java/com/nadim/bikepart/ShopSyncCoordinator.kt`; observes Room mutations and verified membership; catalog, stock and photos have separate paths |
| Background recovery | `app/src/main/java/com/nadim/bikepart/OutboxSyncCoordinator.kt`, `OutboxSyncWorker.kt`; existing mutex, immediate connected work, periodic recovery, actor checks |
| Main write boundary | `app/src/main/java/com/nadim/bikepart/shop/Shop.kt:152-164`; `writeCatalog` currently runs the action **without queuing a catalog mutation when no catalog checkpoint exists** |
| Initial catalog gate | `app/src/main/java/com/nadim/bikepart/sync/RoomCatalogSync.kt:125-165`; outbound/inbound catalog requires a trusted `roomCatalog/active` generation |
| Existing live catalog overlay | `app/src/main/java/com/nadim/bikepart/sync/RoomCatalogEdits.kt`; listens to a revision head, not arbitrary console edits to every record; conflicts require review |
| Wire records / optimistic application | `app/src/main/java/com/nadim/bikepart/sync/RoomCatalogWire.kt`, `app/src/main/java/com/nadim/bikepart/shop/ApplyCatalogRecords.kt`; public-only record graph; pending-record suppression is not timestamp LWW |
| Schema | `app/src/main/java/com/nadim/bikepart/shop/ShopDatabase.kt`; **version 20**, 36 registered entity tables, product foreign keys, unique cart-number index |
| Cart writes | `shop/Shop.kt:1464-1554`, `shop/Carts.kt`; local numbers and local edit versions; no cart sync; unfinished carts reprice and clamp to stock |
| Transactional stock / receipts | `sync/StockSync.kt`, `sync/StagedStockCheckout.kt`, `sync/StockOutboxDrain.kt`, `shop/StockSyncOutbox.kt`; preserve operation IDs, allocation proofs, holds and receipt recovery |
| Photo storage and consent | `sync/PrivateProductPhotoSync.kt`, `sync/DriveProductPhotos.kt`, `ShopSession.kt:94-104`, `ui/backups/PrivatePhotoDriveControls.kt`; Drive auth, private folder and version/conflict state |
| Manual UI | `ui/catalogsync/CatalogPublish.kt`, `LegacyCatalogControls.kt`, `SharedCatalog.kt`, `CatalogSyncRoute.kt`; entry points in `ui/settings/MoreScreen.kt`, `ui/account/GoogleAccountRoute.kt`, `ui/ShopApp.kt`, `ui/Screen.kt` |
| Backup/restore | `shop/LocalBackup.kt`, `shop/RestoreValidation.kt`, `shop/ShopStorage.kt`; explicit table classification and strict portable format validation |
| Permissions | `sync/FirebaseShopAccess.kt`, `firestore.rules`, `tools/firestore/permissions.test.mjs`; public catalog, private cost/photos, customer/receipt and role separation |

Do not describe the existing system as having no automatic sync: it has listeners/outboxes already, but catalog readiness, publication routing, conflict semantics, missing table coverage, and explicit photo consent/connection prevent the requested seamless behavior. No particular live incident was reproduced during planning.

## Architecture / proposed approach

Keep the current repository/Shop/Room boundaries and stock transaction engine, adding a versioned automatic replication protocol for editable records, shared carts and missing history projections. A trusted Firestore bridge normalizes app intents and console CRUD into validated, permission-separated record heads and immutable commit batches; Android listens to committed batches, applies them transactionally to Room, and overlays only genuinely newer pending fields. Foreground listeners provide near-real-time operation, while the existing WorkManager recovery path resumes durable queues and catch-up after process death or loss of connectivity.

## Non-negotiable behavior

- A permitted product create/edit/delete succeeds locally without waiting for Firestore, even before the first remote catalog publication. Business rows and outgoing intent either both commit or both roll back.
- No database/network calls in composables. No network call inside a Room transaction. No per-screen Firestore listeners.
- Stock/SKU/QR/dataset/product/cart/sale/operation identities are not regenerated during synchronization.
- Normal screens update because Room flows change, not because the UI reads a Firestore document.
- “Immediately” means start foreground submission/listening as soon as the local commit/account/network allow it, without a polling/manual-sync interval. It is **not** a zero-latency guarantee, an offline upload guarantee, or a guarantee that Android runs listeners while force-stopped. WorkManager/background service limits still apply.
- LWW applies to mutable descriptive fields and cart draft fields, not to stock balances, immutable receipts, allocation proofs, audit history, permissions or actor identity.
- Do not replace stock movement transactions with `set(onHand = localQuantity)`.
- A console writer with IAM bypasses Firestore Security Rules. Validate console payloads in the backend too. Invalid console writes must produce an Admin-visible error without crashing or corrupting Room.
- Rejections, offline state, consent denial and pending data remain visible through non-blocking status. Removing manual sync controls must not remove offline checkout allocation/reconciliation or genuine permission/integrity error recovery.

## Protocol contract — implement this before screen removal

### 1. Dataset activation and paths

Retain the existing shop and dataset identity. Add a backend-managed document:

`shops/{shopId}/sync/live`

Fields: `schemaVersion: 2`, `datasetId`, `epoch` (stable migration UUID), `state` (`preparing`, `active`, `blocked`), `minimumClientProtocol: 2`.

Under `shops/{shopId}/liveGenerations/{epoch}` use:

| Collection | Purpose / writers |
| --- | --- |
| `requests/{operationId}` | Immutable Android intent body; client can create only for its authenticated actor and allowed operation |
| `results/{operationId}` | Backend acknowledgment: applied, superseded, rejected, waiting-dependency; original actor/Admin can read |
| `publicRecords/{recordKey}` | Console-editable public business records; backend mirrors accepted values here; not read by Android UI |
| `privateRecords/{recordKey}` | Console-editable buying-cost/photo manifest records; Admin-only read/normalization |
| `cartRecords/{cartId}` | Console-editable unfinished cart documents; permitted checkout users only |
| `publicHeads/{recordKey}` | Backend-only accepted payload, per-field edit stamps and deletion state |
| `privateHeads/{recordKey}` | Backend-only private accepted payload and stamps |
| `cartHeads/{cartId}` | Backend-only accepted cart aggregate and terminal completion/discard state |
| `publicCommits/{revision}` | Immutable bounded public change batches, with dependency manifest |
| `privateCommits/{revision}` | Immutable private change batches; no private data in public batches |
| `cartCommits/{revision}` | Immutable permitted cart batches; no customer text in public batches |
| `consoleErrors/{eventId}` | Admin-only validation/dependency/immutable-record rejection, without secrets |
| `head/{audience}` | Last committed monotonically increasing revision for public/private/carts; transactionally updated with the commit |

Continue using the existing `stockBalances`, `stockOperations`, `sales`, checkout attempts/holds, offline designations and review receipts for transactional stock/sales. Do **not** dual-write stock balances through the generic editable-record collections. Extend history listeners to materialize all authorized immutable history rows.

The supported console CRUD surface is the designated editable record collections above. Direct IAM edits to internal commit heads, cursors, proofs, operation receipts or raw financial engine documents are not a supported business-edit API; console IAM operators must treat those as read-only. Security Rules cannot constrain an IAM administrator. Do not promise that arbitrary privileged corruption of internal stock/receipt documents will be automatically reversible. The immutable-data rejection tests below exercise attempts through the designated editable surface, not a fictional Security Rules restriction on the Admin SDK.

Legacy `catalog`, `roomCatalogGenerations` and `roomCatalogEdits` are migration inputs, not an additional active write protocol after activation. Keep their data read-only for rollback/audit during rollout. The console guide must state the supported new editable paths; arbitrary edits to retired legacy copies are not an active sync API.

### 2. Envelope, types and atomicity

Use stable table/aggregate keys, not display names. For compound keys use the SHA-256 of the canonical JSON tuple, following `RoomCatalogWire.aliasId`; do not concatenate unescaped IDs with a delimiter and assume it is reversible.

A request has exactly these top-level fields:

```json
{
  "schemaVersion": 2,
  "datasetId": "00000000-0000-0000-0000-000000000001",
  "epoch": "00000000-0000-0000-0000-000000000002",
  "operationId": "00000000-0000-0000-0000-000000000003",
  "actorUid": "synthetic-admin",
  "deviceId": "synthetic-device",
  "kind": "edit",
  "editedAtMillis": "1796495400000",
  "counter": "0",
  "changes": [
    {
      "audience": "public",
      "recordKey": "products-00000000-0000-0000-0000-000000000004",
      "fields": {"title": "Rear brake pad", "description": "Workshop replacement"},
      "dependencies": ["categories-00000000-0000-0000-0000-000000000005"]
    }
  ]
}
```

`kind` is `create`, `edit`, `delete`, `restore`, or an explicitly named immutable-history command. Do not overload a null payload to mean several operations. Missing fields in a patch mean “unchanged”; an explicit JSON null means “clear a nullable field.” Unknown fields, wrong types, invalid UUIDs, invalid signed-64-bit quantities/money, or mismatched ownership/dataset are rejected.

Encode signed-64-bit business numbers as canonical decimal strings in new backend payloads and parse with Kotlin `toLongOrNull` / Node `BigInt`; never coerce arbitrary money/stock to JavaScript `Number`. Firestore revision counters are separate checked integers. Reject a transaction that cannot fit its validated byte/document budget; do not silently truncate attributes, photo lists, cart lines or checkout size.

An operation can affect several dependent records. Build/stage immutable chunks first if necessary; publish a commit manifest only when every declared chunk exists and validates. Readers apply the complete manifest in one Room transaction and then advance its local cursor. A write to a manifest/head must never precede the data it announces. Use a conservative target of 400 KiB per chunk and 100 small writes per backend transaction; measure rules lookup limits separately. Keep the existing staged-checkout design for larger carts.

### 3. LWW contract and clock limitations

- Use field-level LWW for independent scalar fields. Treat coherent structures as a unit: product category plus its category-dependent attributes; ordered photos; a cart's complete line set/quotes. Fitment/location sets each use one stamp. Do not merge individual photo positions or unrelated halves of a category change.
- Version tuple: `(editedAtMillis, counter, actorId, operationId)` in lexicographic order. Milliseconds/counter compare numerically; identifiers compare lexically. Same tuple plus different payload is operation-ID reuse and is rejected, not randomly resolved.
- Store the stamp at the **local edit commit**, once. Reconnect, retry, worker restart and server acknowledgment must not replace it with “now.”
- Persist last-issued clock state. Advance counter when the observed wall clock is equal/backward; use the last observed server-time offset for new online edits, never rewrite existing intent stamps. Reject/quarantine timestamps more than five minutes in the future relative to server receipt instead of letting a broken clock permanently win.
- Console edits use their Firestore event occurrence timestamp, not function execution time; on creates/updates retain Firestore update-time precision for deterministic event identity. Console deletions must use the event's occurrence time and durable event ID, not the old document's prior edit time. Test delayed delivery explicitly.
- This gives deterministic **recorded-edit-time** LWW. Absolute real-world order cannot be proven for two disconnected devices with bad clocks. Document that limit; do not promise impossible clock accuracy. A clock-error status must retain local work rather than discarding it.
- A newer local field remains visible over an older incoming field. A newer accepted remote field replaces an older local field even when some unrelated intent remains pending. “There is any pending product edit” is not grounds to suppress every incoming product field.
- Delete sets the deletion field with its own stamp. Ordinary edits never implicitly clear that field. Only an explicit, authorized newer `restore` can un-delete an identity. Do not resurrect deleted products when an old offline edit or an old backup reconnects.
- Equal titles are not identity collisions. Keep distinct stable product IDs; do not auto-deduplicate by title/SKU similarity. Structural uniqueness violations (for example normalized lookup names) are validation errors, not LWW merge conflicts.

Complete shared Kotlin primitive for the proposed new file `app/src/main/java/com/nadim/bikepart/sync/LiveEditStamp.kt`:

```kotlin
package com.nadim.bikepart.sync

internal data class LiveEditStamp(
    val editedAtMillis: Long,
    val counter: Long,
    val actorId: String,
    val operationId: String,
) : Comparable<LiveEditStamp> {
    init {
        require(editedAtMillis >= 0 && counter >= 0)
        require(actorId.isNotBlank() && operationId.isNotBlank())
    }

    override fun compareTo(other: LiveEditStamp): Int =
        compareValuesBy(this, other,
            { it.editedAtMillis }, { it.counter }, { it.actorId }, { it.operationId })
}

internal data class LiveStampedValue<T>(val value: T, val stamp: LiveEditStamp)

internal fun <T> liveWinner(
    current: LiveStampedValue<T>?,
    incoming: LiveStampedValue<T>,
): LiveStampedValue<T> {
    if (current == null) return incoming
    val order = incoming.stamp.compareTo(current.stamp)
    require(order != 0 || incoming.value == current.value) { "Operation identity reused with different data" }
    return if (order > 0) incoming else current
}
```

Complete JVM contract test for `app/src/test/java/com/nadim/bikepart/sync/LiveEditStampTest.kt`:

```kotlin
package com.nadim.bikepart.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveEditStampTest {
    private fun value(text: String, time: Long, counter: Long = 0, actor: String = "a", op: String = "a") =
        LiveStampedValue(text, LiveEditStamp(time, counter, actor, op))

    @Test fun olderOfflineEditCannotReplaceNewerConsoleEdit() {
        val remote = value("console", 200, actor = "console")
        assertEquals(remote, liveWinner(remote, value("offline", 100)))
    }

    @Test fun deliveryOrderDoesNotChangeWinner() {
        val a = value("a", 100)
        val b = value("b", 101)
        assertEquals(liveWinner(a, b), liveWinner(b, a))
    }

    @Test fun equalTimeUsesStableTieBreakers() {
        val a = value("a", 100, actor = "a")
        val b = value("b", 100, actor = "b")
        assertEquals(b, liveWinner(a, b))
        assertTrue(LiveEditStamp(100, 1, "a", "a") > LiveEditStamp(100, 0, "z", "z"))
    }

    @Test fun duplicateDeliveryIsIdempotent() {
        val a = value("a", 100)
        assertEquals(a, liveWinner(a, a))
    }

    @Test(expected = IllegalArgumentException::class)
    fun reusedIdentityWithDifferentDataIsRejected() {
        liveWinner(value("a", 100), value("changed", 100))
    }
}
```

Complete matching Node primitive for the proposed `functions/src/lww.mjs`:

```javascript
function decimal(value) {
  if (typeof value !== 'string' || !/^(0|[1-9][0-9]*)$/.test(value)) {
    throw new TypeError('Expected canonical nonnegative decimal string')
  }
  const result = BigInt(value)
  if (result > 9223372036854775807n) throw new RangeError('Outside signed 64-bit range')
  return result
}

export function compareStamp(a, b) {
  for (const key of ['editedAtMillis', 'counter']) {
    const left = decimal(a[key])
    const right = decimal(b[key])
    if (left !== right) return left < right ? -1 : 1
  }
  for (const key of ['actorId', 'operationId']) {
    if (typeof a[key] !== 'string' || !a[key] || typeof b[key] !== 'string' || !b[key]) {
      throw new TypeError('Missing stable identity')
    }
    if (a[key] !== b[key]) return a[key] < b[key] ? -1 : 1
  }
  return 0
}
```

These are **new proposed symbols**, not APIs already present in the repository. Do not count a missing-symbol compilation failure as the behavioral RED. For existing-path regression tests first use the existing Shop/emulator APIs, and observe the actual wrong local/network result before replacing that path.

### 4. Backend state transitions and console CRUD

Implement `functions/src/process-request.mjs`, `functions/src/process-console.mjs`, `functions/src/commit.mjs`, `functions/src/validate.mjs` and export triggers from `functions/src/index.mjs`.

For an app request:

1. Validate envelope and immutable operation identity. Read active protocol marker and **current membership** in the same authoritative decision; SDK cache/old claims are insufficient.
2. If an immutable result already exists for the same request digest, return it. A reused ID with a different digest is rejected.
3. Read affected accepted heads and dependencies; sort by canonical key so retries use a stable read/write set. Read every document needed for the transaction before writing.
4. Compare each changed field/group with its accepted stamp. Keep both unrelated fields and the winning candidate per group. Do not require an Admin decision for ordinary LWW overlaps.
5. Validate the resulting full graph, permissions, immutable IDs, unique constraints and numeric bounds. A missing dependency keeps the request in `waiting-dependency`, not acknowledged/dropped. Retry waiting requests when a dependency commits and during reconciliation. Invalid data yields a terminal rejected result with an actionable code.
6. Atomically publish changed accepted heads, complete commit manifest/head revision, and the result. Even a fully superseded valid request gets an idempotent result so its Room outbox can retire.
7. Mirror accepted editable payloads to the console-facing records with a backend-only mirror token. Mirror the latest accepted head, not a stale handler's proposed payload.

For a console create/update/delete:

1. Use an `onDocumentWritten` trigger on each designated console collection. Preserve the event ID, before/after snapshots, occurrence time and source path before any retry.
2. Ignore a backend mirror **only when both the issued mirror token and the complete business payload match the backend's stored mirror digest**. A console edit retaining an old `_mirror` field but changing `title` is a real edit. A no-op body write is not a new business edit.
3. Convert create/update changed fields to the same internal request processor; derive a deterministic console operation ID from source path plus source update/event identity. Derive its stamp from the source event, not delivery time. A hard delete becomes a tombstone operation using the preserved identity in the before snapshot.
4. Normalize deleted parent records without physically deleting child history. Reject changes to immutable stock/sale history; expose the reason in `consoleErrors` and restore the accepted editable projection, rather than applying unsafe raw values to Room.
5. Apply events at least once and in arbitrary order. The result/head transaction must prevent a late older function invocation from replacing a newer value or cursor.
6. Avoid clobbering an unprocessed newer console edit while mirroring: compare the console document's current content/update identity to the event being processed or the last acknowledged mirror. If it contains an unprocessed user edit, defer the mirror; process that event first. Never blindly overwrite a changed console document with an old mirror.
7. For a missing console document with a live accepted head, treat it as a pending console deletion before accepting an app recreation. Do not temporarily resurrect it by mirroring an older local request ahead of the deletion event. Tombstone heads and deletion events are durable and never inferred from the absence of a filtered query.

Add reconciliation of missed notifications: compare accepted heads/results with request/inbox state. Triggers are notifications, not a guarantee of exactly-once or ordered processing. Never rely on a phone being online to retain a console deletion.

### 5. Complete table coverage (36 current entity tables)

Replicate coherent business aggregates; “every table” does not mean publishing internal SQL rows as an unrestricted Firestore mirror. Every table below must have a testable policy. Add an assertion comparing Room's registered/schema tables against this policy so future tables cannot silently remain unsynced.

| Room table | Sync/application policy |
| --- | --- |
| `categories` | Public editable record; LWW name/position; retained identity on retirement/deletion |
| `products` | Public editable description/price/threshold/lifecycle fields; buying price is a separate private record; never includes authoritative on-hand balance |
| `balances` | Materialized confirmed stock plus pending local movements; existing transactional engine only |
| `opening_stock` | Immutable opening event, with private cost separated; duplicate operation cannot add opening stock twice |
| `shop_state` | Dataset binding comes from activation; revision, appearance and label preferences stay local; never remote-copy a phone's whole state row |
| `category_attributes` | Public editable schema record; category/product ownership references validated |
| `attribute_options` | Public editable option record, retired semantics retained |
| `attribute_values` | Part of product category/attribute group, including historical values; clear/remove is explicit, not an omitted-field accident |
| `motorcycle_makes` | Public editable lookup with normalized-name validation |
| `motorcycle_models` | Public editable lookup with make dependency |
| `storage_locations` | Public editable lookup; preserve retired references |
| `product_fitments` | Product-owned complete fitment set, one group stamp |
| `product_locations` | Product-owned complete location set, one group stamp |
| `product_photos` | Ordered private Drive manifest, one LWW group; blob transfer separate and verified |
| `product_templates` | Public template description/attributes plus private photo manifest, dependencies validated |
| `stock_corrections` | Immutable operation/audit projection; balance effect through stock engine |
| `carts` | Shared mutable cart aggregate, customer header plus line group; immutable origin and terminal state |
| `cart_lines` | Materialized atomically with owning cart; no independent line listener / partial checkout snapshot |
| `cart_sequence` | Origin-phone local numbering high-water mark; derive/import other origins without overwriting this counter |
| `sales` | Immutable permitted receipt projection, stable cart/sale identity |
| `sale_lines` | Immutable receipt snapshot and stock movements; transactionally applied with sale |
| `stock_arrivals` | Immutable movement event; buying-cost portion Admin-only |
| `barcode_aliases` | Shared target assignment with exact code identity, validated target and deterministic assignment order |
| `barcode_assignments` | Immutable assignment history generated from accepted target changes; no duplicate history on retries |
| `offline_allocations` | Local projection of server designation/allocation, filtered to this installation; never upload this SQL table as LWW |
| `offline_sale_queue` | Device-local durable queue; only approved offline-sale protocol uploads its business event |
| `catalog_sync_outbox` | Legacy device queue, explicitly migrated/settled once; no independent v2 writer |
| `catalog_confirmed_prices` | Local legacy projection, retire from active v2 pricing path after cutover |
| `catalog_receive_checkpoint` | Local legacy cursor; retained for migration/rollback, not shared |
| `catalog_confirmed_aliases` | Local projection; migrate accepted alias versions, not raw replication |
| `catalog_stock_confirmations` | Portable reconciliation baseline; produce locally from accepted stock commits, never blindly import another phone's local revision |
| `catalog_mutations` | Legacy intent queue; convert once to v2 operation results/outbox without losing ID/actor or double-submitting |
| `product_photo_sync` | Device-local upload/resume state; preserve uploads; synchronize accepted manifest only |
| `stock_sync_outbox` | Device-local transactional outbox; keep stable IDs and current stock engine |
| `stock_sync_heads` | Device-local version cursor for accepted stock; not a business record |
| `online_checkout_receipts` | Device-local receipt access/ownership evidence; never copy another phone's evidence as authority |

Do not change permissions to make table coverage easy. Public users must not receive customer text, buying costs, private photo identifiers, access tokens, installation secrets, proof documents, or unauthorized receipt history. New records/commits must be audience-separated because Firestore cannot hide selected fields from a readable document.

### 6. Room version 21 and local transactional boundaries

Proposed new files:

- `app/src/main/java/com/nadim/bikepart/shop/LiveSyncState.kt` — entities, DAO-facing types, additive 20→21 migration.
- `app/src/main/java/com/nadim/bikepart/shop/LiveSyncWrites.kt` — local intent encoding/queue helpers, actor/dataset binding and local edit stamps.
- `app/src/main/java/com/nadim/bikepart/shop/ApplyLiveRecords.kt` — validated inbound batch application with an explicit **remote** origin that cannot enqueue outgoing intents.

New tables, exact responsibilities:

| Table | Required columns / identity |
| --- | --- |
| `live_sync_outbox` | PK `operationId`; `datasetId`, `epoch` nullable until binding, `actorUid`, `deviceId`, `kind`, `editedAtMillis`, `counter`, immutable `payloadJson`, `payloadDigest`, `state`, nullable `errorCode`; local-only |
| `live_record_versions` | composite PK `audience,recordKey`; accepted payload/group stamps JSON, tombstone state and accepted revision; portable business version evidence, not credentials |
| `live_sync_inbox` | composite PK `epoch,audience,revision,chunkId`; validated pending payload and manifest reference; local-only, allows dependency staging/restart |
| `live_sync_checkpoints` | composite PK `epoch,audience`; applied complete revision; local-only |
| `live_sync_clock` | PK singleton; installation public writer ID, last-issued milliseconds/counter, last server-time anchor; local-only; no secret stored here |
| `live_sync_errors` | PK error identity; scope/record/operation, safe message code, retry state, observed timestamp; local-only, observable by status UI |

Do not use `REPLACE` to upsert business parents: it can delete referenced rows. Add explicit insert/update/upsert statements with FK-safe application order.

Add `products.deleted` (non-null boolean default false) separate from `archived`. This is necessary because the current archive policy requires zero stock/no unfinished-cart references, whereas approved remote deletion must preserve references and must not erase or fake stock. Deleted products are unavailable for new selection/sale/receiving, but their existing balance, receipt references and history remain. Explicit authorized restoration clears the tombstone with a newer stamp; ordinary descriptive edits do not.

Add `originDeviceId`/`originLabel` to carts, and origin provenance to sales for disambiguation without changing existing IDs or historical cart numbers. Replace the cart-number unique index with `(originDeviceId, number)`; backfill existing carts to the local origin before enabling sharing. `cart_sequence` remains this origin's local allocator. Different phones can both have Cart 1; display a human-readable origin suffix where disambiguation is needed, never a raw device secret. A backend-assigned default label such as “Phone 2” is acceptable; do not add a mandatory manual setup step.

Local operations must follow this order inside the existing `activeTransaction`:

1. Validate permissions/current generation and domain input.
2. Apply the business change with existing validation.
3. Detect the changed fields/groups (not a complete database snapshot upload).
4. Allocate and persist an edit stamp and immutable operation ID/body; insert the outgoing intent.
5. Advance `shop_state.revision` once if visible state changed.
6. Return only after the transaction commits. Notify/enqueue recovery **after** commit.

Cover all mutations, including lookup creation/rename/retirement, product custom fields/options, template changes, barcode reassignment, product price edits from receiving, cart auto-repricing and stock-reduction effects. No queue gate on `catalogCheckpoint != null` is allowed in v2. Data created while signed out stays local and unbound; do not upload it under the next arbitrary user. Bind it only during the approved shop/account enrollment, with retained timestamps and explicit ownership evidence.

Inbound batches:

1. Check actor/dataset/epoch/storage generation and audience access again.
2. Load/stage the complete commit and dependencies; preserve a missing parent as pending inbox work, not a crash/drop/false acknowledgment.
3. Insert/update parents, then children/join sets, then apply tombstones. Coherent group swaps must never expose a missing foreign key to `ShopSnapshot`/search.
4. Merge accepted fields against newer pending fields; superseded intents are retired only with a matching result/digest. Do not clear a later local edit when an earlier operation is acknowledged.
5. Apply stock/receipt confirmations through their existing entry points, not by catalog quantity replacement.
6. Reprice/clamp unfinished cart projections consistently without creating echo intents for remote application. Derived clamp/price changes must not acquire a fake fresh user edit timestamp.
7. Commit rows, visible revision and checkpoint atomically. All Room-backed screens then update through existing flows; no UI refresh button required.

### 7. Shared carts and checkout ownership

Sharing carts introduces a new duplicate-sale risk that LWW cannot solve. Use these conservative rules for this feature:

- All checkout-authorized phones can see and edit the shared cart draft, with existing stale-draft handling and field/group LWW.
- Preserve the current checkout authority on the cart's **origin installation**. A remote phone sees the origin label and a clear read/edit-only checkout explanation; do not silently allow two phones to take cash for the same cart offline. Cross-phone checkout/ownership transfer is a separate business feature, not implied by replication.
- Keep stable `cartId` as the shared checkout/receipt deduplication key. Server checkout checks shared accepted cart version/line digest and origin authority before holds/commit. A competing edit after checkout is prepared must invalidate/reload the attempt, not sell an unseen cart version.
- Completion/discard is terminal and dominates later draft edits. Receipt commit and shared cart completion marker are atomic at the existing staged-checkout commit. An older offline draft cannot recreate the cart after sale/discard.
- Offline completion still requires the designated phone's allocation proof and allowance. Its pending immutable receipt remains durable, and later remote edits cannot overwrite the completed sale.
- A deleted product in an unfinished cart blocks checkout until the line is explicitly removed/replaced. Preserve the line for staff explanation, not silent deletion. In `Shop.saveCart`, parse a zero/removal before rejecting a deleted/archived product so staff can actually remove that line.

Document these constraints in the UI and ADR. Do not add a new lease/ownership-transfer system in this task. If checkout on a different phone is required, obtain a separate decision before extending the protocol.

### 8. Photos, permissions, lifecycle and background work

- Keep Drive bytes private and keep `drive.file` least privilege. Request Google authorization from the account-setup flow using the existing AuthorizationClient and activity-result launcher; only after Firebase identity and Admin membership are verified.
- Automatically call the existing private-folder setup when authorization returns a usable token, then start/resume photo sync. Silent already-authorized startup must work without opening Account or tapping a connect button.
- Cancel pending auth/results on UID/dataset/storage-generation change. Never persist/log access tokens or upload-session credentials in portable records.
- Consent cancellation must not sign the user out, block product text changes, or discard pending photos. Show “Photo access needed” under account/sync status with an account-setup retry path, not a separate manual synchronization feature or repeated unsolicited consent loops.
- Keep existing Admin-only/private Drive access. Two phones signed in to the same authorized Google account use the existing shared private folder. Different Google accounts do not magically gain access to each other's private Drive folder; show an explicit permission/status limitation and do not grant public links. Cross-account sharing is not approved by “keep Drive.”
- Publish a photo manifest only after all referenced blobs exist and pass digest/size checks. A receiving phone stages downloads and switches the ordered manifest atomically after required bytes validate; retain the previous good photo until then. Product metadata must not wait for photos.
- Apply the same edit-time LWW to ordered photo manifests; retain resumable uploads and avoid duplicate upload on retry. Do not garbage-collect a blob referenced by a winning manifest or portable backup; defer GC rather than guessing.
- `ShopSyncCoordinator` owns one listener group per current `(shop,dataset,epoch,uid,permissions,storage generation)`. Close every subscription in `awaitClose`/cancellation and restart after revocation, reconnect, restore or account change.
- Extend `OutboxSyncCoordinator` and `OutboxSyncScheduler` rather than introducing another independent worker. Reuse the mutex. Schedule after every committed editable/cart/photo-manifest intent, startup, account verification, restore and reconnect. Keep periodic recovery for commit-before-enqueue/process-death/KEEP races.
- Worker paths may silently refresh existing authorization but must never launch consent UI. Retry transient network errors with backoff; pause authorization failures; surface invalid data/revocation rather than retrying forever.
- Foreground is near-real-time; background catch-up is opportunistic. Force-stop and Doze are not bugs that can be fixed by promising continuous listeners.

## Step-by-step implementation tasks

### Working convention for every row below

Each row is one **2–5 minute focused edit or test run**, excluding build/emulator time. Do not implement a whole phase in one task. For a new behavior: add its named regression first, run and observe the expected failing assertion, make only the specified minimal change, rerun to GREEN, then refactor if needed. Missing SDK, missing class, broken fixture or skipped assumption is not RED.

Use these exact command aliases in the implementation shell (definitions are for future execution, not actions performed while planning):

```sh
jvm() { ./gradlew :app:testDebugUnitTest --tests "$1" --console=plain; }
build_tests() { ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest --console=plain; }
# Only on an approved synthetic-data target. Replace the serial when discovery says otherwise.
ui() { adb -s "$ANDROID_SERIAL" shell am instrument -w -r -e class "$1" com.nadim.bikepart.test/com.nadim.bikepart.ShopTestRunner; }
```

For `ui`, build/install current APKs first and parse `OK`/`FAILURES` and actual class/case output; adb can exit zero for failed tests. Do not run UI inspection or another instrumentation process concurrently. For expected GREEN below: the named case must execute with no failure/skip. Do not invent a fixed total before creating/running the final cases.

### Phase A — record policy, prerequisites and first tracer

| Task | Exact file(s) and bite-sized action | Verification / expected result |
| --- | --- | --- |
| A1 | Read `AGENTS.md`, `SETUP.md`; run `git status --short`, `git branch --show-current`, `java -version`, `./gradlew --version`, `adb devices`. Check local prerequisites without printing Firebase/signing config. | Identify real current state; no device install unless approved. Resolve dirty-tree scope before branching. |
| A2 | Add `docs/adr/0009-automatic-live-sync.md` with the approved decisions and contracts above; mark the cart-local/manual-conflict statements in ADRs 0006/0007 as superseded only where changed. | `git diff --check`; no contradictory “carts never sync” or “ordinary overlap requires Admin choice” claim in current policy. |
| A3 | Create `docs/sync/live-protocol.md` containing path/envelope/audience/group/LWW/terminal-cart contracts above and the 36-table policy. | Review every registered table from schema 20 against the policy; no omissions/credentials in public payload examples. |
| A4 | Add `app/src/test/java/com/nadim/bikepart/sync/LiveEditStampTest.kt` using the full code above; add the proposed comparator/value reducer in `sync/LiveEditStamp.kt` through the normal RED/GREEN workflow. | `jvm '*LiveEditStampTest'`; all five named comparisons execute. Add clock-skew/counter overflow cases separately before implementing the clock issuer. |
| A5 | Add `functions/package.json` with the complete manifest below; install/lock dependencies as a future implementation action. | `node --version`; Node 22. `npm --prefix functions install --save-exact firebase-admin firebase-functions`; committed lockfile records actual resolved versions, not guessed versions. |
| A6 | Add `functions/test/lww.test.mjs` for the same five ordering/idempotency cases plus invalid decimal/out-of-range inputs; implement `functions/src/lww.mjs` above. | `node --test functions/test/lww.test.mjs`; numeric strings compare numerically, delivery order does not decide winner. Run the broader package script after C1 adds `validation.test.mjs`. |
| A7 | Add `app/src/androidTest/java/com/nadim/bikepart/AutomaticLiveSyncTest.kt`: create a product through current Shop/ViewModel write path with no catalog checkpoint and assert its durable business intent is queued. Do not manually activate a catalog in the fixture. | Named case `productBeforeFirstPublicationHasDurableIntent`: RED is business row exists but outgoing intent is absent, not a compile/setup error. |

Proposed complete initial `functions/package.json` (install adds exact dependency versions and creates the lockfile):

```json
{
  "name": "bikepart-live-sync",
  "private": true,
  "type": "module",
  "main": "src/index.mjs",
  "engines": {"node": "22"},
  "scripts": {
    "test:unit": "node --test test/lww.test.mjs test/validation.test.mjs",
    "test:emulator": "node --test --test-concurrency=1 test/console.test.mjs test/replication.test.mjs"
  }
}
```

Do not run `firebase init` interactively and accept defaults that overwrite rules/project config. Edit `firebase.json` explicitly in Phase C, retaining existing rules/emulator ports.

### Phase B — additive local durability and version evidence

Create the new state/migration code in `shop/LiveSyncState.kt`; extend `ShopDao` in `shop/ShopDatabase.kt`. Create `app/src/androidTest/java/com/nadim/bikepart/LiveSyncMigrationTest.kt` and `LiveSyncLocalWriteTest.kt`.

| Task | RED test first | Minimal production edit / exact path | GREEN command |
| --- | --- | --- | --- |
| B1 | `schema20UpgradeRetainsAllBusinessRows` verifies existing schema-20 product/cart/sale/history/photo fixtures before checking the new table set. | Add the six new entity/DAO contracts, `LIVE_SYNC_MIGRATION_20_21`, schema constant 21 in `shop/ShopDatabase.kt`, and register migration in `shop/Shop.kt:openDatabase`. Do not erase legacy queues. | `build_tests`, install APKs, `ui 'com.nadim.bikepart.LiveSyncMigrationTest#schema20UpgradeRetainsAllBusinessRows'` |
| B2 | `migrationAddsDeletedFlagWithoutArchivingOrChangingStock`. | Add `products.deleted` default false to entity/migration, expose it in `Product`/`Shop.snapshot`; leave `archived` unchanged. | Same class with method suffix. |
| B3 | `twoOriginsCanRetainCartOneWithoutIdentityRewrite`. | Add cart/sale origin provenance and replace only the cart-number index; backfill origin before sharing. Update Room schemas and constructor call sites with safe defaults. | `ui 'com.nadim.bikepart.LiveSyncMigrationTest#twoOriginsCanRetainCartOneWithoutIdentityRewrite'` |
| B4 | `localProductAndIntentRollbackTogether` injects a queue-insert failure. | Queue the change inside `Shop.writeCatalog` through `LiveSyncWrites.kt`, including the no-checkpoint path; retain local data if network is absent but roll back on local persistence failure. | `ui 'com.nadim.bikepart.LiveSyncLocalWriteTest#localProductAndIntentRollbackTogether'` |
| B5 | `retryKeepsStampAndOperationIdAfterReopen`. | Persist stamp/operation/body once; add checked clock counter and last-server-anchor handling in `LiveSyncWrites.kt`. | Focused UI method, then `jvm '*LiveEditStampTest'`. |
| B6 | `newerEditDoesNotReplaceEarlierQueuedBody` changes the same product twice before upload. | Preserve distinct immutable operation bodies/IDs. Do not mutate an in-flight intent or reuse an ID for a new payload. | Focused UI method; queue contains both operations or a separately proven safe unsent coalescing strategy (default: keep both). |
| B7 | `restoredVersionEvidenceCannotBecomeANewEdit`. | Classify new tables in `shop/LocalBackup.kt`; export `live_record_versions`, exclude outbox/inbox/checkpoints/clock/errors; adjust format-1 table expectations by source Room version, not a blanket new set. Update `shop/RestoreValidation.kt` mappings. | `ui 'com.nadim.bikepart.LiveSyncMigrationTest#restoredVersionEvidenceCannotBecomeANewEdit'` |
| B8 | `upgradeEverySupportedSchemaAndRestoreKeepsIdentities`. | Export `app/schemas/com.nadim.bikepart.shop.ShopDatabase/21.json`; extend actual supported installed-schema migration fixtures and portable schemas, including 1–7 and 17–20 paths. Update `app/schemas/README.md`. | Existing migration/restore classes plus new class execute; `PRAGMA foreign_key_check` empty and `integrity_check` = `ok`. |

Portable restore rule: a restored snapshot is not a new edit timestamp or a reason to republish old stock/sales. Preserve version/tombstone evidence, reconcile with accepted server state, then rebase new post-restore edits. Do not reconstruct stock operation uploads by diffing two balances. Preserve unconfirmed restored business values for reconciliation; do not silently discard them merely because the device-local upload queue is excluded from portable backup.

### Phase C — backend bridge, rules and a product end-to-end slice

New backend test files: `functions/test/validation.test.mjs`, `functions/test/console.test.mjs`, `functions/test/replication.test.mjs`. New rules/integration test: `tools/firestore/live-sync.test.mjs`. Use isolated unique shops and no production credentials.

Each row below implements one case in the numbered processor contract, not an invitation to build an unrelated generic sync framework.

| Task | Add failing case | Exact edit | Verification / expected result |
| --- | --- | --- | --- |
| C1 | Unit tests reject unknown fields, out-of-range Long strings, invalid keys and future timestamps. | `functions/src/validate.mjs`; central table/group allowlist, numeric parsers and audience policy. | `npm --prefix functions run test:unit`; invalid payloads never reach a write call. |
| C2 | An emulator request cannot spoof actor, dataset, epoch or private audience. | `firestore.rules` request/result/head/commit paths and `functions/src/process-request.mjs` current-membership check. | Rules test named `liveRequestsRejectActorDatasetAndAudienceSpoofing`; denied writes have no head/receipt side effect. |
| C3 | Re-delivering one operation produces one result and one visible change. | `functions/src/commit.mjs`; digest deduplication/result transaction, deterministic revision allocation. | Backend emulator `duplicateRequestIsIdempotent`. |
| C4 | App product create publishes category dependency, product head and initial stock through one coherent activation/stock action. | `functions/src/process-request.mjs`; validate product identity + dependencies, prepare bounded public commit. Preserve existing stock initializer as exactly-once business operation. | `productCreateCommitsOnceWithoutManualPublication`; expected public product + stock head, no duplicate opening event. |
| C5 | Same-field newer edit wins; disjoint fields both survive. | `process-request.mjs` invokes the shared comparator per coherent group, not a before-value conflict dialog. | `sameFieldLwwAndDisjointFieldsConverge`. |
| C6 | Older offline edit uploaded later loses without being restamped or held forever. | Result includes superseded groups; ack is immutable and retires the matching operation. | `oldOfflineWriteAfterConsoleUpdateIsSuperseded`. |
| C7 | Console `publicRecords` create/update changes accepted heads without touching any revision manually. | `functions/src/process-console.mjs`, trigger exports in `functions/src/index.mjs`. Use preserved source event timestamp and changed fields. | `consoleCrudNeedsNoManualRevisionFields`; watch accepted commit and final row. |
| C8 | Console hard delete while both clients are offline becomes a durable tombstone. | Console deletion handler and parent-history retention. | `consoleDeleteSurvivesClientsBeingOffline`; later app startup applies tombstone. |
| C9 | Backend mirror is ignored, but a console data edit retaining its old mirror token is not ignored. | Mirror token + complete-payload digest guard in `process-console.mjs`; compare full business content. | `mirrorDoesNotLoopAndCopiedTokenDoesNotHideEdit`. |
| C10 | A delayed old console event cannot overwrite a newer head; a mirror cannot clobber an unprocessed newer raw edit. | Transactional head comparisons and conditional/deferred mirroring in `commit.mjs`. | `outOfOrderConsoleEventsConverge`; assert finite trigger/commit count after quiescence. |
| C11 | Missing parent defers one operation, then resumes when the parent arrives. | Dependency waiting state, dependency wake-up and bounded reconciliation in `process-request.mjs`. | `childBeforeParentEventuallyApplies`; independent request continues, bad child is not acknowledged. |
| C12 | Inactive/removed members cannot drain old requests; valid local work remains durable. | Processor re-verifies current membership; result/error does not leak private payload to another actor. | `membershipRevokedBetweenEnqueueAndCommit`. |
| C13 | Public query cannot return private cost/customer/photo manifest data. | Separate record/head/commit audiences and deny unknown paths in `firestore.rules`. | `publicLiveQueriesNeverExposePrivateFields`, existing permission suite remains green. |
| C14 | Complete-chunk manifest is required before any local reader can advance. | `commit.mjs` bounded chunk/staging protocol. | `incompleteCommitIsNotVisible`; oversized payload yields explicit error, not truncation. |
| C15 | Emulator can load actual exports, no accidental prod project fallback. | Add `functions` source/codebase and Functions emulator config in `firebase.json`; preserve auth/firestore ports and rules. | Exact combined command below executes real cases, no skipped assumptions. |

Combined backend validation command after package/tests exist:

```sh
npx --yes firebase-tools emulators:exec --only auth,firestore,functions --project demo-bikepart-permissions \
  'node --test tools/firestore/permissions.test.mjs && npm --prefix functions run test:emulator && node --test tools/firestore/live-sync.test.mjs'
```

Expected GREEN: every Node test passes; functions load; no `not ok`, unexpected skips, leaked private reads, unhandled trigger exception or recursive-write storm. Existing `permissions.test.mjs` resets the demo database at startup: run it **before** other fixtures, not concurrently with Android tests or another file that resets the same emulator project.

### Phase D — inbound Room apply and reactive screens

New files: `sync/LiveShopSync.kt` (Firestore transport/listeners), `sync/LiveRecordWire.kt` (typed wire validation), `shop/ApplyLiveRecords.kt` (local apply). Keep scope narrow: Android UI never reads their Firestore snapshots directly.

| Task | RED case in `AutomaticLiveSyncTest` or new `LiveSyncApplyTest` | Exact change | GREEN verification |
| --- | --- | --- | --- |
| D1 | `publicCommitUpdatesExistingRoomProduct` writes via the admin emulator API, not the app's outbound path. | Add wire decoding and listener that persists validated inbox chunks in `LiveShopSync.kt`; no per-screen listener. | Build/install; run named case with `liveAuthPort`/`liveFirestorePort`. |
| D2 | `remoteApplyDoesNotEnqueueAnEcho`. | `Shop.applyLiveCommit`/`ApplyLiveRecords.kt` uses explicit remote origin; writes version evidence/checkpoint and visible revision atomically. | Inbox consumed, Room row changed, outbox count unchanged. |
| D3 | `parentAndProductBecomeVisibleTogether`. | FK-safe parent/group application; stage missing parents; no partial `ShopSnapshot` emission. | Observer sees neither record or the valid complete graph, never invalid intermediate state. |
| D4 | `newerPendingTitleSurvivesOlderRemoteDescriptionBatch`. | Merge accepted values per group with pending stamp overlay instead of whole-record pending suppression in the v2 path. | Both winning fields visible; unrelated incoming field not blocked. |
| D5 | `ackForFirstEditDoesNotClearSecondEdit`. | Match ack by operation ID + body digest and overlay newer intents after applying accepted head. | Second intent and visible value remain after first ack. |
| D6 | `duplicateAndOutOfOrderCommitDoNotRollBackRoom`. | Checkpoint/inbox deduplication with checked revision ordering. | Duplicate is a no-op; cursor never advances past incomplete work. |
| D7 | `stockSearchDetailsPickerAndReceiptObserveRoomChanges`. | Use existing `Shop.snapshots`, `SalesReadSession` and targeted history flows; fix only any stale `remember` key/collection uncovered in `ShopViewModel.kt` and affected screen. | Open screens change without navigation, refresh or Firestore access in composables. |
| D8 | `signOutRestoreAndPermissionChangeCancelOldCallbacks`. | Wire `LiveShopSync` into `ShopSession.kt`/`ShopSyncCoordinator.kt`, guarded by repository identity, access revision and storage generation. | Late callback cannot write another session/generation's Room; no previous account's route/history remains visible. |
| D9 | `listenerFailureReconnectsWithoutOpeningSyncScreen`. | Retry transient listener failures with bounded backoff; retain local data and safe status in Room. | Re-enable network, committed change arrives automatically; no duplicate listener count. |
| D10 | `stockAndCheckoutDoNotWaitForLegacyPublicationInV2`. | Add new `sync/ActiveShopProtocol.kt` to read/validate the current active dataset/epoch, with legacy fallback only before v2 activation. Replace v2 hard dependencies on `roomCatalog/active` and `observeCatalogReady()` in `StockSync.kt`, `StagedStockCheckout.kt`, `StockOutboxDrain.kt`, `OutboxSyncCoordinator.kt` and corresponding rules. Gate by complete v2 baseline and each product's accepted dependency, not by a fabricated legacy catalog checkpoint. | A new product, stock arrival, offline allocation and checkout work after v2 enrollment with no legacy generation publication. Missing product dependencies wait safely; schema/epoch mismatch fails closed. |

New Android integration tests must assert that the emulator arguments exist (fail loudly when missing). Do not copy existing assumption skips and count them as a sync pass.

### Phase E — remaining editable tables (one vertical slice per family)

Use parameterized cases in new `app/src/androidTest/java/com/nadim/bikepart/LiveSyncCoverageTest.kt`. Each case must test **local commit → outgoing intent → backend accepted record → second Room**, and **console edit → second Room**. Do not replace behavioral coverage with a regex looking for `queue` in Kotlin.

| Task | Existing mutation/application files to change | Case family / exact assertions |
| --- | --- | --- |
| E1 | `shop/Shop.kt` category actions (`createCategory` starts around line 711); transport mapping in new `sync/LiveRecordWire.kt` | `categories`: create/rename/position/tombstone; IDs preserved and category-dependent product graph valid. Trace existing usages before editing; do not invent a second category repository. |
| E2 | `shop/Shop.kt` attribute/option actions (`createAttribute` around line 722, `createOption` around line 791), `shop/ApplyLiveRecords.kt` | `category_attributes`, `attribute_options`, `attribute_values`: required/retired/options/category swap all retain validation and historical values. |
| E3 | `shop/Shop.kt` make/model/location mutations, `shop/CatalogDraft.kt`, `shop/ApplyLiveRecords.kt` | Makes/models/locations/fitment/location sets: parent-first, clear-set, rename and retirement; exact set converges. |
| E4 | `shop/Shop.kt` template/save/copy mutation call sites, `shop/CatalogDraft.kt` | Templates: public descriptions/attributes sync, private images separate; copying still creates a new product identity. |
| E5 | `shop/BarcodeAliases.kt`, `shop/Shop.kt` link action, `sync/LiveRecordWire.kt` | Exact barcode alias reassignment converges; accepted assignment history append-only and retry-safe. |
| E6 | `shop/Shop.kt` selling-price and receiving price paths, `ApplyLiveRecords.kt` | Product price changes propagate and reprice unfinished cart projections; immutable sale quote is not rewritten. |
| E7 | `shop/Shop.kt` buying-price edit path, private wire/apply adapter | Admin cost changes sync through private audience only; Staff/Owner without authorization cannot fetch the data, not merely hide its text. |
| E8 | `LiveSyncCoverageTest.kt` schema policy test plus new `sync/LiveTablePolicy.kt` | Assert every one of the 36 original tables and every new version-21 table is explicitly classified; a synthetic unclassified future table fails coverage. |

For E1/E2, definitions were verified in `app/src/main/java/com/nadim/bikepart/shop/Shop.kt`; trace all call sites with `search_files`. Do not mistake `ui/catalog/CategoryFields.kt` (presentation) for a domain mutation file. Any newly needed supporting file must be explicitly added, not assumed to exist.

Run after each family: `build_tests`, current APK install, then `ui 'com.nadim.bikepart.LiveSyncCoverageTest'` filtered to that parameter/case as supported by the runner. Expected: the case executes and both local and console directions converge with no manual marker/head edits.

### Phase F — delete safely and preserve transaction history

| Task | Failing case / test file | Exact production change | GREEN evidence |
| --- | --- | --- | --- |
| F1 | `LiveSyncDeleteTest.localDeletePreservesStockCartAndSaleReferences` | New `Shop.deleteProduct` in `shop/Shop.kt` sets `deleted`, queues tombstone in same transaction; does not invoke destructive delete or misuse zero-stock archive. | Existing balance/history/receipt rows and product ID/SKU unchanged; local selection hides product immediately. |
| F2 | `LiveSyncDeleteTest.consoleDeleteReachesOfflineClientAfterRestart` | Apply backend tombstone through `ApplyLiveRecords.kt`, persist versions/tombstone and visible revision. | Both Room databases converge when reconnected; no phone had to observe the original removal event. |
| F3 | `LiveSyncDeleteTest.oldEditCannotResurrectProductButExplicitRestoreCan` | Lifecycle stamp group and explicit restoration validation in local/backend processors. | Ordinary stale/new description edits leave deletion state; newer explicit restore re-enables selection. |
| F4 | `LiveSyncDeleteTest.deletedCartLineCanBeRemovedButNotSold` | `shop/Shop.kt:saveCart` handles zero removal before active/deleted guard; checkout preflight blocks deleted product; new read-only deletion explanation in `ui/carts/CartEditorScreen.kt`, string resources. | Staff can remove line; cannot sell/receive a deleted item; receipt history still opens. |
| F5 | `LiveSyncDeleteTest.lookupDeletePreservesReferentialIntegrity` | Retire/tombstone lookup without dropping dependent FK parents; preserve reference rendering. | No missing `single { id }` crash in open screens or `CatalogSearch`. |
| F6 | `LiveSyncHistoryTest.consoleEditableRecordCannotInjectStockOrRewriteReceipt` | Backend validation rejects `onHand`, immutable sale fields or financial-table keys submitted through editable console records/requests; no generic LWW projection into `balances`/sales. | Admin-visible rejection; no altered receipt, stock or leaked financial data. Privileged raw mutation of internal financial documents is outside this console-edit contract. |
| F7 | `LiveSyncHistoryTest.arrivalCorrectionAndSaleHistorySyncOnce` | Extend `sync/StockSync.kt` and existing `Shop.applyConfirmed*` history methods; private cost/customer audiences retained. | Two phones see allowed history; retry applies one movement/receipt only. |
| F8 | Existing `CheckoutRepositoryTest`, `CheckoutTest`, `StockSyncOutboxTest`, `RoomCatalogEmulatorTest` | Only adapt protocol-marker access where necessary; retain staged holds/allocation proofs and receipt identity. | Lost acknowledgment, duplicate delivery, revoked access and last allocated unit tests pass without replacing stock with LWW. |
| F9 | `LiveSyncDeleteTest.deletedProductIsExcludedFromEveryActiveEntryPoint` | Add one shared selection predicate to the domain model and apply it in `shop/CatalogSearch.kt`, `shop/ItemQr.kt`, `Shop.kt:requireActiveProduct`, `ui/scanner/BarcodeLinker.kt`, `ui/receiving/ArrivalRoute.kt`, `ui/products/ProductDetailRoute.kt`, `ui/products/ProductDetails.kt`, `ui/products/ProductForm.kt`, `ui/stock/StockScreens.kt` and `ui/catalog/CategorySettings.kt`. Keep read-only history/detail lookup available. Split this row into one test/edit per listed entry point; do not blanket-replace archival checks used by history/stock validation. | Deleted item cannot be scanned, linked, added, edited as active or received; empty-state/counts are truthful. Receipt and stock-history details remain readable and retain original IDs. |

### Phase G — shared cart drafts, terminal states and origin safety

New tests: `app/src/androidTest/java/com/nadim/bikepart/SharedCartSyncTest.kt`, `SharedCartCheckoutTest.kt`.

| Task | RED case | Exact files / minimal change | GREEN assertion |
| --- | --- | --- | --- |
| G1 | `createSaveAndDiscardSyncAsOneAggregate` | `shop/Shop.kt` cart methods, `shop/Carts.kt`, `LiveSyncWrites.kt` queue customer/line-group intent including empty/new cart and terminal discard. | Second Room sees complete header/lines; discard removes active cart but keeps terminal marker. |
| G2 | `bothPhonesCartOneRemainDistinct` | Cart origin/index migration and wire mapping; strings in `app/src/main/res/values/strings.xml`, cart list/title in `ui/carts/CartListScreen.kt`/`ui/ShopApp.kt`. | UUIDs unchanged; visible origin distinguishes equal numbers; receipt links still use ID. |
| G3 | `sameLineGroupLwwAndIndependentHeaderMerge` | Backend cart processor + `ApplyLiveRecords.kt`; customer and complete line/quote group have separate stamps. | Disjoint header/line changes survive; same group deterministic winner; totals derived/checked, not merged independently. |
| G4 | `remoteCartEditMarksBufferedDraftStaleWithoutErasingTyping` | Existing `CartDraft`/draft handling in `ShopViewModel.kt` and `ui/carts/CartEditorScreen.kt`. | User text/keyboard state preserved; stale save offers explicit reload/retry against current committed version. |
| G5 | `remoteStockClampAndPriceChangeDoNotEchoAsUserEdits` | `shop/Shop.kt:reduceOverstockedCarts`, `repriceUnfinishedCarts`, `ApplyLiveRecords.kt`. | Every projection respects current stock/price; listener does not create a ping-pong of cart operations. |
| G6 | `remotePhoneCannotCheckoutOriginOwnedCart` | `ShopRepository.checkout`, `sync/StagedStockCheckout.kt`, Firestore rules/backend origin checks and checkout UI enablement. | Server and UI both enforce origin; data still shared/editable; no second receipt. |
| G7 | `saleCommitClosesSharedCartAndOldDraftCannotReopenIt` | Existing staged checkout final commit writes terminal cart state keyed by original cart ID; inbound receipt/cart apply atomic. | Lost response/retry returns original receipt, remote old draft is superseded/rejected without resurrection. |
| G8 | `offlineSaleStillRequiresOriginAndAllocationProof` | Reuse `sync/OfflineCheckoutDevice.kt`, `StockSync.kt`/staged checks; no new unsigned device field grants authority. | Offline designated-origin sale succeeds once; copied/foreign device/cart cannot sell it. |

Do not claim “shared carts complete” based only on a cart-list screenshot. All terminal-state/receipt/ownership cases are required.

### Phase H — automatic Drive authorization and photo manifests

New tests: `app/src/androidTest/java/com/nadim/bikepart/AutomaticPhotoSyncTest.kt`. Extend existing `PrivateProductPhotoSyncTest.kt` rather than deleting its failure/retry cases.

| Task | RED case | Exact file change | GREEN assertion |
| --- | --- | --- | --- |
| H1 | `verifiedAdminAccountSetupRequestsPhotoConsentOnce` | Extract auth launcher state from `ui/backups/PrivatePhotoDriveControls.kt` into new `ui/account/PhotoAuthorizationEffect.kt`; invoke from `ui/account/GoogleAccountRoute.kt` after verified Admin sign-in. | One account-setup request; already granted starts silently; no old Connect action required. |
| H2 | `consentCancelledKeepsProductAndPendingPhoto` | Account effect handles cancellation and safe status; no network business write is discarded. | Text/product saves stay usable; no prompt loop; account-setup retry is available. |
| H3 | `accountSwitchRejectsLateAuthorizationResult` | Guard UID/dataset/epoch/storage generation in `ShopViewModel.kt`, `ShopSyncCoordinator.kt:connectPhotos`, `ShopSession.kt`. | Old token/result never connects/uploads for the new account. |
| H4 | `authorizedStartupCreatesOrReusesPrivateFolderAutomatically` | `PrivateProductPhotoSync.kt:connect/run`, coordinator startup path; retain stable private folder and upload checkpoints. | Existing consent requires no Account-screen visit or Connect tap after restart. |
| H5 | `newerPhotoManifestWinsWithoutDuplicateBlobUpload` | Photo state/wire stamps in `shop/ProductPhotoSyncState.kt`, private processor, `sync/PrivateProductPhotoSync.kt`. | New ordered manifest wins by edit stamp; duplicate responses do not duplicate bytes or reorder photos. |
| H6 | `missingOrCorruptBlobKeepsPreviousImageAndRetries` | `sync/DriveProductPhotos.kt` and `Shop` photo application transaction. | Hash/size checked; text metadata still syncs; previous verified photo stays visible. |
| H7 | `differentGoogleAccountCannotReadPrivateFolder` | Existing Drive authorization and private audience checks remain; safe status instead of public sharing. | No public URL/grant workaround; account limitation explicit. |

Photos are blob synchronization, not “store bitmap bytes in a Firestore document.” No Firebase Storage migration is included.

### Phase I — lifecycle/recovery and non-manual status UI

| Task | RED case | Exact files / edit | GREEN verification |
| --- | --- | --- | --- |
| I1 | `processDiesAfterLocalCommitBeforeEnqueue` in new `LiveSyncWorkerTest.kt` | Extend `OutboxSyncScheduler.observe` in `OutboxSyncWorker.kt` to new outbox and photo-manifest events; periodic recovery remains. | Pending intent uploads after worker-only recovery; original ID/stamp retained. |
| I2 | `foregroundAndWorkerCannotDoubleDrain` | Extend `OutboxSyncCoordinator.kt` with v2 drain under existing mutex; no second independent lock. | One server result; no duplicate business event. |
| I3 | `lateCommitWhileWorkerFinishesIsEventuallyDrained` | Preserve/extend `OutboxPeriodicRecoveryTest.kt` for KEEP race. | New commit is recovered without manual action or invented instant WorkManager guarantee. |
| I4 | `listenerAndWorkerUseOnlyCurrentRoomGeneration` | `ShopRepository.kt`, `ShopSyncCoordinator.kt`, `ShopSession.kt`; preserve bounded restore activation pause. | Same-dataset restore cannot receive an old-generation callback. |
| I5 | `revokedWritePausesWithoutLosingLocalSaleOrPrivateData` | Membership/result/error status and current Stock review recovery. | Local immutable receipt retained; no repeated unauthorized upload; Admin reconciliation preserved. |
| I6 | `normalUseRequiresNoCatalogOrPhotoSyncScreen` in new `AutomaticSyncWorkflowTest.kt` | New `ui/settings/SyncStatusRoute.kt`; status from Room, no “start/publish/connect catalog” actions. Extract offline-allocation and sale-review controls from `ui/catalogsync/CatalogSyncRoute.kt` into new `ui/settings/OfflineCheckoutControls.kt`. | Normal product edit/console update works without visiting status; Admin business recovery remains reachable. |
| I7 | `retiredCatalogEntriesAreAbsent` | Remove `CatalogPublish.kt`, `LegacyCatalogControls.kt`, `SharedCatalog.kt` and calls/imports in `GoogleAccountRoute.kt`, `ShopApp.kt`; remove old manual catalog UI from More. Delete `PrivatePhotoDriveControls.kt` after H tests cover account effect. | No Publish catalog, Shared catalog, Connect photo sync or manual Catalog sync action in app semantics. |
| I8 | `restoredOldCatalogRouteRedirectsSafely` | `ui/Screen.kt` retains a deprecated serialized `CatalogSync` compatibility key for one compatibility window; `ShopApp.kt` redirects it to new Sync status without exposing old controls. | Saved old navigation state opens a safe route, not deserialization failure. |
| I9 | `statusRemainsAccessibleAcrossThemesAndLargeText` | `MoreScreen.kt`, `SyncStatusRoute.kt`, `strings.xml`, update `docs/ui-guidelines.md`. | Light/Dark, 100%/200%, 48dp controls, no raw internal IDs; status is not required for sync. |

Do not delete `SharedShop` wholesale: `ShopSession`, membership and shop document routing currently depend on it. Remove only its retired import/query methods after tracing all usages. Similarly, delete `RoomCatalogEdits`/legacy price writers only after migration and compatibility tests prove they are inactive under v2; keep migration decoding until supported upgrades no longer need it.

### Phase J — migration and production activation (separately authorized)

New tooling: `tools/firestore/live-sync-migrate.mjs`, `tools/firestore/live-sync-migrate.test.mjs`, `docs/sync/console-editing.md`, `docs/sync/live-rollout.md`.

| Task | Test / edit | Exact required outcome |
| --- | --- | --- |
| J1 | Add read-only `--dry-run` inventory to migration tooling, modeled on `tools/firestore/catalog-cutover.mjs` but not clearing legacy collections. | Compare current Room-approved dataset IDs, remote active generation, legacy queues, catalog identities, stock/sales identities, private manifests, carts and origins. Report mismatches, not an automatic data reset. |
| J2 | `dryRunDoesNotWriteAndFlagsDifferentDatasets` in migration tooling test. | Existing independent nonempty datasets block automatic binding. Do not choose a winner by largest revision or overwrite another phone. Preserve existing QR/SKU identities; identity reconciliation is an explicit rollout gate if needed. |
| J3 | `migrationIsResumableAndDoesNotReissueSales` | Seed v2 accepted heads with original IDs and deterministic migration operation IDs; retain queues/results and private audiences. Existing stock receipt/opening history is imported as confirmed history, never replayed as stock deductions. |
| J4 | `legacyPendingIntentConvertedOnce` | Convert legacy catalog/photo intents with retained IDs/actor/timestamps where known. Pre-migration intents without trustworthy edit time must not receive migration-time “now”; hold them as legacy-unversioned recovery or use proven original recorded time. Never falsely claim LWW order for unknown historical timestamps. |
| J5 | `activationIsOneAtomicMarkerAfterCompleteSeed` | Prepare/stage counts and digests; activate only after source inventory, heads, histories, origins, rules/functions and parity checks pass. Block old client writers with minimum protocol; no indefinite legacy/v2 dual writer. |
| J6 | Document Console allowed paths/examples, soft/hard delete normalization, required ID/reference/value formats, immutable financial exceptions and error recovery. | A console user can add/change/delete an editable product without manually bumping revisions/stamps. A malformed console payload cannot invalidate all app screens. |
| J7 | Document rollback before and after activation. | Before activation: remove only unactivated v2 preparation. After activation: do not re-enable old writers blindly; retain v2 queue/data and ship a compatible fix or perform explicit reconciled rollback. Never clear Room/destructively restore to undo a sync bug. |
| J8 | Only after explicit deployment/production-data authorization: deploy reviewed backend/rules/indexes and run migration preflight/activation against the exact approved project. | Record exact project, deployment versions, migration operation IDs, parity reports and recovery checkpoint. No guessed project ID or default `firebase deploy`. |

### Commit cadence

After each green vertical slice, inspect the diff and `git diff --check`; when commits are authorized, stage only the slice's paths/hunks and make a scoped commit. Suggested checkpoints: policy/LWW, additive schema, durable local tracer, backend product tracer, inbound Room tracer, table families, deletion, carts/checkout safety, photo setup, recovery/UI retirement, migration tooling. Do not commit a phase with a skipped “required emulator” check or failing newly introduced regression. Do not push/merge/publish unless separately requested.

## Tests / validation — exact gates

### Build and JVM

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug :app:assembleDebugAndroidTest --console=plain
git diff --check
```

Expected: `BUILD SUCCESSFUL`, no Error/Fatal lint issue or whitespace error. Inspect XML/test class names and report actual counts. Missing JDK 25/API 37.1/Build Tools 37.0.0/local Firebase configuration is a setup blocker, not permission to weaken configuration/tests.

### Backend/rules

```sh
npm --prefix functions ci
npm --prefix functions run test:unit
node --test tools/firestore/live-sync-migrate.test.mjs
npx --yes firebase-tools emulators:exec --only auth,firestore,functions --project demo-bikepart-permissions \
  'node --test tools/firestore/permissions.test.mjs && npm --prefix functions run test:emulator && node --test tools/firestore/live-sync.test.mjs'
```

Expected: real tests execute successfully; no skips masquerading as a pass. Include actual trigger execution, not only pure function mocks. Test duplicate/reordered events, delayed console deletion, old offline upload, malformed console data, absent dependencies, revocation and public/private query denial.

### Android emulator integration

Use a test target with synthetic data. In terminal one, after explicit local fixture setup:

```sh
npx --yes firebase-tools emulators:start --only auth,firestore,functions --project demo-bikepart-permissions
```

In terminal two:

```sh
adb devices
export ANDROID_SERIAL=emulator-5554
adb -s "$ANDROID_SERIAL" reverse tcp:9099 tcp:9099
adb -s "$ANDROID_SERIAL" reverse tcp:8080 tcp:8080
android install app/build/outputs/apk/debug/app-debug.apk --device="$ANDROID_SERIAL"
android install app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk --device="$ANDROID_SERIAL"
adb -s "$ANDROID_SERIAL" shell pm list instrumentation
adb -s "$ANDROID_SERIAL" shell am instrument -w -r \
  -e class com.nadim.bikepart.AutomaticLiveSyncTest,com.nadim.bikepart.LiveSyncMigrationTest,com.nadim.bikepart.LiveSyncLocalWriteTest,com.nadim.bikepart.LiveSyncApplyTest,com.nadim.bikepart.LiveSyncCoverageTest,com.nadim.bikepart.LiveSyncDeleteTest,com.nadim.bikepart.LiveSyncHistoryTest,com.nadim.bikepart.SharedCartSyncTest,com.nadim.bikepart.SharedCartCheckoutTest,com.nadim.bikepart.AutomaticPhotoSyncTest,com.nadim.bikepart.LiveSyncWorkerTest,com.nadim.bikepart.AutomaticSyncWorkflowTest \
  -e liveAuthPort 9099 -e liveFirestorePort 8080 \
  com.nadim.bikepart.test/com.nadim.bikepart.ShopTestRunner
```

Use actual emulator ports/serial if different. Each emulator-dependent new test must fail clearly when arguments are missing, not silently skip. Use multiple named Firebase app instances and isolated Room files to emulate two phones where appropriate, following `RoomCatalogEmulatorTest.kt`; also exercise two real emulator instances for end-to-end app-screen propagation before production signoff.

### Existing regressions to preserve

Run the existing classes, not only the new tracer:

- `RoomCatalogSyncTest`, `RoomCatalogEmulatorTest` (retain necessary legacy-upgrade assertions while adding v2 cases).
- `CatalogSyncOutboxTest`, `SellingPriceSyncTest` (migration/retirement compatibility; do not keep an old active price writer).
- `StockSyncOutboxTest`, `CheckoutRepositoryTest`, `CheckoutTest`, `CheckoutWorkflowTest`, `OutboxSyncWorkerTest`, `OutboxPeriodicRecoveryTest`.
- `PrivateProductPhotoSyncTest`, `ProductPhotoWorkflowTest`, `BarcodeAliasesTest`, `SalesHistoryQueryTest`.
- `LocalBackupTest`, `RestoreValidationTest`, `RestoreActivationTest`, `PhoneReplacementTest`.
- `CartWorkflowTest`, `ScanWorkflowTest`, `SearchWorkflowTest`, `ShopPermissionsWorkflowTest`, current metadata visibility tests.

Retired Shared catalog/manual publication UI tests must be replaced by assertions on regular Room-backed screens, not simply deleted to turn the suite green. Do not remove label/SKU identity/QR tests because synchronization was refactored.

Prior conversation reported unrelated broader UI selector/time-out failures; the workspace has since changed to clean `develop`. Establish a fresh baseline before attributing failures. A successful Gradle invocation alone does not prove every selected class ran; compare expected class/method names with actual instrumentation output/XML.

### End-to-end acceptance matrix

Every row is a separate recorded test, not an eyeballed claim:

| Scenario | Required observation |
| --- | --- |
| Create/edit/delete product with network disabled | Existing Room changes immediately; UI remains usable; durable intent survives kill/reopen |
| Re-enable network without opening Account/Sync | Foreground drains automatically; second authorized phone updates through Room |
| Console create/edit/delete product | Open Stock/details/manual picker on phones change after accepted commit, with no manual revision/upload/refresh step |
| Both phones offline during console deletion | Reconnect applies a durable tombstone; stale local/backup content does not resurrect product |
| Older local edit uploaded after newer console edit | Newer recorded edit wins; local queued operation gets superseded result and stops retrying |
| Same-field and different-field concurrent edits | Same field deterministic; disjoint fields retained; no duplicate-title auto-merge |
| Required lookup/group arrivals reversed | Inbound staging eventually converges with no broken FK/partial snapshot |
| Cross-phone cart creation/edit/discard/completion | Origins/numbers distinguish carts; old drafts do not recreate completed carts; cash checkout retains origin authority |
| Concurrent arrivals/sales/retries | No lost stock deduction, duplicate receipt, oversell through copied allowance, or overwritten audit history |
| Permission revoked while pending | Queues/data retained safely; no private reads or unauthorized replay under a different account |
| Photo consent granted/denied/revoked/account switched | Metadata always works; photos sync automatically when authorized; no tokens leak or repeated prompt loop |
| Restore during an in-flight response | Old generation cannot write into restored Room; preserved identities/version evidence do not become fresh edits |
| App foreground/background/restart/Doze | Foreground near-real-time; durable eventual recovery within Android scheduling constraints, no false continuous-background promise |
| Light/Dark + 100%/200% text | Status/errors/cart origin/deleted-product explanation readable, labelled, 48dp controls; normal sync requires no settings visit |

Use deterministic synchronization barriers in tests, not arbitrary long sleeps. For the controlled emulator demo, require both devices' open screens to converge within 10 seconds after the backend accepted result is observed; assert the server and Room milestones separately so network/function cold-start time is not falsely reported as UI latency. This is a test timeout, not a production realtime SLA.

Record real local-commit, backend-acceptance and Room-apply timings using monotonic clocks in tests. No fabricated latency numbers or screenshots. Manually inspect synthetic screenshots; acknowledge that software tests do not verify USB printing or physical camera hardware.

## Risks, tradeoffs and remaining rollout gates

1. **Backend/billing is new.** Console-hard-delete capture and trusted timestamp normalization need a service that operates when phones are offline. Cloud Functions deployment requires Blaze. Approval for cost, region, IAM and deployment is still required; no implementation should claim production readiness without it.
2. **LWW is not financial reconciliation.** It must not overwrite stock/sales or bypass permissions. Console changes to immutable financial records are rejected; use stock correction/reconciliation operations instead.
3. **Clocks are imperfect.** Recorded-edit-time plus a stable tie-breaker converges, but offline real-world chronology with incorrect clocks cannot be guaranteed. Detect skew and retain rejected intents for correction; do not silently substitute arrival-time LWW.
4. **Shared carts are not safe ownership transfer.** This plan shares editable drafts but retains origin-only checkout to prevent two phones taking cash for the same offline cart. Cross-phone checkout transfer requires an explicit additional design/decision.
5. **Private Drive remains account-bound.** Automatic setup does not authorize one Google account to read another account's private files. Keep current privacy and expose a precise limitation rather than silently sharing Drive folders.
6. **Existing databases/queues may have incomplete timestamps or independent dataset IDs.** Inventory and reconcile before activation. Do not stamp legacy records with migration time and call it historical truth; do not replace the existing Room database with an empty remote snapshot.
7. **Deleted products with stock/history remain retained.** “Deleted” differs from current zero-stock archive rules; add a distinct flag and block unsafe selection rather than deleting FK parents or inventing zero stock.
8. **Firestore batch/query/rule limits and cost matter.** Use bounded immutable commits, permissions-separated streams, targeted history queries and cursors. Do not listen to/re-upload the entire history on every product keystroke.
9. **Old and new clients must not both write forever.** Activate minimum protocol and compatibility gates only after migration; never leave legacy/manual and v2 paths as competing sources of truth.
10. **Restore and backups are part of correctness.** New portable version evidence must remain compatible with actual supported captures. New local queues/checkpoints/tokens must not accidentally become portable authority.

## Definition of done

- Every registered table has an explicit tested replication/local/materialization policy; every mutable business path queues durable intent even before first publication.
- Normal screens read Room exclusively and react to local plus validated remote changes without navigation/manual sync.
- Console CRUD on documented editable paths is normalized automatically, with reliable deletion capture and malformed-input isolation.
- Recorded-edit-time LWW converges; retries retain IDs/stamps; stock/receipts retain transactional immutability.
- Shared carts, terminal checkout state, origin authority, photo consent, membership changes, restore and process-death recovery are exercised.
- Manual catalog publish/Shared catalog/separate photo-connect UI is removed; non-manual status and necessary offline-stock/reconciliation controls remain.
- Migration/restore/rules/emulator/device checks actually run and their real outputs and counts are reported. A skipped or wrong-class test is not a pass.
- Production activation occurs only after explicit infrastructure/data/deployment approval, a complete parity report, and documented rollback readiness.
