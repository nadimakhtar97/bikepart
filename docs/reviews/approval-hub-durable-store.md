# Approval Hub: durable requests and secure decisions

The first PR introduced typed policy and state transitions. This second PR
makes those records durable with a reusable Firebase callable boundary and
a transaction-backed inbox. A requester uses their authenticated, enrolled
phone's signing key; copying an installation code or changing the signed
request cannot create a request for that phone. The Admin sees only requests
they are currently eligible to review, and any active user can see their own.
The inbox is paged newest-first, without exposing internal Firestore collections.

A transaction saves the request, exclusive active-subject key, one audit event
and one notification delivery intent together. A duplicate request returns the
original result; a competing request cannot replace a pending request. Two
Admin decisions or cancel/approve racing cannot both win. A response lost
after a decision, cancellation, expiry or invalidated review recovers the same
terminal result for the same authenticated actor and command. Expiry uses
server time, even when cleanup has not run. New requests can release an expired
pending conflict key in the same transaction. Review rechecks requester,
enrollment, scope, authority and reviewer role; changed conditions invalidate
rather than grant access. The active key is retained for approved but
not-yet-executed requests.

Approval here means **decision recorded, execution pending**. There is no
production/staging callable export, stock mutation, old primary replacement,
actual notification delivery or UI in this PR. The next phase connects the
existing primary preparation transaction and signed Android request to this
durable contract. FCM remains a hint and will be implemented separately.

The new request, conflict, event and notification outbox paths deny all direct
client reads/writes, including Admin. Existing role/device rules remain intact.
The server-side inbox uses composite indexes for requester/type and creation
time; actual hosted index creation is not authorized by this PR.

## Verify

Run with pinned Node and the local synthetic Firebase emulator setup:

```sh
npm --prefix functions run test:unit
firebase emulators:exec --project demo-bikepart-permissions --only auth,firestore 'node --test functions/test/approval-store-emulator.test.mjs'
```

The emulator tests use real local Auth tokens, P-256 signatures and Firestore
transactions, not a memory mock. Two separate RED cases reproduced missing
pre-runtime validation and response-loss conflict on an invalidated terminal
result before their fixes. Positive/negative proof, role/UID, exact retry,
first decision wins, expired replacement, ordered pagination, stale fence
and permission change tests pass. Final full suite: 280 Functions unit, 117
local backend integration (7 approval-specific), and 34 Firestore rules tests
passed with no skips. Local client rules reject direct internal record access. Actual callable transport from Android, ready/active primary
handoff, physical push and hosted rollout are next phases, not claimed here.
