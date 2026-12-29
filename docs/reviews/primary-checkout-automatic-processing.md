# Automatic primary checkout processing

The selected phone is the only stock writer. A secondary phone submits a
durably frozen checkout request to Firebase; the request itself is not a sale.
A reachable primary automatically claims it, validates stock and creates a
receipt or a durable rejection. No manual owner approval is needed.

Each processor pass is bounded. On the primary, publish the oldest signed
journal entry before processing another claim or rejection. A lost network
reply keeps the original entry for retry, even when Firebase already applied
it. On the secondary, recover the exact outgoing intent before reading receipt
history. A verified success imports the original receipt and current stock
heads; rejection does not invent a sale. The stock snapshot and history cursors
remain independent and resumable.

A verified selection, epoch, scope or impossible sequence mismatch blocks
the old primary locally, without erasing its receipts. A transient network error
does not retire a grant. A different logged-in user cannot re-sign or adopt
an earlier actor's unsettled journal or request. A revoked or cancelled request
that cannot be safely claimed remains visible as unavailable; the later recovery
and queue cleanup path must explicitly resolve it, never assume stock was not sold.

This is a bounded processor that will be connected to the live foreground
listener and background work in the next integration step. It does not yet
activate the new architecture or replace the old allocation controls. The real
local Firebase regression exercises two secondary carts competing for the last
piece and a lost publication reply; no hosted environment is involved.

Verified locally: 53 actual API37 Android tests with local Firebase (including
the last-piece and lost-response scenario), 159 JVM tests, 219 pinned Functions
tests, APK/test APK build, lint, and exact Room v1 schema checks passed.
