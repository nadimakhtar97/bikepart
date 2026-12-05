# BikePart Upgrade Architecture: Sync, LWW, Permissions, and Offline Backup

This document records the architecture contracts verified before modifying BikePart's Room schema, Firebase sync layer, Firestore rules, backup/restore pipeline, and Jetpack Compose UI.

## 1. Room Table & Screen Sync Audit

BikePart keeps Room (`ShopDatabase`, schema version **21**) as the single source of truth for every screen. Firestore listeners apply confirmed updates directly into Room inside `activeTransaction`, causing `Shop.snapshots` and Paging/Flow queries to emit automatically without manual refresh.

### 1.1 Business Tables (`LocalBackup.businessTables` — 26 tables)

| Room Table | Classification | Sync Path | Notes |
| --- | --- | --- | --- |
| `categories` | Shared shop catalog | `RoomCatalogSync` / `RoomCatalogEdits` | LWW on mutable `name` when distinct normalized name |
| `suppliers` *(new v21)* | Shared shop catalog | `RoomCatalogSync` / `RoomCatalogEdits` | Supplier master (`id`, `name`, `contact`, `notes`, `retired`) |
| `products` | Shared shop catalog + private cost | `RoomCatalogSync` / `RoomCatalogEdits` + `StockSync` | Shared: `sku`, `title`, `categoryId`, `description`, `priceRupees`, `unitOfMeasure`, `lowStockThreshold`, `supplierId`, `supplierPartNumber`, `archived`. Device/Admin-private: `buyingPriceRupees` |
| `balances` | Derived + Shared stock head | `StockSync` (`stockBalances`) | Derived locally on standalone shops; driven by confirmed stock heads + local outbox when synced |
| `opening_stock` | Shared opening baseline (quantity) | `RoomCatalogSync` + `StockSync` init | Opening `buyingPriceRupees` remains Admin-private |
| `shop_state` | Mixed: Shared `datasetId` + Device prefs | `RoomCatalogSync` (`datasetId`) | `appearance`, `labelMedia`, `labelCopies` are device-local; `revision` is monotonic local log |
| `category_attributes` | Shared shop catalog | `RoomCatalogSync` / `RoomCatalogEdits` | Supports custom & shared definitions; incompatible type changes require replacement |
| `attribute_options` | Shared shop catalog | `RoomCatalogSync` / `RoomCatalogEdits` | Choice options scoped by definition |
| `attribute_values` | Shared shop catalog | `RoomCatalogSync` / `RoomCatalogEdits` | Historical values retained when product category changes |
| `motorcycle_makes` | Shared shop catalog | `RoomCatalogSync` / `RoomCatalogEdits` | Shared fitment taxonomy |
| `motorcycle_models` | Shared shop catalog | `RoomCatalogSync` / `RoomCatalogEdits` | Shared fitment taxonomy scoped by make |
| `storage_locations` | Shared shop catalog | `RoomCatalogSync` / `RoomCatalogEdits` | Shared shop bin/shelf names |
| `product_fitments` | Shared shop catalog | `RoomCatalogSync` / `RoomCatalogEdits` | LWW on concurrent non-conflicting edits |
| `product_locations` | Shared shop catalog | `RoomCatalogSync` / `RoomCatalogEdits` | LWW on concurrent non-conflicting edits |
| `product_photos` | Shared Admin-only encrypted metadata | `PrivateProductPhotoSync` + Drive | Public catalog omits photos (`photo = null`) |
| `product_templates` | Shared shop catalog | `RoomCatalogSync` / `RoomCatalogEdits` | Reusable drafts without SKU or stock |
| `stock_arrivals` | Shared stock operations | `StockSync` (`stockOperations`) | Idempotent by `operationId`; `unitCostRupees` omitted for non-Admin |
| `stock_corrections` | Shared stock operations | `StockSync` (`stockOperations`) | Idempotent by `operationId` |
| `carts` | Local POS + checkout hold at checkout | Local POS / `StockSync` on checkout | Active drafts remain fast offline until cash checkout |
| `cart_lines` | Local POS | Local POS | Repriced automatically when `sellingPrice` updates |
| `cart_sequence` | Local monotonic cart counter | Local POS | Prevents cart number reuse |
| `sales` | Shared sales ledger | `StockSync` (`sales`) | Idempotent by `cartId` / `saleId` |
| `sale_lines` | Shared sales ledger | `StockSync` (`sales`) | Immutable snapshot including fitment, price, and stock movement |
| `barcode_aliases` | Shared shop catalog | `RoomCatalogSync` / `RoomCatalogEdits` | External barcode -> product/template mapping |
| `barcode_assignments` | Local/Derived audit log | Derived on `linkBarcode` & catalog apply | Immutable assignment history |
| `catalog_stock_confirmations` | Sync reconciliation checkpoint | `Shop.applyConfirmedCatalog` | Preserves balance continuity across seed resets |

