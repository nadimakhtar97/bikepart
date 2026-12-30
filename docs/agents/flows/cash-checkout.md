# Cash checkout: cart to durable receipt

[Daily draft labels](../../daily-drafts.md) follow the cart UUID into the receipt.
The display ordinal never identifies a checkout or a stock operation.

**Entry point:** Open a saved cart, review cash and change, and complete the sale. See the [counter guide](../../cash-checkout.md) and [receipt boundary](../../sync/receipt-boundary.md) for more detail.

1. [CheckoutRoute](../../../app/src/main/java/com/nadim/bikepart/ui/checkout/CheckoutRoute.kt) and [ShopViewModel](../../../app/src/main/java/com/nadim/bikepart/ShopViewModel.kt) use the reviewed cart version and current cashier. [ShopRepository](../../../app/src/main/java/com/nadim/bikepart/ShopRepository.kt) checks the active shop and cart origin before choosing online checkout or the permitted offline path.
2. **Designated primary:** [PrimaryCheckoutClient](../../../app/src/main/java/com/nadim/bikepart/sync/PrimaryCheckoutClient.kt) and primary Room checkout validate current permissions, stock and authority. One transaction saves receipt, stock, cart completion and publication journal. Actual offline mode requires the verified local grant.
3. **Secondary:** sends a signed request to the reachable primary. Current connection is not independent stock authority. Pending/unknown results preserve the original draft, and only verified receipt evidence confirms the sale. Retry the same identity.

## Draft item editing

- The Plus control stops at the available on-hand pieces. Its ViewModel also
  checks current stock and the buffered quantity on every tap, so fast repeated
  taps cannot overshoot the displayed balance. A remote change can still race
  this check: the existing Room save validates the true balance transactionally.
- Each item has its own three-dot menu. **Remove product** removes all pieces of
  that one item from the draft, including an archived or deleted item. Minus
  still decreases one piece at a time; decreasing one to zero removes the line.
- Neither action deducts stock, changes the price on any other line, saves a
  receipt, or discards the draft. Removing the last item leaves the saved draft
  empty. Both actions use existing Checkout authorization and draft autosave;
  conflicts continue to use existing retry/reload handling.

Regression checks: `CartEditorStockUiTest` (360/412dp, both themes, 100/200%
text), `CartStockCapStaffWorkflowTest` (real MainActivity/Room, rapid taps,
unavailable lines, other quote/customer/stock, explicit stale retry), and
`CartWorkflowTest` (minus, cap and checkout path).

## Failure and retry

- A rejection before commit (invalid cash, stale cart, or shortage) must leave the cart recoverable and save no completed sale.
- When checkout is interrupted, look up the original cart/sale identity first. If Firestore already confirmed the sale but the UI did not show it, recover and apply the original receipt. Do not create a new sale or deduct stock twice.
- Preserve one Room transaction for the receipt, stock and cart completion. Keep recorded receipt line values immutable even if a product changes later.

## Optional receipt sharing (post-commit only)

Checkout can optionally open the customer's WhatsApp text composer when the
cashier confirms the customer's consent and the saved phone has an unambiguous
international number. Only a freshly committed explicit checkout is eligible.
`CheckoutCompletion.freshlyCommitted` excludes existing receipts and submitted
online attempts; `CheckoutReceiptShareEvents` is an in-memory non-replaying
signal, not a durable queue. Receipt observers, recovery, re-entry, and sync never
launch another app. Failure to render/open WhatsApp never changes the sale.

From the authorized receipt, manually open text or share a bounded PNG. The PNG
is constructed from immutable receipt-facing fields, not a UI screenshot. It
omits internal IDs, customer PII, buying costs and secrets; the exact phone is
used only in the targeted text-link recipient. Images are stored in a dedicated
private cache path (24-hour lazy pruning), transferred via FileProvider with a
temporary read-only grant. The image recipient is always selected and confirmed
by the cashier in the chosen app; no undocumented recipient extras or automatic
sending. Recheck current receipt authorization before launching, including after
image rendering. An unavailable WhatsApp never invokes a browser; another app
chooser is a separate explicit manual action.

## First checks

[CheckoutTest](../../../app/src/androidTest/java/com/nadim/bikepart/CheckoutTest.kt) covers local rollback, retry and a durable receipt; [CheckoutRepositoryTest](../../../app/src/androidTest/java/com/nadim/bikepart/CheckoutRepositoryTest.kt) covers online recovery via the repository; [PrimaryCheckoutLedgerTest](../../../app/src/androidTest/java/com/nadim/bikepart/PrimaryCheckoutLedgerTest.kt) covers durable primary publication and request recovery. [SharedCartCheckoutTest](../../../app/src/androidTest/java/com/nadim/bikepart/SharedCartCheckoutTest.kt) covers shared checkout. Before adding a duplicate test, check which failure boundary these already exercise. For a process-interruption test, restart after remote confirmation but before local receipt application, then verify one receipt, one deduction and no unfinished copy of the cart.

## Which test to rerun

| Change | Start with | What it checks |
| --- | --- | --- |
| Cash validation, stale draft or last piece | [`CheckoutTest`](../../../app/src/androidTest/java/com/nadim/bikepart/CheckoutTest.kt) | Isolated local rollback, checked amounts and competing drafts. |
| Cashier UI and lost acknowledgement | [`CheckoutWorkflowTest`](../../../app/src/androidTest/java/com/nadim/bikepart/CheckoutWorkflowTest.kt) | Recover the original receipt after local commit; no duplicate sale. |
| Primary offline checkout and local restart | [`PrimaryCheckoutLedgerTest`](../../../app/src/androidTest/java/com/nadim/bikepart/PrimaryCheckoutLedgerTest.kt) | Full verified stock, durable journal, atomic rollback and last-piece race. |
| Secondary pending, cancellation, unknown result | [`PrimaryCheckoutPendingUiTest`](../../../app/src/androidTest/java/com/nadim/bikepart/PrimaryCheckoutPendingUiTest.kt) | A pending request is not a receipt and uncertain/claimed work cannot be cancelled blindly. |
| Verified publication, secondary mediation or lost response | [`PrimaryCheckoutCallableEmulatorTest`](../../../app/src/androidTest/java/com/nadim/bikepart/sync/PrimaryCheckoutCallableEmulatorTest.kt) | Actual local Auth/Firestore/Functions signed protocol, original receipt and stock sequence, last-piece competition, restart and replacement. |
| Inactive shared runtime | [`CheckoutRepositoryTest`](../../../app/src/androidTest/java/com/nadim/bikepart/CheckoutRepositoryTest.kt) | No fallback to isolated local writes or retired checkout path. |

Use the [local emulator suite](../../../tools/firestore/README.md) and synthetic accounts. Record which point was interrupted; a UI lost-response test is not a physical process-death test. Hosted Staging and physical Samsung locked/idle acceptance remain separate.
