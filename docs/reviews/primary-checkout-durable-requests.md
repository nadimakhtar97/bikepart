# Phase 4C.2: durable requests on both phones

- [x] Secondary captures exact authorized cart/version/quotes/cash and request ID
  before network work. A captured cart is frozen; unknown submissions retry
  exactly the same signed intent. No local stock mutation; a missing reply is
  not a failed sale. Keep immutable receipt response only after verification.
- [x] Bind each row to current dataset, live epoch, authority epoch, installation
  and actor. Reopening Room recovers exact state; a different account or
  installation cannot adopt it. Unsent intents can cancel locally; after any
  send, only verified server cancellation unfreezes the draft.
- [x] Primary claims only while verified, then persists the exact request,
  original cashier/origin and current executor in Room. Lost claim response is
  safely recovered from the server queue; no receipt or deduction at claim.
  Never overwrite a later local terminal outcome.
- [x] Freeze all direct draft edits and automatic reprice/reduction while an
  outgoing attempt is outstanding. Cancelled/rejected carts become editable, except an already-sold cart stays terminal-fenced until receipt/terminal projection.
  Confirmed requests remain locked until receipt application.
- [x] Device-only request table excluded from portable backups and setup
  baseline; pre-release Room stays v1. Tests for restart, duplicates, stale
  sessions, wrong actors, immutable cart and cancel/reject transitions.
- [x] Actual local Firebase + Android durable request integration.

Phase 4D will commit the claimed checkout plus signed ledger and a durable
local rejection in the same Room transaction, then recover exact confirmed
secondary receipt and stock projection. Do not activate the app runtime now.

## Verified

49/49 actual API37 tests with local Firebase, 159 JVM tests, 211 pinned
Functions, debug/test APK build and lint passed. New request table classified
device-only; Room remains v1 and packaged schema matches the trusted portable
backup contract. The secondary's frozen draft survives a separate Room reopen,
lost request submission response and exact retry. A distinct staff installation
and actual primary claim persist immutable cashier/origin evidence. Changed
device/account/session and cancel-after-claim cannot settle the intent. Backup
does not include device-only request rows. The transport integration retains the
exact confirmed remote receipt without applying any independent stock deduction.

The next phase must commit the claimed local primary sale or definitive
rejection and project verified remote terminal evidence on the secondary.
The current integration still uses a synthetic signed receipt to isolate
durability, not yet the real mediated Room checkout. A cancelled/rejected draft
retains its frozen quote until the next review/edit; cutover UI must reconcile
current stock and prices before a new checkout. Pending device-only rows must
block destructive restore/authority replacement until explicit recovery.
