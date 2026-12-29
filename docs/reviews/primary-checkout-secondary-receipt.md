# Phase 4D.2A: confirmed secondary receipt and current stock

- [x] Origin-only verified receipt status returns immutable receipt plus current
  stock heads within the same authority-scoped server transaction.
- [x] Persist validated response before receipt application; the original
  cashier, cart, quote and display are retained.
- [x] Apply receipt, contact, cart terminal, request outcome and monotonic
  on-hand projection in one Room transaction. Never debit cached stock or
  restore an older historical balance.
- [x] Keep projection heads installation-local; reject stale account, key,
  scope and malformed evidence. Repeat safely after restart.
- [x] Test actual primary stock change after receipt commit but before secondary
  receipt confirmation, so the current head differs from historical result.
- [x] Verify Room v1/portable backup contract alignment, Android build/tests/lint
  and pinned Functions tests.

Shared stock feed and terminal rejection projection follow; this is not the
runtime cutover. No hosted activation.

Verified: 51 actual API37 tests (including two Room databases + local Auth/Firestore/Functions), 159 JVM, 212 pinned Functions, build/lint and matching Room v1 backup schema. The primary receipt resulted in 3 pieces, a later count changed on-hand to 2, and the secondary showed 2 without subtracting again. Replay and restart kept one receipt.
