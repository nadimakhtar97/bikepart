# Primary checkout: signed product opening and lifecycle (Phase 3C.2 server)

A primary product opening creates accepted catalog data and the exact initial
stock balance in the same verified primary transaction. Archive, delete and
restore use the same ordered stock sequence as sales and deliveries. The old
generic live product mutation endpoint still cannot open or mutate product
lifecycle once primary preparation exists.

The server reuses the trusted v2 catalog field/dependency validator and commit
builder inside the verified primary transaction. Waiting dependencies abort
the transaction (including the catalog result), so a retry keeps the same
operation and does not consume the primary sequence. A prior legacy catalog
result is never accepted as primary stock evidence. The signed request,
stock history receipt, catalog result and confirmation are immutable and
published atomically.

Archive requires zero current stock. Delete/restore retain physical quantity,
as before; restore requires Admin. Normal ordered primary lifecycle changes
do not increment the legacy checkout fence, since the primary sequence itself
serializes those events. Real authority retirement still needs an explicit
new epoch. Opening publishes the existing public opening evidence without
legacy allocation fields, preserving the separately authorized private
opening-cost metadata validation.

Android must now produce the signed catalog request from its existing bounded
catalog capture, write opening or lifecycle state and journal atomically, and
apply accepted public catalog opening evidence without reseeding the primary
balance. This is particularly important when a primary sells locally after
opening but before the catalog commit returns. The legacy public stock
initialization reader must not overwrite the authoritative Room ledger.
Likewise, an older accepted lifecycle head must not undo a later local signed
delete/restore/archive still waiting to publish. Overlay the relevant signed
catalog journal operations (including acknowledged rows until matching accepted
stamps arrive), scoped to the primary installation and authority epoch rather
than the currently logged-in cashier. Use indexed product identity to avoid
scanning a large journal for every incoming catalog head. Opening evidence must
be matched to the exact signed journal operation and recorded without resetting
the primary's already-mutated quantity.
The current catalog time-stamp validator is retained. Detect an invalid or
future-skewed catalog clock before an offline opening/lifecycle commit where
possible; if a signed event is already durably recorded, do not skip it or
rewrite its proof silently. Include clock-skew and explicit recovery cases
before runtime cutover.

No hosted callable export or app runtime activation yet.
