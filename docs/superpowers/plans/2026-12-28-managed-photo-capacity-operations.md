# Managed photo capacity and relocation plan

**Goal:** Safely use approved accounts without overbooking, and recover/move
verified assets without changing their product references.

- [x] Red service tests for missing quota routing, stable retry, safe failover,
  per-asset verified move and exact-file reconcile.
- [x] Add strict quota parser, durable per-account reservations and candidate
  identities, actual bound Drive quota call, bounded error classification.
- [x] Integrate authorized upload/dedup, copy/reconcile CAS, and retention; no
  provider delete or changes to Android/business data.
- [x] Verify concurrent real synthetic Firestore transactions and client rule
  denials, plus synthetic adapter/service errors and role boundaries.
- [x] Document the inactive service contract, remaining UI/real-provider work,
  and conservative held-byte semantics in [capacity and relocation](../../sync/managed-photos/capacity-move-reconcile.md).
- [ ] Full unit suite and branch/PR verification.

## Evidence

- New service tests were 0/6 on the old service, then 6/6 after integration.
- Full pinned Node 22.15.1 / ICU 76.1 / Unicode 16 unit suite: 118/118
  including quota/failover, retained reservation, synthetic multi-provider moves,
  stale revision, revoked/denied grant, tampering, partial copy, and explicit
  unbound-file copy. ICU4J 76.1 jar checksum matched.
- Actual local Auth + Firestore emulator: 2/2 concurrent capacity and relocation
  CAS tests passed; direct Admin/Staff access to private ledgers/retention denied.
  Exact-file unbound copy is covered by synthetic adapter/service tests, not an
  actual Picker or Drive grant. No hosted operations.
- Bounded Admin preview and resumable bulk-job orchestration will follow in a
  separate stacked PR; per-asset operations are already durable here.