### 1.2 Device & Sync-Internal Tables (`LocalBackup.deviceTables` — 12 tables, excluded from portable backup & wiped on restore)

- `catalog_mutations`, `catalog_lww_state` *(new v21)*, `catalog_sync_outbox`, `catalog_confirmed_prices`, `catalog_receive_checkpoint`, `catalog_confirmed_aliases`, `product_photo_sync`, `stock_sync_outbox`, `stock_sync_heads`, `offline_allocations`, `offline_sale_queue`, `online_checkout_receipts`.
- Device-local onboarding profile (`bikepart_onboarding` SharedPreferences) and verified membership cache (`bikepart_verified_memberships`) live outside `businessTables` so personal user info stays on-device while shared shop business records stay portable.

### 1.3 Screen Observability Verification

Every screen (`Home`, `Stock`, `CatalogSearch`, `Detail`, `Edit`, `Carts`, `Cart`, `Sales`, `Receipt`, `ReceiveProducts`, `Templates`, `Categories`, `FindingLookups`, `CatalogSync`) consumes `ShopViewModel.state`, `ShopViewModel.salesReadSession`, `ShopViewModel.stockHistory`, `ShopViewModel.barcodeHistory`, or Room invalidation flows directly. Sync writers commit inside `database.withTransaction`, incrementing `shop_state.revision` or triggering Room `InvalidationTracker`, so remote updates appear live without manual refresh.

---

## 2. Deterministic Last Write Wins (LWW) & Idempotency

### 2.1 Stamp & Tie-Breaker Order

Each mutable field mutation records an LWW stamp `(updatedAtMillis: Long, actorUid: String, operationId: String)`:
1. Higher `updatedAtMillis` wins.
2. Exact millisecond ties resolve by lexicographically greater `actorUid`.
3. Same-actor ties resolve by lexicographically greater `operationId` (UUID string).

Field stamps are persisted in `catalog_lww_state` (`recordKey`, `fieldName`, `updatedAtMillis`, `actorUid`, `operationId`) and attached under optional `"_lww"` metadata in catalog overlay records (`roomCatalogEdits/{generation}/records/{key}`).

### 2.2 Eligible LWW Fields vs Conflict-Reviewed Edits

- **Resolved deterministically by LWW (zero manual conflict pause):**
  - `products-*`: `title`, `description`, `unitOfMeasure`, `lowStockThreshold`, `supplierId`, `supplierPartNumber`, `locations`, `models`, and non-structural `values` (when category matches).
  - `suppliers-*`: `name` (when normalized name remains unique), `contact`, `notes`, `retired`.
  - `categories-*`, `makes-*`, `models-*`, `locations-*`, `options-*`, `attributes-*` (name / `retired` where uniqueness & parent references hold).
- **Retained for explicit review / guardrails (never silently overwritten):**
  - Duplicate new product creation with matching category + normalized title (`POSSIBLE_DUPLICATE`).
  - Concurrent `categoryId` change conflicting with attribute value edits on another category.
  - Selling-price updates (`priceVersion` / `baseSellingPriceOperationId` concurrency guard).
  - Archiving a product that holds non-zero stock or unfinished cart lines (`!archived || quantity == 0`).
  - Duplicate normalized lookup names or missing referenced parent/supplier IDs.

### 2.3 Deletions & Stock Idempotency

- **Soft retirement instead of hard delete:** Products (`archived`), Suppliers (`retired`), Makes, Models, Locations, Templates, Attributes, and Options are never deleted once created so historical receipts, arrivals, and corrections remain valid. Unarchival is disallowed once archived unless stock is 0; supplier retirement blocks new assignment while keeping existing historical product links intact.
- **Stock & Checkout idempotency:** `receiveStock` and `correctStock` key Firestore `stockOperations/{operationId}` and Room primary keys by `operationId`; retries with identical payload return `Confirmed` idempotently while payload reuse fails validation. Online & offline cash checkouts key `sales/{cartId}` / `sales/{saleId}` by deterministic receipt identity and verify `beforeBalance` -> `resultBalance` inside Firestore transactions so retries never duplicate receipts or drop stock movements.

---

## 3. Role Scope & Permission Matrix (Admin, Owner, Staff)

### 3.1 Roles and Account Mapping

- **Admin (`role = "admin"`):** Shop administrator. Full access including private buying prices (`buyingPriceRupees`, `unitCostRupees`), product photos, staff permission grants, conflict review resolution, backup/restore, and developer tools.
- **Owner (`role = "owner"`):** Co-owner / counter manager. Always granted `checkout` by role definition (`firestore.rules` + `ShopMembership.allows`), plus configurable `editProducts`, `receiveStock`, `correctStock`, `readSales` grants. Cannot read/write private buying costs, Drive backup config, or member grants unless promoted via IAM Admin role.
- **Staff (`role = "staff"`):** Strictly scoped by explicit `permissions` list (`editProducts`, `receiveStock`, `correctStock`, `checkout`, `readSales`). Never sees private buying costs, Drive/local backup & restore controls, or member management.
- **Unlinked Local-Offline User (`auth.currentUser == null`, onboarding offline mode):** Granted local standalone `ShopMembership("local-offline", ShopRole.Admin, all)` in memory ONLY while no Firebase user is signed in (`DefaultShopSession.outboxActor() == null`). As soon as a user signs in with Google, server membership (`shops/{shopId}/members/{uid}`) governs access strictly (`Missing`/`Failed` never falls back to local Admin).

