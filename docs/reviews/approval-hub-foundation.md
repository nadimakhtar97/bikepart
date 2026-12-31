# Approval Hub: the first foundation

**What problem does this solve?** Today an Owner registers a phone, copies a
64-character code and sends it to Admin. Approval Hub will replace that with a
single request and a common inbox. This first PR builds the rules behind that
flow; it does not yet add any app screen, request API or notification delivery.

**What changed?** The server-owned policy registry supports the first real
type, primary device selection. Unknown request types or versions reject by
default. It validates the exact proposed phone and observed primary state,
verified owner's enrolled phone and Checkout permission, current shop scope,
and the current Admin who reviews it. Descriptive labels and reasons are
bounded; the device's cryptographic identity, not its label, matters. The
request ID and target must stay the same across retries.

A request starts Pending, expires after the proposed 24-hour window, and can
be rejected, cancelled, expired or invalidated. A valid Admin approval records
the decision and marks execution pending; it cannot activate a primary phone
or change stock. Later phases must atomically persist one decision and invoke
the existing primary preparation transaction. The policy consumes trusted
server context; it is not exposed to the app and a client cannot assert that
device proof has been verified.

**How to review:** Read the [approved design](../superpowers/specs/2026-12-31-approval-hub-design.md)
and [implementation plan](../superpowers/plans/2026-12-31-approval-hub.md).
Run the pinned Node 22 test command from the repo:

```sh
node --test functions/test/approval-foundation.test.mjs
npm --prefix functions run test:unit
```

The initial missing-policy test failed, then all 9 focused tests passed,
including a reproduced malformed device-label/record seam. The full local
suite passed 278 tests, no failures/skips. There is no active callable,
Firestore change, Android UI, stock writer, permission grant or hosted
deployment in this phase. Real concurrent transactions and actual signed
owner/Admin/device workflow are required in subsequent phases.
