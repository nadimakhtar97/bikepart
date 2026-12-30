# Phase 4B: publish a mediated sale exactly once

A secondary checkout is only confirmed after its claimed request and primary
receipt agree. This is an atomic server commit, not a second checkout engine.

- [x] Sign a receipt containing the exact request identity and hash. The verified
  primary executor's identity differs from the cashier who asked to sell. Check
  both memberships and the same installation, epoch, cart ID, quote, requested
  pieces, cash, customer and origin. Reject a modified or unclaimed request.
- [x] In a single transaction store stock balances, immutable receipt and
  sequence evidence, update request to confirmed, remove its active queue row,
  and establish terminal cart evidence. Stable cart ID is the sale identity.
  Exact retries return the same confirmation without consuming stock again.
- [x] A status lookup from the enrolled original cashier/device returns only
  that verified receipt. No other request origin can read it through this API.
- [x] A new attempt cannot reopen a confirmed cart. If a direct primary sale
  wins the race on a shared cart, settle the pending/claimed request as already
  sold; no independent sale. Do not accept a rejection after confirmation.
- [x] Prevent pending/claimed cart edits and any later cart resurrection through
  the legacy shared draft projection. The authoritative receipt terminal
  overrides stale cart head messages; reconcile this as the Android projection
  is integrated. Verify both server and local transaction paths.
- [x] Actual local Auth/Firestore/Functions tests: staff and owner distinct
  installations, claimed-vs-direct races, wrong snapshot, revoked cashier,
  duplicate publication and status recovery. Independent Android last-piece
  competition remains Phase 4D. No hosted deployment.

Android request client and durable local execution follow; a confirmed receipt
must retain the original cashier and origin, not the primary executor.

## Android integration notes for Phase 4C

The device signs a separate domain-separated request proof (submit/status/list/
claim/cancel/reject), not a stock proof. The original cashier's enrolled key is
required for all their request commands. The primary's key proves claim; the
current authenticated executor is not the original cashier. The client must
bind scope, epoch, current user and key on every response, and increase only
the appropriate bounded HTTP response allowance for an immutable receipt
(the sale wire can be up to 480 KB).

Persist the outgoing request ID, immutable snapshot, exact hash and outcome in
device-only Room before sending. Persist incoming claim before execution. A
claim may be resumed after process death; before rejecting it, prove no local
receipt exists and atomically persist a definitive local rejection. Use the
existing stable cart ID as sale ID, serializing primary local checkout and
claimed execution with the same Room ledger. Do not bypass the foreign-origin
guard on the ordinary local checkout path; instead create a dedicated trusted
claimed-snapshot transaction sharing its checked stock/receipt mechanics.
Preserve the original daily draft display identity (extend the signed request
contract if required), cashier and origin; do not substitute the primary
device's label. Recompute totals, keep immutable quotes, and verify actual
stock. Any secondary contact request is queued under the original cashier only
after confirmed receipt; do not submit it under primary executor credentials.

The server-owned terminal evidence is separate from the old inactive cart
stream. Later Android readers must use it/verified receipt status to prevent
stale cart resurrection. Do not turn on the old cart stream as a shortcut.
Outgoing receipt recovery does not independently deduct stock; secondary
balances follow the verified current server projection. If the executor account
changes while a signed row is pending, keep the original actor and never skip,
resign, or silently drop its operation. Resolve the explicit recovery policy
before runtime activation.

## Verified

210 pinned Functions tests and 103/103 actual local Firebase regressions
passed. Real local Auth/Firestore/Functions callable: distinct staff and owner
installations, exact request claim, wrong receipt/customer and revoked cashier
denied, simultaneous duplicate publication returns the same confirmation,
stock 8 to 6 once, terminal evidence and original receipt recovered by the
secondary. Server unit tests also cover a direct primary sale winning the
same shared-cart race and stale cart mutation fences. New records deny raw
client reads/writes; no deployed export or Android routing yet.
