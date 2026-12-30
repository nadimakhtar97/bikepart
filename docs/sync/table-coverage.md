# Table coverage matrix

This matrix grades every Room table in schema 1 (exported at
`app/schemas/com.nadim.bikepart.shop.ShopDatabase/1.json`) into exactly one live-sync
bucket and records which v2 apply and publish adapters serve the replicated families.
It is a policy/coverage classification, not a behavioural proof: passing the gate means
every table is classified and every v2-claimed family names real adapters and a record
type accepted by the wire vocabulary, not that each family's convergence, ordering or
failure behaviour has been exercised.

## Bucket definitions

- **v2-replicated** - table content is projected from a v2 audience record (apply
  adapter) and/or published as one (publish adapter). The record type must exist in the
  v2 wire vocabulary (`requireLiveRecordKey`).
- **contact-replicated** - distinct checkout-private contact projection, not the catalog v2 vocabulary.
- **local-only** - never crosses the wire in either direction (queues, cursors, clocks,
  checkpoints, local sequence/enrollment state, locally derived evidence, append-only
  local history with no v2 record type).
- **legacy-immutable** - replicated only by the pre-v2 legacy stock/receipt protocol,
  whose remote copies are immutable receipts/markers; the local Room row is the
  authoritative history and no v2 LWW record type edits it.

## Matrix

