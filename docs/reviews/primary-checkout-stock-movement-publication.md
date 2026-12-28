# Primary checkout: signed stock movements (Phase 3C.1 server)

The selected primary installation is the only stock writer. A stock arrival or
correction uses the same signed journal sequence and stock head as a sale.
A receipt cannot be applied twice, and a correction cannot independently change
quantities behind the primary's back.

- Arrival adds a positive quantity; physical count sets the counted quantity;
  damage/loss subtract a positive quantity. All remain exact nonnegative
  decimal strings and verify the previous head before committing.
- Current checkout eligibility does not grant receive/correct permissions.
  Each operation also requires its distinct current stock permission.
- Private arrival cost is optional and only an Admin can publish it, in the
  restricted stock operation receipt, never in the public stock balance.
- Stock balance, immutable movement receipt, confirmation and authority sequence
  commit together. The same operation ID and exact payload retry can retrieve
  its original result. A sale cannot reuse a movement's ID or vice versa.

The Android non-sale journal callers and metadata (selling price/private cost)
projection integration are next. Opening/product lifecycle mutations, secondary
requests and runtime wiring are still pending. This test-only callable is not
exported by the hosted Functions entrypoint.
