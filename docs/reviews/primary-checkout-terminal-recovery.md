# Phase 4D.2B: close a cart that already sold elsewhere

A secondary may receive a rejection because a previously accepted checkout for
the same shared cart won. A rejection reason by itself cannot authorize deleting
the draft or inventing a new receipt.

- [x] Server verifies the matching immutable terminal, receipt, and stock commit
  before accepting an already-sold rejection or returning terminal status.
- [x] Origin receives minimum non-private evidence only, never another cashier's
  receipt. Missing or mismatched evidence leaves the cart frozen.
- [x] Secondary persists verified terminal proof then atomically closes only its
  original draft, records the terminal and settles the durable request. It does
  not create a sale, contact or stock movement. Reopening and replay are safe.
- [x] Real local callable and focused Android tests cover rejection before
  publication, matching terminal, wrong installation/session, restart, no
  receipt duplication, and stock unchanged on the secondary.
- [x] Room v1 backup fingerprint remains aligned; no hosted activation.

Verified: 52 actual API37 tests, 159 JVM, 213 Functions and 1 actual local callable suite; APK/test build, lint, Room v1 backup fingerprint passed. Terminal recovery neither leaks the other cashier receipt nor independently changes stock. Shared stock projection feed and runtime routing follow.
