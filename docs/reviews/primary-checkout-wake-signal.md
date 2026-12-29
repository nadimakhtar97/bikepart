# Event-driven primary checkout wake signal

The primary needs to learn about other phones' new checkout requests without
asking Firebase for the queue every few seconds while the shop is idle.
Followers also need to learn when a newly confirmed sale or stock change is
available.

The server writes one small wake document in the same transaction as a real
authority, request, or stock change. It has only the dataset/live/authority
scope and an opaque new token. No customer information, cashier, product,
receipt, request body, or device key is exposed. Active shop members can
listen to this one document, even before it exists; clients cannot edit or list
the collection, including Admin. Private queue and stock journal records
remain inaccessible directly.

The signal is just a doorbell, not authority or stock evidence. Notifications
may be coalesced; after one, the app uses its normal verified status and durable
queue/stock/history cursors to catch up. Replaying a confirmed operation does
not write another signal. A missed notification is recoverable by bounded
reconciliation on reconnect or app restart. The actual Android lifecycle
listener and background scheduling are the next integration step, and no
hosted deployment or production activation is performed here.

Verification: 222 pinned Functions tests, real isolated callable test, and
104 actual Firestore/Functions/Auth emulator regression tests passed. This
server-only change does not claim a measured Android or billing speedup.