| Table | Bucket | v2 record type | Audience | Apply adapter | Publish adapter | Notes |
|---|---|---|---|---|---|---|
| `customer_contacts` | contact-replicated | `customerContacts-*` | checkout-private | `applyCustomerContacts` | `drain` | Completed-sale contact projection; independent field evidence. |
| `customer_contact_outbox` | local-only | — | — | — | — | Completed-sale publication journal, never portable. |
| `attribute_options` | v2-replicated | `options-*` | public | `projectLiveRecords` | `queueLiveProductEdit` | Option definitions owned by an attribute; retired travels. |
| `attribute_values` | v2-replicated | `products-*` | public | `projectLiveRecords` | `queueLiveProductEdit` | Rows rebuilt by liveGroupRows from a product's attribute group and history. |
| `balances` | legacy-immutable | — | — | — | — | onHand projection of immutable stockOperations and stockCheckoutAttempts; inbound via Shop.applyConfirmedStock to applyConfirmedStockProjection; no v2 record type. |
| `barcode_aliases` | v2-replicated | `aliases-*` | public | `projectLiveRecords` | `queueLiveProductEdit` | Current target per namespace and code. |
| `barcode_assignments` | local-only | — | — | — | — | Append-only local alias history (revision plus previous target); never published. |
| `cart_lines` | v2-replicated | `carts-*` | cart | `applyLiveCartRecords` | `queueLiveCartEdit` | Line group inside the cart aggregate. |
| `cart_sequence` | local-only | — | — | — | — | Per-origin local cart-number sequence. |
| `carts` | v2-replicated | `carts-*` | cart | `applyLiveCartRecords` | `queueLiveCartEdit` | Header plus lines aggregate; terminal delete intent queued by Shop.closeSoldCart. |
| `draft_numbers` | legacy-immutable | — | — | — | — | Local daily sequence and optional immutable receipt display label; no v2 cart record or independent wire table. |
| `categories` | v2-replicated | `categories-*` | public | `projectLiveRecords` | `queueLiveProductEdit` | Name and position plus soft-delete tombstone. |
| `category_attributes` | v2-replicated | `attributes-*` | public | `projectLiveRecords` | `queueLiveProductEdit` | Definition plus owner (category or product). |
| `live_record_versions` | local-only | — | — | — | — | Applied v2 evidence and tombstones used for LWW merging; derived, never published. |
| `live_sync_checkpoints` | local-only | — | — | — | — | Applied-revision cursor per audience. |
| `live_sync_clock` | local-only | — | — | — | — | Local edit clock (deviceId/counter/offset). |
| `live_sync_enrollments` | local-only | — | — | — | — | Local enrollment binding. |
| `live_sync_errors` | local-only | — | — | — | — | Local retry/error ledger. |
| `live_sync_inbox` | local-only | — | — | — | — | Inbound dedupe ledger. |
| `live_sync_outbox` | local-only | — | — | — | — | Staged v2 intents awaiting upload. |
| `member_profiles` | local-only | — | — | — | — | Local mirror of the signed-in member profile; never crosses the wire. |
| `motorcycle_makes` | v2-replicated | `makes-*` | public | `projectLiveRecords` | `queueLiveProductEdit` | Name plus retired. |
| `motorcycle_models` | v2-replicated | `models-*` | public | `projectLiveRecords` | `queueLiveProductEdit` | Name plus retired plus make dependency. |
| `primary_activation_pending` | local-only | — | — | — | — | Exact durable pre-activation challenge; never portable or publishable. |
| `primary_local_authority` | local-only | — | — | — | — | Verified primary installation/epoch and sequence high-water marks; never portable. |
| `primary_stock_ledger` | local-only | — | — | — | — | Durable primary-only signed operation journal, not a v2 LWW table or portable authority. |
| `secondary_checkout_requests` | local-only | — | — | — | — | Device-bound request intent, claim and exact verified outcome; never portable or rebound to another actor. |
| `secondary_stock_requests` | local-only | — | — | — | — | Device-bound stock command intent, claim and verified outcome; never portable or rebound. |
| `primary_stock_projection` | local-only | — | — | — | — | Last verified primary-epoch stock projection per product, never portable authority. |
| `primary_stock_projection_cursor` | local-only | — | — | — | — | Atomically applied follower sequence for the active authority epoch. |
| `primary_stock_snapshot_progress` | local-only | — | — | — | — | Resumable fresh-follower stock snapshot progress and sequence handoff. |
| `primary_history_cursor` | local-only | — | — | — | — | Permission-scoped verified history progress, independent of current stock. |
| `workspace_access_proof` | local-only | — | — | — | — | Exact server-verified grant and identity for this Room generation; never portable. |
| `offline_allocations` | local-only | — | — | — | — | Local projection of the server allocation. |
| `offline_sale_queue` | local-only | — | — | — | — | Offline sale queue drained by the legacy stock outbox. |
| `online_checkout_receipts` | local-only | — | — | — | — | Local online-receipt ledger. |
| `opening_stock` | v2-replicated | `openingCosts-*` | private | `applyLiveOpeningCost` | `queueLiveProductEdit` | Quantity and time arrive once through public stockInitializations; immutable Admin-only historical buying cost is bound to that accepted opening. |
| `product_fitments` | v2-replicated | `products-*` | public | `projectLiveRecords` | `queueLiveProductEdit` | Model ids inside the product record. |
| `product_locations` | v2-replicated | `products-*` | public | `projectLiveRecords` | `queueLiveProductEdit` | Location ids inside the product record. |
| `product_photo_sync` | local-only | — | — | — | — | Legacy Drive photo manifest bookkeeping (version/operationId/uploads). |
| `managed_photo_state` | local-only | — | — | — | — | Installation-local verified managed mode and separate photo cursor. |
| `managed_photo_pending` | local-only | — | — | — | — | Durable ordered edit intent, actor, epoch and recorded stamp. |
| `managed_photo_accepted` | local-only | — | — | — | — | Accepted managed photo head evidence for local projection; portable product refs/blobs stay in product_photos. |
| `product_photos` | v2-replicated | `productPhotos-*` | private | `applyLivePrivatePhotos` | `publishProductPhotosHead` | Private manifest of fileId/sha276/sizeBytes; blob verified before the row is replaced. |
| `product_templates` | v2-replicated | `templates-*` | public | `projectLiveRecords` | `queueLiveProductEdit` | Catalog JSON plus retired. |
| `products` | v2-replicated | `products-*` + `productCosts-*` | public + private | `projectLiveRecords` + `applyLivePrivateCost` | `queueLiveProductEdit` | Scalars and category graph are public; buyingPrice is a private record. |
| `sale_lines` | legacy-immutable | — | — | — | — | Part of the Room-authoritative receipt; sales/<cartId> is an immutable remote marker. |
| `sales` | legacy-immutable | — | — | — | — | Room receipt engine is authoritative; v2 adds one immutable sales/<cartId> commit marker. |
| `shop_state` | local-only | — | — | — | — | Local dataset/revision state. |
| `stock_arrivals` | legacy-immutable | — | — | — | — | Append-only arrival receipts plus immutable stockOperations. |
| `stock_corrections` | legacy-immutable | — | — | — | — | Append-only correction receipts plus immutable stockOperations. |
| `stock_sync_heads` | local-only | — | — | — | — | Last applied legacy stock head per product. |
| `stock_sync_outbox` | local-only | — | — | — | — | Legacy stock upload queue. |
| `storage_locations` | v2-replicated | `locations-*` | public | `projectLiveRecords` | `queueLiveProductEdit` | Name plus retired. |

