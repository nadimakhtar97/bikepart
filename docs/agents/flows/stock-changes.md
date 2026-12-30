# Stock changes: counter to confirmed balance

**Entry point:** From Stock, open a product and record an arrival, physical count, damage, or loss. The [counter guide](../../stock-corrections-validation.md) is for shop staff; this map is for changing the code.

| Step | Where to start |
| --- | --- |
| Accept the form | [ShopViewModel](../../../app/src/main/java/com/nadim/bikepart/ShopViewModel.kt) checks the current access and submits the action to Shop. |
| Save to Room | [Shop](../../../app/src/main/java/com/nadim/bikepart/shop/Shop.kt): Primary receive and correction routes use the balance inside the transaction. The ledger entry, balance, business revision, and any queued sync operation are saved together. A count sets the total; damage/loss subtracts a quantity. An unchanged count still records the check. |
| Send and reconcile | [PrimaryCheckoutClient](../../../app/src/main/java/com/nadim/bikepart/sync/PrimaryCheckoutClient.kt) publishes the signed ordered journal. Secondary authorized requests wait for the primary; followers apply verified absolute stock/history pages. Direct raw stock writes are denied. |

## Failure and retry

- A saved Room edit can be visible before Firestore confirms it. After restart or reconnect, resume the queued operation with the same ID; do not ask the user to enter the movement again.
- A conflict is not a successful confirmation. Display it for review rather than silently overwriting current shop stock. Incoming confirmed stock must not erase still-pending local changes.
- A stock reduction can affect an unfinished cart. Stock eligibility is checked again at checkout; a cart is not a stock reservation.

## First checks

Use a sample part with 10 pieces. Record a physical count of 8, reopen, and check the history and balance. Retry the same operation and verify there is still just one correction. Start with [StockCorrectionsTest](../../../app/src/androidTest/java/com/nadim/bikepart/StockCorrectionsTest.kt) (including interruption and duplicate retries) and [PrimaryCheckoutLedgerTest](../../../app/src/androidTest/java/com/nadim/bikepart/PrimaryCheckoutLedgerTest.kt) (queued work across Room reopen). To make a claim about Firestore round trips, run the [isolated emulator checks](../../../tools/firestore/README.md), not just the local test.

Confirmed arrival history imports do not replace an already accepted private current buying price, even when delivered out of order. The historical unit cost and stock operation identity remain intact. See [private cost/history replay](../../sync/private-cost-history-replay.md).
