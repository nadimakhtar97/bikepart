# Current buying price and purchase history

## What went wrong

A fresh Admin phone reconstructs the catalog and accepted private price changes,
then imports confirmed stock history. Buying price had two writers: the accepted
private `productCosts-<id>` record and the old arrival receipt's unit cost.

For example, open 3 pieces at ₹100, receive 2 at ₹120, then edit the current
buying price to ₹180. Firestore had the current private price ₹180 and correct
arrival/opening records. Fresh setup applied ₹180 but then imported the ₹120
arrival and overwrote the current product row. After activation the stock was
still 5, opening history ₹100 and arrival history ₹120, but the product displayed
₹120 despite the accepted private price record remaining ₹180.

The same history-import function is also called when a live Admin receiver gets
a confirmed arrival later than the private price update.

## Invariant and fix

Current buying price comes from the accepted private product-cost projection,
including an explicitly accepted zero. Confirmed arrival receipts record their
own historical unit cost. They do not get to replace a newer or otherwise
accepted current private price. A deliberate local stock receive still sets the
current price and queues its private catalog change in the same local transaction.

Preserve the existing fallback only for a local product with **no accepted private
product-cost version**; do not infer absence from zero. This avoids silently
changing historical imported/older shops that still lack the separate private
current-price record. It is not a migration or permission expansion, and does
not invent missing cost evidence. The usual Admin-only private read and shared
stock rules are unchanged.

A history import still records each operation ID once, with its original quantity,
before/after balance and unit cost. The current stock balance is settled by the
existing confirmed stock heads; no stock adjustment is replayed twice. Opening
history, backup format, Room schema, and remote wire contracts are unchanged.

## Regression checks

- `LiveProductOutboundTest.freshAdminSetupKeepsNewerPrivateBuyingPriceAfterHistoricalArrival` uses the real local Firebase Functions and Android writers for opening, arrival and later price edit, then invokes production setup/restore activation.
- `LiveProductOutboundTest.delayedStockHistoryCannotReplaceAnAcceptedZeroBuyingPrice` lets a live receiver apply the accepted zero private price before starting its stock-history listener.
- `LivePrivateCostTest.oldHistoryWithoutAcceptedPrivateCostRetainsExistingFallback` pins the older/no-head fallback and receipt idempotency.

This prevents the replay error on future imports. It does not repair a device
that already has a stale product row and an already-advanced private cursor.
Do not silently rewrite existing device data; any repair/reconciliation needs
separate verified evidence and authorization.

## Verified result

On the prior app, the real synthetic fresh setup test failed with current price
₹120 instead of ₹180 after activation, and the independent late live listener test
failed with current ₹120 instead of accepted ₹0. On the fixed app, **10/10**
related API 37 Android tests passed using isolated Auth, Firestore and Functions
(Node 22.15.1). This includes both red-to-green paths, legacy fallback, role
restrictions, initial/opening-cost sync, and existing arrival/correction/sale
history idempotency. Debug/test/Offline Staging APK builds, all 146 JVM tests,
lint and diff checks passed. Actual hosted Connected Staging and physical devices
were not changed or tested.
