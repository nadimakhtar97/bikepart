# Product lifecycle and stock safety

Product opening, archive/delete/restore use the strict signed primary
transaction ([ADR 0012](../adr/0012-primary-checkout-authority.md)). Neither an
ordinary metadata request nor a console record deletion can create or restore
a product or change stock. Secondary authorized users issue a durable request
to the primary; an unavailable primary means no independent mutation.

- Opening initializes the original quantity once under the stable product/SKU
  identity, with typed attributes/lookup dependencies and immutable history.
- Deletion retains the product, nonzero physical quantity, SKU/QR, history,
  receipt references and unfinished cart lines. It hides the product from
  sale/search; no fabricated stock adjustment is created. Archive is distinct.
- Explicit Admin restore clears the deletion state through the primary.
  Ordinary metadata edits cannot resurrect it or change the immutable SKU.
- The primary rechecks current product and quantity at the actual checkout.
  A cart with an unavailable product cannot complete; the cashier can remove it.
  Already confirmed receipts remain immutable; no historical replay deducts again.

Product fields and tombstone projection apply in coherent versioned groups.
Delayed metadata or catalog snapshots cannot restore deleted stock. The signed
primary sequence is global across verified replacement epochs. See
[receipt boundary](receipt-boundary.md) and [primary checkout](primary-checkout.md).
