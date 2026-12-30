# Phase 4E.1: shared current stock feed

The primary is still the only stock writer. Other phones need fresh stock
values even when they were not the cashier of a sale. They do not need another
person's receipt or buying-price information to update the stock list.

- [x] Each confirmed primary operation commits a sequenced private projection
  event atomically with its stock result. A retry cannot append another event.
- [x] Verified active members can retrieve a bounded sequence page: at most 20
  events and 200 affected products. No whole-catalog query or per-SKU allocation.
- [x] Each page carries current absolute stock heads and only minimal affected
  IDs and sequence evidence, not historical sales, cashier/customer, prices or
  private cost. A newer movement is visible even if an old event is being read.
- [x] Missing events, scope/epoch mismatch, invalid cursor and revocation fail
  safely; protected feed documents are inaccessible to direct client reads/writes.
- [x] Verify pinned Functions, real Auth/Firestore/Functions and rules regressions.

Android follower cursor and projection, permissioned history, runtime routing
and UI follow. No hosted deployment.

Verified: 215 pinned Functions unit tests, 103 actual Firebase regression/rule tests, and one actual callable suite paging all 11 operations as a stock-view-only member. Page cap, current heads, missing event and revocation tests pass. No Android source change in this PR; Android follower wiring is next.
