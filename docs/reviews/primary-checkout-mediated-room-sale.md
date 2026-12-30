# Phase 4D.1: primary executes claimed checkout in Room

- [x] The ordinary local checkout still rejects foreign-origin carts. Only an
  exact durable server claim permits a designated primary to execute a foreign
  checkout, using the same stock and receipt builder.
- [x] Commit receipt, immutable original cashier and daily display identity,
  stock deduction, signed journal and local request outcome in one Room
  transaction. Preserve original request ID/hash/cart and primary executor
  proof. Repeated execution never creates another receipt or deduction.
- [x] A request rejected due to a definitive shortage, unavailable product or
  already-completed cart is durably rejected locally before sending rejection.
  Never reject an unknown local transaction or a wrong account/session.
- [x] Verified publication acknowledgment settles the incoming request. If
  response is lost, retry the original signed receipt. Persist local rejection
  across restart until server confirms it. No allocation/outbox fallback.
- [x] API37 tests: two competing carts for the last piece and primary local sale
  vs request. Actual local Firebase + two Room databases verifies a real claimed
  primary sale, no synthetic signed receipt in the integration path.
- [x] Stable cashier field is business receipt evidence, included in portable
  backups. Room v1 and full backup contract remain aligned.

Phase 4D.2 applies secondary verified receipt/terminal evidence and stock
projection. Both phases remain inactive until runtime routing/cutover.

Verification: 51 actual API37 instrumentation tests, 159 JVM tests, 211 pinned Functions tests, debug APK/test APK build and lint passed. Room v1 backup contract and lifecycle gate passed. No hosted activation.
