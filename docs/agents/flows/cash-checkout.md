# Cash checkout: cart to durable receipt

**Entry point:** Open a saved cart, review cash and change, and complete the sale. See the [counter guide](../../cash-checkout.md) and [receipt boundary](../../sync/receipt-boundary.md) for more detail.

1. [CheckoutRoute](../../../app/src/main/java/com/nadim/bikepart/ui/checkout/CheckoutRoute.kt) and [ShopViewModel](../../../app/src/main/java/com/nadim/bikepart/ShopViewModel.kt) use the reviewed cart version and current cashier. [ShopRepository](../../../app/src/main/java/com/nadim/bikepart/ShopRepository.kt) checks the active shop and cart origin before choosing online checkout or the permitted offline path.
2. **Online:** [StockSync.checkoutOnline](../../../app/src/main/java/com/nadim/bikepart/sync/StockSync.kt) first checks `sales/{cartId}` for a confirmed remote sale. If none exists, the app records an attempt, then [StagedStockCheckout](../../../app/src/main/java/com/nadim/bikepart/sync/StagedStockCheckout.kt) confirms it against shared stock. [Shop.applyConfirmedSale](../../../app/src/main/java/com/nadim/bikepart/shop/Shop.kt) applies that receipt to Room and settles stock and the cart.
3. **Offline:** For a shared shop the phone may sell only from its assigned offline stock. `Shop.checkoutOffline` saves the sale, adjusts local stock, completes the cart and queues the publication together in Room. The queue uses the same sale identity to reconcile after reconnect. The app does not silently switch a pending online attempt into a second offline sale.

## Failure and retry

- A rejection before commit (invalid cash, stale cart, or shortage) must leave the cart recoverable and save no completed sale.
- When checkout is interrupted, look up the original cart/sale identity first. If Firestore already confirmed the sale but the UI did not show it, recover and apply the original receipt. Do not create a new sale or deduct stock twice.
- Preserve one Room transaction for the receipt, stock and cart completion. Keep recorded receipt line values immutable even if a product changes later.

## Which test to rerun

| If you change… | Start with… | What it checks |
| --- | --- | --- |
| Cash input, change, or last-piece stock checks | [`CheckoutTest`](../../../app/src/androidTest/java/com/nadim/bikepart/CheckoutTest.kt) | Rejects blank, negative, fractional, too-large and short cash without changing the cart. Also checks stale carts, stock shortages, exact cash, zero-priced goods and maximum valid cash. |
| Cashier feedback or reopening a saved receipt | [`CheckoutWorkflowTest`](../../../app/src/androidTest/java/com/nadim/bikepart/CheckoutWorkflowTest.kt) | Shows short-cash feedback, sets zero change for exact cash, saves the sale, and reopens the same historical receipt. Also simulates losing the UI response **after** the local write committed. |
| Switching between online and offline checkout | [`CheckoutRepositoryTest`](../../../app/src/androidTest/java/com/nadim/bikepart/CheckoutRepositoryTest.kt) | Simulates losing connectivity with an online attempt pending, checks that the app does not make a second offline sale, and retries online. |
| Reopening Room with a pending checkout | [`StockSyncOutboxTest`](../../../app/src/androidTest/java/com/nadim/bikepart/StockSyncOutboxTest.kt) | Reopens the database with the original attempt still pending. Applying the same fixture confirmation twice leaves one receipt identity, one deduction, no cart and no queued attempt. |
| Retry against Firestore with an active sync marker | [`LiveSyncHistoryTest`](../../../app/src/androidTest/java/com/nadim/bikepart/LiveSyncHistoryTest.kt) | Uses the local Firestore emulator to confirm and replay the same sale. Remote and local stock are deducted once, and a stale draft does not reopen the sold cart. This case reopens Room **after** local commit. |

For [#186](https://github.com/nadimakhtar97/bikepart/issues/186), keep the remaining interruption check separate: a real emulator confirmation, then interruption **before** applying it to Room, then reopen and retry the same cart. Verify the original receipt, one deduction on each side, and no remaining cart or pending attempt. A local lost-response test or replay after a completed Room write doesn't cover that window.

Use the [device test setup](../../../SETUP.md#device-tests) for the Android test classes and the [live sync emulator walkthrough](../../../tools/firestore/README.md#step-by-step-stock-sync-check) for the Firestore case. Use sample data only. Building the test APK is not the same as running these cases.
