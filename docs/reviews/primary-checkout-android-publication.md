# Primary checkout: Android verified activation and publication (Phase 3B.3)

The selected phone first checks that its Room database contains no products,
stock, sales, old checkout queue or drafts. It then proves possession of the
selected Android Keystore key, using the server's one-time activation challenge.
The server must confirm the exact shop, dataset, epoch and installation. Room
rechecks the empty baseline inside the local authority-binding transaction.
A lost activation response can recover the still-empty active first epoch,
without creating a second grant. There is no implicit data migration.

A successful primary sale retains its signed journal row and exact 64-bit
decimal payload. The ordered publication client sends the original row, not a
new checkout. It acknowledges only a verified response matching the same
operation ID, sequence and payload hash, with a still-current local session and
authority. Network loss, wrong response data, a changed session or a blocked
authority leaves the journal unchanged. Retrying after the server committed
returns the original confirmation. Receipt bounds are checked before the Room
transaction completes, so an oversized receipt cannot enter the publication queue.

## Scope

The real Android integration test uses synthetic local opening stock and accepted
product records. The actual primary stock-opening writer is not implemented by
this step. Subsequent phases must add every stock mutation, online secondary
requests, projection readers, durable background coordination and recovery.
During final runtime wiring, local stock writes must be fenced while authority
preparation is incomplete, and a user switch must not discard queued receipts.
The current local-sale publication authenticates the original journal actor,
so an older actor's unconfirmed row must not be skipped or silently reassigned.

No deployed callable exports or app composition change in this step; the legacy
runtime has not yet been cut over.
