# Primary checkout: ordered sale publication (Phase 3B.2)

A primary Room checkout creates one signed immutable sale with the exact stock
deduction and an increasing authority sequence. This server transaction receives
that signed operation, not a second checkout request.

1. Verify the current Firebase seller, shop, dataset, live fence, installation
   key, first/current authority epoch and raw payload hash.
2. Validate the sale identity, cashier, unique product lines, stock and money
   arithmetic. Signed 64-bit quantities and rupees are decimal strings.
3. Verify the current accepted product and each exact prior stock balance.
4. Write the new stock balances, immutable receipt, confirmation record and
   authority sequence in the same Firestore transaction.
5. A lost response can be retried with the same operation ID, sequence and
   payload; it returns the original confirmation without another deduction.
   Competing operations with the same sequence, modified payloads, stale scope,
   revoked seller or insufficient/mismatched balances fail closed.

No legacy quantity allocations, partial checkout holds, or per-SKU quotas are
written in this new representation. Each affected stock head contains decimal
onHand, dataset, epoch, authority epoch, last operation and revision. It will be
created by the new primary opening-stock writer.

## Deliberately not runtime-ready yet

- The local test seeds synthetic accepted products and stock heads; actual
  primary product creation, arrivals, corrections and lifecycle writes follow.
- Android needs a verified activation and ordered publication client, exact
  confirmation acknowledgment, and new stock/receipt projection readers.
- Secondary checkout must bind the original requesting cashier and cart to a
  verified request before publication. This local-sale service only accepts the
  authenticated primary executor as cashier. Cart terminal projection and
  contact handling must be integrated before cutover.
- No callable exported from deployed index, no hosted data writes, no old-mode
  fallback after activation. This commit is not a standalone deployable feature.
