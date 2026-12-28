# Primary Room checkout ledger — Phase 3A

A designated primary phone must be able to sell verified stock without entering a quota for every product. This change builds the **inactive local transaction boundary**, not server activation or secondary requests.

## Design

- Two device-only Room tables (schema remains v1): a verified primary scope/installation/epoch and sequence high-water marks; signed operation journal with immutable cart/sale ID, actor, payload and digest. Acknowledgements advance only one sequence at a time and retain the original operation identity. Pending reads are bounded to 100 by default (max 200). A verified denial latches locally and survives reopening; an old active response cannot clear it.
- New primary checkout entry verifies active local grant, live scope, installation signer, current allowed cashier and session. Uses existing receipt and stock transaction, with all verified on-hand pieces available. Receipt, deduction, cart close, signed outbox and local sequence succeed together or roll back. The new signed wire encodes money and quantities as exact decimal strings, including 64-bit values, to avoid JavaScript number rounding.
- Primary checkout reads the selected cart products and referenced metadata rather than the entire catalog. No per-SKU grant rows. The journal is not a portable backup grant; receipts remain portable business records.
- While primary grant exists, old direct checkout, allocation, opening/arrival/correction/lifecycle paths are blocked until their replacements are implemented. Old remote projection cannot overwrite the primary's local authority. Generic restore must use explicit recovery rather than silently replacing the primary database.
- No app runtime binds authority yet. Phase 3B must implement verified empty first activation and ordered server-side publication; Phase 3C covers all stock-changing operations, then Phase 4 mediated requests.

## Verification

Synthetic Room tests: sell full ten, same original receipt after reopen, wrong installation or permission denied, one last item and concurrent carts, simulated SQLite insert failure, backup excludes authority, durable denial latch, exact maximum rupee amount, and legacy remote stock cannot overwrite. Existing tests are retained; schema classification and documentation cover both new device-local tables.

## Next contract: verified activation and ordered cloud publication

First activation must be separate from preparation. Use a one-time signed challenge bound to dataset, live epoch, selected installation and authority epoch. The trusted server, in a transaction, must verify the chosen primary is still preparing, active cashier membership and genuinely empty stock/receipt/attempt and accepted-product baseline (bounded existence queries, not loading 50k products). Local verified empty baseline is checked before accepting the activation result. A lost activation response may be recovered from the exact same verified authority record; never create a second epoch. No activation export or hosted reset in Phase 3A.

For each pending sale, the primary publishes original operation ID, exact payload bytes/digest and signature, epoch and sequence. The trusted transaction must revalidate active installation/role/fence, original cart/cashier, positive quantities, exact decimal arithmetic, immutable receipt identity, current stock projection and before/after balances. Write receipt, stock projection, immutable operation marker and increment confirmed sequence atomically; an existing operation ID can return its exact confirmed result but never apply stock twice. A sequence gap, payload mismatch or stale epoch must not acknowledge local work. Phase 4 extends validation for original secondary cashier/request IDs. No old allocation fields in the final clean protocol.

## Verified results

- 157/157 JVM tests, Debug APK + instrumentation APK, lint passed; Room pre-release lifecycle policy schema v1. Both new tables are classified device-local and excluded from portable backup.
- 23/23 focused API37 tests with actual local Auth/Firestore, including six primary ledger tests, existing checkout/cart/outbox regressions and missing-stock-head initialization. New tests prove sale of full ten, latest signed receipt replay/reopen and acknowledgement, one last unit, SQLite rollback, remote old-stock rejection, backup exclusion, persistent denial, and exact maximum 64-bit money.
- RED/GREEN: old arrival history was initially accepted and the new coverage matrix rejected the unclassified tables; both corrected. The initial backup test also revealed a stale APK-packaged schema identity after KSP changed the v1 export during the same build. Rebuilt using the reviewed export, verified the APK asset matched byte-for-byte, reran all 23.
- No new Firebase runtime or hosted changes. Existing restore recovery-copy baseline failures from Phase 1 remain tracked separately for replacement recovery. Nothing enables the new authority in app composition; activation/server commit and additional stock mutations are next.
