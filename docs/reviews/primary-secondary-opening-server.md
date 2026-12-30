# Secondary product opening

An authorized secondary editor captures an immutable public product creation request, including stable product identity, complete catalog/custom fields and initial quantity. The selected primary receives the exact signed request; it cannot change quantity or metadata. Admin cost is withheld from the executor.

For an Admin-originated cost, the same trusted Firestore transaction creates public catalog and stock, private current price and (for positive opening quantity) original immutable opening cost, private request evidence and confirmed primary sequence. Zero is real; a zero-stock opening has current cost but no historical opening-cost row. Direct or ordinary metadata routes cannot fabricate a reserved opening. Exact duplicates are no-ops.

The public catalog payload is bounded by the existing 100 KiB/16-record command contract. Ordinary stock commands retain their 12 KiB bound. Local Android form capture/materialization and pending UI follow; the runtime remains inactive.
