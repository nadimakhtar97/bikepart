# Primary checkout: signed stock movements (Phase 3C.1 server)

The selected primary installation is the only stock writer. A stock arrival or
correction uses the same signed journal sequence and stock head as a sale.
A receipt cannot be applied twice, and a correction cannot independently change
quantities behind the primary's back.

- Arrival adds a positive quantity; physical count sets the counted quantity;
  damage/loss subtract a positive quantity. All remain exact nonnegative
  decimal strings and verify the previous head before committing.
- The selected installation does not grant receive/correct permissions.
  Each operation requires its distinct current stock permission; a staff
  member with only receive permission cannot publish a sale or correction.
- Private arrival cost is optional and only an Admin can publish it, in the
  restricted stock operation receipt, never in the public stock balance.
  A cost-bearing primary receipt remains Admin-only if its author is demoted.
- Stock balance, immutable movement receipt, confirmation and authority sequence
  commit together. The same operation ID and exact payload retry can retrieve
  its original result. A sale cannot reuse a movement's ID or vice versa.

On the Android side, a primary arrival or count correction uses the same Room
transaction and journal allocator as checkout. It records history, stock,
revision and signed row together; repeat IDs do not create new movements.
Receiving without product-edit permission cannot modify selling price. Allowed
selling-price/private-cost metadata uses a bounded one-product catalog capture
and the existing authorized metadata sync, not an independent stock writer.
Actual Firebase stock projection consumes the same ordered journal; it never
skips a pending sale or movement.

## Next gates

Opening/product lifecycle mutations still need their own signed operations.
Reuse the trusted catalog validator/commit builder inside the same transaction
as the primary proof, immutable stock receipt and sequence advance. In
particular, the legacy product deletion checkout-fence increment must not
invalidate already queued primary proofs for ordinary ordered lifecycle events.
Retirement/recovery remains an explicitly fenced epoch change, not a normal
product deletion. An unresolved catalog dependency must not advance the stock
sequence. Secondary requests, new readers, runtime wiring and recovery follow.
This test-only callable is not exported by the hosted Functions entrypoint.
