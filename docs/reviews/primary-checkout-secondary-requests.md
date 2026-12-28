# Phase 4A: secondary checkout request lifecycle

A secondary phone must never commit stock directly. While online it submits an
immutable cart checkout intent; only the selected primary's device key can claim
or reject it. The request alone is not a sale and does not reserve or deduct
stock. The cashier sees a confirmed receipt only after the primary's local
transaction has been published and verified.

## Protocol and safety checklist

- [x] Authenticate the cashier, validate a strict bounded checkout snapshot
  (cart identity, original device, cart version, quoted lines, cash, customer),
  and require a signature from that cashier's enrolled installation. The
  Firebase account, physical installation, and original cashier are separate.
- [x] Bind all signed commands to shop, dataset, live fence and authority epoch.
  Include action, actor, installation, request ID and exact payload hash in
  domain-separated proof bytes. Primary claim/read/reject requires its key,
  not a matching account UID or a green online icon.
- [x] A unique immutable request ID is separate from the stable cart/sale ID.
  A server cart pointer prevents concurrent attempts for the same cart.
  Exact retry returns original state; a changed retry fails. A cancelled or
  rejected (definitively not locally committed) request permits a new request
  ID without changing the draft's cart identity. An existing confirmed sale prevents a new request.
- [x] Allow cancellation only before claim. Claim is durable and cannot expire
  automatically: primary may already have committed Room and lost network.
  Primary only rejects if no local sale exists; delayed claims cannot create
  a second terminal state. Unknown responses are resolved by request status,
  not by creating another sale.
- [x] Dedicated read-only status by original cashier and signed origin device;
  primary sees a bounded queue of requests for current epoch. Raw client
  Firestore writes/reads to request authority records are denied.
- [ ] Subsequent publication must verify exact claimed request and current
  cashier permission, distinguish cashier from primary executor, check cart
  identity and immutable requested lines/cash, and atomically confirm request,
  receipt, cart terminal evidence and stock. The local Room transaction and
  durable recovery will be integrated in the following Phase 4 steps.

All endpoints remain inactive in the deployed app until complete cutover.

## What this PR proves

A secondary submits its signed cart snapshot without altering stock or the
primary stock sequence. A separate cart pointer serializes attempts. The
server-owned active queue is partitioned by authority epoch and returns at
most 20 small summaries, never all historical requests. Only the verified
primary key can claim, list or reject. A request remains claimed until the
primary durably finishes or rejects it; a timeout never releases it.

The next PR must incorporate the claimed request into the primary's signed
sale and compare the original cashier, cart/version, snapshot, lines and cash.
It must preserve the stable cart ID as the sale ID and distinguish executor
from cashier. On successful publication it must atomically confirm the request,
remove its queue entry, publish the original receipt/cart terminal evidence
and deduct stock; a duplicate retry must return the same confirmation.
The primary must serialize local and requested carts in one Room transaction;
never issue a rejection if a local receipt already exists. If a direct primary
sale wins on the same shared draft, the pending request must not manufacture
another sale. Own receipt lookup must verify its immutable request/receipt
fingerprint. This PR only implements the request lifecycle, not sale execution.

206 pinned Functions tests and the real Auth/Firestore/Functions callable
integration passed. The integration enrolled a separate staff installation
and another installation with the same owner UID, raced cancel against claim,
retried the same request and verified no stock or authority sequence changed.

Full local Firebase rules and trigger regressions: 103/103 passed, including direct client read/write denial on all three request collections. No Android runtime routing or hosted deployment.
