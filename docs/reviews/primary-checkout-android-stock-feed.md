# Phase 4E.2: apply shared stock on a follower

- [x] A follower reads bounded current stock pages from the verified callable;
  it never becomes a stock writer just by receiving a stock update.
- [x] A durable Room cursor and all current heads are applied atomically.
  Delayed pages cannot replace a newer head; gaps, missing catalog records
  and changed account/session fail without moving the cursor.
- [x] Use indexed reads for up to 200 products and the same monotonic head
  projection for confirmed secondary receipts. Deleted products keep physical
  stock; archived products remain zero. No extra sale or deduction.
- [x] Real local Auth/Firestore/Functions and two Room databases page the
  complete primary sequence, preserve the one original receipt and match the
  primary's current stock. Replay and restart are safe.
- [x] Cursor remains device-only; pre-release Room v1 backup contract aligned.

Fresh 30k/50k follower bootstrap snapshot, permission-scoped historical receipts,
runtime routing and UI remain separate. No hosted activation.

Verified: 53 actual API37 tests with local Firebase, 159 JVM, 215 pinned Functions, APK/test build and lint, matching Room v1 backup contract. Missing metadata leaves cursor unchanged; delayed stock head does not regress; complete real follower pages match primary quantities with one receipt.