### 3.2 Action x Role Permission Matrix

| Capability / Action | Admin | Owner | Staff | Firestore & App Enforcement |
| --- | --- | --- | --- | --- |
| View catalog, stock levels, locations, suppliers | Yes | Yes | Yes | `activeMember(shopId)` |
| Create/Edit products, suppliers, categories, attributes | Yes | If `editProducts` | If `editProducts` | `hasPermission(shopId, 'editProducts')` + `ShopViewModel` |
| View/Edit private buying cost & product photos | Yes | No | No | `visibleTo()` strips cost & photos; `ShopViewModel` guards reads |
| Record stock arrivals | Yes | If `receiveStock` | If `receiveStock` | `hasPermission(shopId, 'receiveStock')`; cost omitted if non-Admin |
| Record stock corrections | Yes | If `correctStock` | If `correctStock` | `hasPermission(shopId, 'correctStock')` |
| Create/edit carts & complete cash checkout | Yes | Yes | If `checkout` | `hasPermission(shopId, 'checkout')` |
| View full sales history & other cashiers' receipts | Yes | If `readSales` | If `readSales` | `sales` query & `SalesReadSession` gated by `ReadSales` |
| Manage staff/owner roles & active flags | Yes | No | No | `admin(shopId)` + `request.auth.uid != uid` in `firestore.rules` |
| Resolve catalog/offline-sale conflict reviews | Yes | No | No | `admin(shopId)` |
| Capture/Export Local Backup & Drive Backup | Yes | No | No | `Screen.Backups` & `ShopViewModel` Admin guard |
| Validate/Preview & Activate Restore | Yes | No | No | `Screen.Backups` & `ShopViewModel` Admin guard |

### 3.3 Offline Revocation Handling

When a member queues edits or stock operations offline and an Admin revokes their `active` flag or specific permission before reconnect:
1. `OutboxSyncCoordinator` / `RoomCatalogEdits` / `StockOutboxDrain` re-verify server membership (`verifyOutboxMembership`).
2. Denied queued mutations are marked `CATALOG_PERMISSION_REVOKED` (or stock conflict `"permission-revoked"` / `"permission-denied"`) instead of being dropped silently or crashing the sync loop.
3. The live Sync Status banner surfaces `"Access revoked — contact shop Admin"`, blocking further unauthorized sync writes while preserving the device's completed receipt/audit trail intact. If re-granted later, `retryCatalogMutations` / `retryStockChange` resumes drained items cleanly.

---

## 4. Offline Local Backup & Restore Contract

- **Separate from Live Sync & Drive:** Local ZIP export (`CreateDocument`) and local ZIP import/restore (`OpenDocument`) run 100% offline via SAF without Google Drive or Firebase network calls.
- **Supported Versions:** Portable `FORMAT_VERSION = 1` envelopes containing Room schemas `1..7` and `18..21` (migrated forward through `ShopSchemaMigration` up to `SHOP_SCHEMA_VERSION = 21`).
- **Pre-Mutation Validation:** `RestoreValidation.prepare` verifies ZIP structure, `manifest.json` completeness, per-file SHA-256 checksums & sizes, `schema.json` `roomIdentity`, every declared column/PK/FK, domain invariants (suppliers, product SKU/units/thresholds, balances vs movement ledger reconciliation, sales totals, carts, templates, aliases, and photo blobs) inside an isolated temporary folder before touching the active database.
- **Explicit Preview & Confirmation:** `BackupsRoute` renders the staged `RestorePreviewSummary` (dataset ID, revision, captured timestamp, supplier/product/stock unit/cart/sale/photo counts + warnings when local outbox has pending mutations or when restoring into an active shared shop dataset) and requires confirmation in a modal dialog before calling atomic `Shop.activateRestore(staged, confirmed = true)`.
- **Atomic Swap & Post-Restore Sync Safety:** `ShopStorage.activate` saves a verified pre-restore local recovery ZIP, checkpoints the staged DB, stages attachments, writes an `AtomicFile` journal (`active.json`), and swaps storage generation atomically. All 12 `deviceTables` (`catalog_mutations`, `stock_sync_outbox`, `offline_sale_queue`, `catalog_receive_checkpoint`, etc.) remain clean in the restored generation so stale pre-restore outbox writes can never silently upload onto Firestore upon reconnect.
