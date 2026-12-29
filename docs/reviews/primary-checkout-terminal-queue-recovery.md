# Recovery of stale checkout requests

A cashier can press Checkout just before another verified sale finishes that
same shared cart. If their first request reaches the server after the sale,
it now receives a terminal rejection for the same origin cart. The server
verifies the original receipt, stock commit and cart terminal before recording
this outcome; a different origin or cart number is rejected. The requesting
phone can close the stale cart using non-personal terminal evidence, without
copying another cashier's receipt or deducting stock.

If a cashier loses Checkout permission before the primary claims their
request, the primary's claim returns a verified permission-denied rejection.
The request leaves the active queue and cannot authorize a sale. Restoring
the cashier's permission allows the phone to recover the exact terminal
state. This prevents repeated unclaimable requests blocking the queue.

A claimed request is different: it may already have a durable local sale.
It is **not** automatically rejected, released, or retried as another sale
after revocation or an uncertain reply. Keep the original claim and signed
journal for explicit recovery. No hosted data, rule deployment, or merge is
part of this change.

Verified: 221 pinned Functions tests, actual local callable suite, 53 actual
API37 Android tests (including automatic refusal and regrant recovery), 159 JVM
tests, Debug/test APK builds and lint. Room stays at pre-release version 1.