## Adapter anchors

| Symbol | Anchor |
|---|---|
| `APPLY-CATALOG` | `app/src/main/java/com/nadim/bikepart/shop/ApplyLiveRecords.kt:173` |
| `APPLY-CART` | `app/src/main/java/com/nadim/bikepart/shop/ApplyLiveRecords.kt:22` |
| `APPLY-COST` | `app/src/main/java/com/nadim/bikepart/shop/ApplyLiveRecords.kt:110` |
| `APPLY-PHOTOS` | `app/src/main/java/com/nadim/bikepart/shop/ApplyLiveRecords.kt:128` |
| `PUB-CATALOG` | `app/src/main/java/com/nadim/bikepart/shop/LiveSyncWrites.kt:81` |
| `PUB-CART` | `app/src/main/java/com/nadim/bikepart/shop/LiveSyncWrites.kt:14` |
| `PUB-PHOTOS` | `app/src/main/java/com/nadim/bikepart/shop/Shop.kt:209` |
| `requireLiveRecordKey` | `app/src/main/java/com/nadim/bikepart/sync/LiveRecordWire.kt:117` |
| `ShopDao.applyLiveRecords` | `app/src/main/java/com/nadim/bikepart/shop/ApplyLiveRecords.kt:10` |

## Counts

| Bucket | Tables |
|---|---|
| v2-replicated | 16 |
| legacy-immutable | 6 |
| local-only | 31 |
| contact-replicated | 1 |
| Total | 54 |

## What the automated gate checks

The JVM test `LiveTableCoverageTest` fails when:

1. The schema's tables are not exactly the 54 classified tables (an unclassified table or
   a stale matrix row is reported).
2. A v2-replicated row names a record type that the v2 wire vocabulary does not accept,
   or names an apply/publish adapter method that cannot be found in the compiled class or
   its source declaration.
3. The documentation matrix drifts from the code-backed matrix in table set, bucket,
   record types, audience or adapter method names, or the Counts table stops showing
   16 / 6 / 31 / 1 / 54.

## Is `table-coverage` attestable?

Yes, but only for the narrow claim that every Room table in schema 1 carries exactly one
explicit classification and that every v2-claimed family names an apply and a publish
adapter which the test verifies exists and whose record type is in the v2 wire vocabulary.
It does not prove per-family behaviour: convergence, ordering, retries, permission changes,
deletion and other per-family semantics are covered by their own tests. It also does not
attest deployment, multi-device convergence, backend activation or Drive restore.

The checklist key is described in [rollout-manifest-template.md](rollout-manifest-template.md) as "every table classified, unclassified fails, both directions"; that is a one-line acceptance criterion, not a table list of its own. This page is the matrix and `LiveTableCoverageTest` is the gate. Read literally, this matrix
satisfies all three at adapter-presence level: the 54 tables are enumerated from the
exported schema and each is classified, an unclassified or stale table fails
`everySchemaTableIsClassified`, and every replicated family names a real apply *and* publish
adapter which `everyV2FamilyHasVerifiedApplyAndPublishAdapters` resolves in compiled code or
its source declaration. "Both directions" is therefore attested as presence and vocabulary,
not as exercised bidirectional convergence - that per-family behaviour belongs to the family
tests named in the anchors and their own cards.

## Reconciliation with docs/sync/implementation-status.md

- Added an "Implemented and exercised" bullet naming this matrix and the JVM gate, with
  the current 54-table classification and the classification-only scope.
- Replaced the "shared cart aggregates" item in "Still required before claiming the plan
  complete" with the implemented and emulator-exercised marker-ACTIVE path and its
  remaining multi-device/deployed-rules/UI limits.
- Replaced the "account-setup Drive authorization" item with the implemented private
  productPhotos LWW, outbound publication and verified inbound caching, keeping account
  setup, silent authorized startup and status/UI replacement as the remaining limits.
