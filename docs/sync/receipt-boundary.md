# Checkout receipt boundary (v2)

There is exactly one authoritative local receipt engine (Room) and one immutable remote commit marker; there is no second, legacy receipt engine to replace.

> **Do not use the Firestore console to cancel a sale.** The app imports
> confirmed sales but does not undo local receipts or stock deductions when
> a sale document disappears. A phone that has not imported the sale can miss
> the receipt. The [catalog delete path](console-editing.md) is different and
> must not be used to change receipts.

## What v2 adds: the remote commit marker

For an online checkout under an active `sync/live` marker, v2 publishes the sale as
exactly one immutable Firestore document at `sales/<saleId>`:

- `StagedStockCheckout` first reads the sale document inside the checkout transaction
  and returns `Start.Committed` when it already exists
  ([StagedStockCheckout.kt](../../app/src/main/java/com/nadim/bikepart/sync/StagedStockCheckout.kt:121)).
- The commit transaction sets the sale once, with `outcome == "confirmed"`, the
  original `payloadJson`, `stockLines`, and receipt fields
  ([StagedStockCheckout.kt](../../app/src/main/java/com/nadim/bikepart/sync/StagedStockCheckout.kt:238),
  [StagedStockCheckout.kt](../../app/src/main/java/com/nadim/bikepart/sync/StagedStockCheckout.kt:261)).
- Rules constrain that document to the staged attempt's actor, dataset, fingerprint,
  stock lines, and receipt total
  ([firestore.rules](../../firestore.rules:565)). A replay therefore reuses the
  existing document instead of creating a second one.
- `StockSync.checkoutOnline` reads `sales/<cartId>` first and only prepares a new
  attempt when no sale exists
  ([StockSync.kt](../../app/src/main/java/com/nadim/bikepart/sync/StockSync.kt:468)).

This Firestore document is the remote commit/receipt marker and the v2 publication
record. It is not a second local receipt engine and it does not generate local receipt
rows.

## What remains authoritative locally: Room

The local receipt, sale lines, and stock deduction remain Room's responsibility in
`Shop.applyConfirmedSale`:

- It materializes `SaleRow`, `SaleLineRow`, and the resulting `BalanceRow` values
  ([Shop.kt](../../app/src/main/java/com/nadim/bikepart/shop/Shop.kt:1687),
  [Shop.kt](../../app/src/main/java/com/nadim/bikepart/shop/Shop.kt:1761)).
- It is idempotent: an existing local sale returns through the receipt/terminal path
  without inserting the sale or deducting stock again
  ([Shop.kt](../../app/src/main/java/com/nadim/bikepart/shop/Shop.kt:1728)).
- `closeSoldCart` deletes the open cart, writes the cart tombstone, and queues the
  terminal cart intent
  ([Shop.kt](../../app/src/main/java/com/nadim/bikepart/shop/Shop.kt:1675)).

v2 does not alter this local engine. The new emulator test verifies that the remote
marker and the local engine agree under an active fence.

## Attestation

`financial-regression` is attestable when both boundaries hold:

- Exactly one local receipt and one stock deduction survive retry, offline use, and
  process death. Existing evidence includes `CheckoutTest` and
  `SharedCartCheckoutTest`.
- Exactly one immutable `sales/<saleId>` document survives checkout replay and direct
  outbox re-upload under an active `sync/live` marker. The new
  `LiveSyncHistoryTest.activeMarkerCheckoutIsIdempotentAndBlocksStaleDraft` exercises
  this path and asserts the attempt carries the marker epoch/fence.

`carts` is attestable when, under an active marker:

- checkout queues exactly one terminal cart delete intent
  (`kind == "delete"`, `fields.terminal == true`, key `carts-<cartId>`) and removes the
  local cart ([LiveSyncWrites.kt](../../app/src/main/java/com/nadim/bikepart/shop/LiveSyncWrites.kt:14));
- a stale higher-stamp draft cannot recreate a cart that already has a sale receipt
  ([ApplyLiveRecords.kt](../../app/src/main/java/com/nadim/bikepart/shop/ApplyLiveRecords.kt:28));
- a locally foreign-origin cart is rejected before any attempt, sale, or stock write
  ([Carts.kt](../../app/src/main/java/com/nadim/bikepart/shop/Carts.kt:18)).

The new marker test also asserts the attempt document has the marker's
`lifecycleEpoch` and `lifecycleFence`, and the rules require an exact fence match
([LiveCheckoutFence.kt](../../app/src/main/java/com/nadim/bikepart/sync/LiveCheckoutFence.kt:4),
[firestore.rules](../../firestore.rules:375)). A wrong fence fails the checkout instead
of silently falling back to a no-marker path.

## Not covered

- Multi-device offline convergence and conflict resolution across several installations.
- Live deployment, rule activation, or migration of production shops.
- Google Drive backup/restore of v2 receipt or cart evidence.
- Hardware/USB printing and physical stock counts.
