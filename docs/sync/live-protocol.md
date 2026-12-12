# Automatic live sync protocol (v2)

**Status: design contract.** This page describes the target; some parts are implemented
and a bounded activation is recorded. See [implementation status](implementation-status.md)
and the [December 11 activation record](deployment-record-2026-12-11.md#j8-activation--2026-12-11-in-place-no-wipe)
for what has actually been verified.
[ADR 0009](../adr/0009-automatic-live-sync.md) records the decision. Deployment,
client compatibility, schema migration and parity checks are gates in the
[rollout guide](live-rollout.md); console operations are limited by the
[console guide](console-editing.md). Existing legacy flows remain the baseline
until an explicitly authorized cutover. The absence or presence of new source
files alone does not authorize an activation marker.

A plain-language walkthrough of the mechanism, the setup path and the vocabulary is
in [the automatic live sync explainer](live-sync-explainer.md).

Room is the only source read by UI/domain observers. The Firestore SDK cache is
transport state, not a second UI database. Save business changes and immutable
outgoing intent together, even before first catalog publication; enqueue network
work after commit. Apply complete incoming commits transactionally to Room.
Never call the network inside a Room transaction or attach per-screen listeners.

Foreground submission/listening starts as soon as local commit, account and
connectivity permit. This is near-real-time, not zero latency or a continuous
background SLA. WorkManager provides opportunistic durable recovery; force-stop
and Doze still constrain execution. Pending work, consent and permission errors
must remain observable without a manual synchronization screen.

The sections below specify required behavior, not completed APIs. The request
envelope and activation fields are exact. Per-record field allowlists, result
and commit-manifest wire schemas, chunk addressing and migration CLI flags must
be frozen and tested across backend and Android before interoperability signoff;
this document does not invent those unspecified schemas. The synthetic request
illustrates a patch, not a complete product-create payload. Room schema 20 is
the table-policy baseline; the additive schema-21/22/23 foundations and the bounded
creation command below are implemented. See [implementation status](implementation-status.md)
for actual verification and the remaining rollout boundaries.

## Implemented create-once product command

This bounded extension is executable on isolated emulators, **not production
activation approval**. `kind: "create-product"` uses the same exact schema-2
envelope, stable operation UUID, recorded edit stamp and explicit actor/dataset/
epoch/device binding. Its `changes` contains exactly one public `products-{UUID}`
record with all supported product fields, plus this command-only field:

```json
"openingStock": {"quantity": "3", "recordedAtMillis": "1796495400000"}
```

Both values are canonical nonnegative signed64 decimal strings. A new product
must have `archived: false`; initially archived creation is rejected
before business writes so the backend cannot publish a proof Android rejects.
Capture the original local opening event, **not current on-hand stock** after later arrivals
or sales. Zero opening initializes a zero balance without inventing a visible
opening-history movement. Buying cost, photos, customer text, allocation proofs
and tokens never enter this public command. Typed attribute values and relevant
definitions/options are supported as described in [the category/schema contract](category-attributes.md).
Fitment/location groups remain held until their adapters exist; photo bytes/cost
remain separate private work rather than blocking the public metadata.

Additional changes may create the product's matching category and relevant typed
definitions/options, within the 16-record request budget. Capture these in the
same local transaction with its actual edit stamp, not as arbitrary legacy
lookups restamped at upload. Existing external dependencies need accepted
evidence. No unrelated schema changes or bulk product creations are accepted
by this command; oversized aggregates reject rather than being truncated.

The authoritative backend transaction checks the active marker/current member,
immutable result/digest, parent dependencies and uniqueness. Any prior product
head (live or tombstoned), stock balance or operation receipt rejects a new
initialization; missing dependencies wait without stock effects. The transaction
creates `shops/{shopId}/stockBalances/{productId}` using the existing engine's
initial-head shape and actual Firestore int64 quantities (revision zero), and
`stockOperations/{operationId}` as an immutable `kind: "opening"` receipt with
before zero, result opening quantity and original event time. Product/category
accepted heads, complete public commit and result commit atomically with these
create-only records. Terminal digest-matched retry returns the original result
before inspecting today's stock; it cannot reseed a balance after later movement.

`openingStock` is stripped before accepted product heads, editable mirrors and
ordinary field stamps. It is not allowed in generic create/edit/console payloads.
The public commit instead contains one optional digest-covered immutable proof:

```json
"stockInitializations": [{
  "productId": "00000000-0000-0000-0000-000000000004",
  "operationId": "00000000-0000-0000-0000-000000000003",
  "quantity": "3",
  "recordedAtMillis": "1796495400000"
}]
```

Its operation must equal the commit operation and reference the included live,
unarchived product; ordinary commits omit this key. Android validates the whole
manifest/digest, applies FK parents/product/zero placeholder balance, and uses
the existing confirmed-stock projection for the opening within the same Room
transaction as history, portable immutable evidence and checkpoint. Existing
pending stock movements remain overlaid; newer confirmed stock is never reset.
Untracked/restored stock differences defer reconciliation rather than being
discarded. One visible revision represents the complete creation; inbound apply
cannot enqueue an echo. Portable `live_record_versions` stores immutable proof
under audience `public`, key `openingStock-{productId}`; this is evidence, not
an editable Firestore record or portable installation authority.

After matching creation acknowledgment, existing enrollment can bind dependent
same-actor held edits using CAS, retaining their original IDs/bodies/stamps. A
rejected creation retains its local product/opening and diagnostic intent for
recovery; it does not invent an accepted value to overwrite local business rows.

Generic metadata-only console creation cannot initialize stock. Broader editable
families, migration and v2 stock/checkout readiness cutover remain separate gates.
Product/category lifecycle support is described in the implementation checkpoint;
this command does not enable normal-startup production sync.

## 1. Dataset activation and paths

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
| `consoleErrors/{operationId}` | Admin-only safe rejection record keyed by the deterministic console operationId (source `eventId`, `recordKey`, stable code; no payload/customer text) |
| `head/{audience}` | Last committed monotonically increasing revision for public/private/carts; transactionally updated with the commit |

Continue using the existing `stockBalances`, `stockOperations`, `sales`, checkout attempts/holds, offline designations and review receipts for transactional stock/sales. Do **not** dual-write stock balances through the generic editable-record collections. Extend history listeners to materialize all authorized immutable history rows.

The supported console CRUD surface is the designated editable record collections above. Direct IAM edits to internal commit heads, cursors, proofs, operation receipts or raw financial engine documents are not a supported business-edit API; console IAM operators must treat those as read-only. Security Rules cannot constrain an IAM administrator. Do not promise that arbitrary privileged corruption of internal stock/receipt documents will be automatically reversible. The immutable-data rejection tests below exercise attempts through the designated editable surface, not a fictional Security Rules restriction on the Admin SDK.

Legacy `catalog`, `roomCatalogGenerations` and `roomCatalogEdits` are migration inputs, not an additional active write protocol after activation. Keep their data read-only for rollback/audit during rollout. The console guide must state the supported new editable paths; arbitrary edits to retired legacy copies are not an active sync API.

## 2. Envelope, types and atomicity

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

## 3. LWW contract and clock limitations

- Use field-level LWW for independent scalar fields. Treat coherent structures as a unit: product category plus its category-dependent attributes; ordered photos; a cart's complete line set/quotes. Fitment/location sets each use one stamp. Do not merge individual photo positions or unrelated halves of a category change.
- Version tuple: `(editedAtMillis, counter, actorId, operationId)` in lexicographic order. Milliseconds/counter compare numerically; identifiers compare lexically. Same tuple plus different payload is operation-ID reuse and is rejected, not randomly resolved.
- Store the stamp at the **local edit commit**, once. Reconnect, retry, worker restart and server acknowledgment must not replace it with “now.”
- Persist last-issued clock state. Advance counter when the observed wall clock is equal/backward; use the last observed server-time offset for new online edits, never rewrite existing intent stamps. Reject/quarantine timestamps more than five minutes in the future relative to server receipt instead of letting a broken clock permanently win.
- Console edits use their Firestore event occurrence timestamp, not function execution time; on creates/updates retain Firestore update-time precision for deterministic event identity. Console deletions must use the event's occurrence time and durable event ID, not the old document's prior edit time. Test delayed delivery explicitly.
- This gives deterministic **recorded-edit-time** LWW. Absolute real-world order cannot be proven for two disconnected devices with bad clocks. Document that limit; do not promise impossible clock accuracy. A clock-error status must retain local work rather than discarding it.
- A newer local field remains visible over an older incoming field. A newer accepted remote field replaces an older local field even when some unrelated intent remains pending. “There is any pending product edit” is not grounds to suppress every incoming product field.
- Delete sets the deletion field with its own stamp. Ordinary edits never implicitly clear that field. Only an explicit, authorized newer `restore` can un-delete an identity. Do not resurrect deleted products when an old offline edit or an old backup reconnects.
- Equal titles are not identity collisions. Keep distinct stable product IDs; do not auto-deduplicate by title/SKU similarity. Structural uniqueness violations (for example normalized lookup names) are validation errors, not LWW merge conflicts.

## 4. Backend state transitions and console CRUD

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

## 5. Complete table coverage (36 current entity tables)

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

## 6. Room version 21 and local transactional boundaries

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

## 7. Shared carts and checkout ownership

Sharing carts introduces a new duplicate-sale risk that LWW cannot solve. Use these conservative rules for this feature:

- All checkout-authorized phones can see and edit the shared cart draft, with existing stale-draft handling and field/group LWW.
- Preserve the current checkout authority on the cart's **origin installation**. A remote phone sees the origin label and a clear read/edit-only checkout explanation; do not silently allow two phones to take cash for the same cart offline. Cross-phone checkout/ownership transfer is a separate business feature, not implied by replication.
- Keep stable `cartId` as the shared checkout/receipt deduplication key. Server checkout checks shared accepted cart version/line digest and origin authority before holds/commit. A competing edit after checkout is prepared must invalidate/reload the attempt, not sell an unseen cart version.
- Completion/discard is terminal and dominates later draft edits. Receipt commit and shared cart completion marker are atomic at the existing staged-checkout commit. An older offline draft cannot recreate the cart after sale/discard.
- Offline completion still requires the designated phone's allocation proof and allowance. Its pending immutable receipt remains durable, and later remote edits cannot overwrite the completed sale.
- A deleted product in an unfinished cart blocks checkout until the line is explicitly removed/replaced. Preserve the line for staff explanation, not silent deletion. In `Shop.saveCart`, parse a zero/removal before rejecting a deleted/archived product so staff can actually remove that line.

Document these constraints in the UI and ADR. Do not add a new lease/ownership-transfer system in this task. If checkout on a different phone is required, obtain a separate decision before extending the protocol.

## 8. Photos, permissions, lifecycle and background work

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


## Verification obligations

Compare the complete table policy with the exported [schema 20](../../app/schemas/com.nadim.bikepart.shop.ShopDatabase/20.json)
and registered entities in [ShopDatabase](../../app/src/main/java/com/nadim/bikepart/shop/ShopDatabase.kt).
A future table must fail coverage until explicitly classified; local-only tables
are deliberate policy, not missing replication. Verify the six proposed tables
separately after schema 21 is implemented. See [schema history](../../app/schemas/README.md).

Required integration cases include duplicate and reordered delivery, delayed
console deletion with every phone offline, old offline writes after newer
console edits, disjoint-field merge, clock skew/overflow, operation-ID reuse,
missing dependencies, incomplete manifests, private-query denial, revocation,
restore/account-generation races, terminal carts and origin-only checkout.
Stock, sale, allocation and receipt regressions must exercise the existing
transactional entry points. Pure comparator tests do not establish live sync.
A skipped emulator test or absent test class is not a pass. See the
[emulator guide](../../tools/firestore/README.md) for existing legacy checks;
these do not by themselves verify v2.
