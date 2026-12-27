# Cash checkout: cart to durable receipt

[Daily draft labels](../../daily-drafts.md) follow the cart UUID into the receipt.
The display ordinal never identifies a checkout or a stock operation.

**Entry point:** Open a saved cart, review cash and change, and complete the sale. See the [counter guide](../../cash-checkout.md) and [receipt boundary](../../sync/receipt-boundary.md) for more detail.

1. [CheckoutRoute](../../../app/src/main/java/com/nadim/bikepart/ui/checkout/CheckoutRoute.kt) and [ShopViewModel](../../../app/src/main/java/com/nadim/bikepart/ShopViewModel.kt) use the reviewed cart version and current cashier. [ShopRepository](../../../app/src/main/java/com/nadim/bikepart/ShopRepository.kt) checks the active shop and cart origin before choosing online checkout or the permitted offline path.
2. **Online:** [StockSync.checkoutOnline](../../../app/src/main/java/com/nadim/bikepart/sync/StockSync.kt) first checks `sales/{cartId}` for a confirmed remote sale. If none exists, the app records an attempt, then [StagedStockCheckout](../../../app/src/main/java/com/nadim/bikepart/sync/StagedStockCheckout.kt) confirms it against shared stock. [Shop.applyConfirmedSale](../../../app/src/main/java/com/nadim/bikepart/shop/Shop.kt) applies that receipt to Room and settles stock and the cart.
3. **Offline:** For a shared shop the phone may sell only from its assigned offline stock. `Shop.checkoutOffline` saves the sale, adjusts local stock, completes the cart and queues the publication together in Room. The queue uses the same sale identity to reconcile after reconnect. The app does not silently switch a pending online attempt into a second offline sale.

## Failure and retry

- A rejection before commit (invalid cash, stale cart, or shortage) must leave the cart recoverable and save no completed sale.
- When checkout is interrupted, look up the original cart/sale identity first. If Firestore already confirmed the sale but the UI did not show it, recover and apply the original receipt. Do not create a new sale or deduct stock twice.
- Preserve one Room transaction for the receipt, stock and cart completion. Keep recorded receipt line values immutable even if a product changes later.

## First checks

[CheckoutTest](../../../app/src/androidTest/java/com/nadim/bikepart/CheckoutTest.kt) covers local rollback, retry and a durable receipt; [CheckoutRepositoryTest](../../../app/src/androidTest/java/com/nadim/bikepart/CheckoutRepositoryTest.kt) covers online recovery via the repository; [StockSyncOutboxTest](../../../app/src/androidTest/java/com/nadim/bikepart/StockSyncOutboxTest.kt) covers an unconfirmed online attempt surviving reopen. [SharedCartCheckoutTest](../../../app/src/androidTest/java/com/nadim/bikepart/SharedCartCheckoutTest.kt) covers shared checkout. Before adding a duplicate test, check which failure boundary these already exercise. For a process-interruption test, restart after remote confirmation but before local receipt application, then verify one receipt, one deduction and no unfinished copy of the cart.
