# Checkout receipt boundary

The sole shared-shop stock writer is the designated primary under [ADR 0012](../adr/0012-primary-checkout-authority.md).
Primary Room commits the original cart, receipt, cash/change, stock deduction
and ordered pending publication atomically. A shortage or failed transaction
leaves no partial sale. The signed PrimaryCheckoutClient sends that exact
operation and sequence to Firebase. Firebase verifies the active key, actor,
epoch, sequence and immutable digest, committing the original receipt once.

For a secondary online checkout, its signed request is claimed and validated
by the primary. The original cashier and originating cart remain on the receipt.
A timeout is ambiguous until exact terminal evidence is recovered. Do not
reissue a new ID, close the draft or deduct stock due to an unverified response.
The follower reads permission-scoped receipt history and absolute verified
balances; applying a historical receipt never subtracts from current stock again.

No direct client sale or stock read/write, manual allowance or staged hold exists
in the final protocol. Do not cancel a sale via the Firestore console or edit
a receipt after publication. Physical reconciliation after a lost phone uses
explicit count corrections; missing unsynced receipts cannot be invented.

Local Demo Shop remains isolated. See [primary checkout](primary-checkout.md)
and `PrimaryCheckoutCallableEmulatorTest`, `PrimaryCheckoutLedgerTest` and
`SharedCartCheckoutTest` for the actual failure and retry coverage.
