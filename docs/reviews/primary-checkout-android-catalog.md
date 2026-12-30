# Primary checkout: Android opening and lifecycle implementation checklist

The server contract is now reviewable in #324. Android must preserve the same
single writer even when the phone is offline and accepted catalog messages arrive
later. This review covers the Android portion of Phase 3C.2.

- [x] Add a primary-only opening call with a stable operation/product identity.
  Reuse the existing validated product, attributes, fitment, locations and photo
  creation path. Persist product, initial balance, opening stock history and
  signed catalog operation in one Room transaction. The old generic catalog
  creation outbox must not publish an independent stock opening. Preserve Admin
  private product/opening-cost metadata as a separate authorized metadata intent.
- [x] Capture the existing v2 catalog fields/clock stamp bound to the verified
  dataset/epoch in the signed catalog-stock payload. Use one product's bounded
  data; don't snapshot the whole catalog for a stock mutation. Reject a changed
  replay under the same original identity. Support safe retries after process
  death. Check the catalog clock and payload bounds before local commit.
- [x] Primary archive checks zero local stock and no unfinished cart references.
  Delete and Admin-only restore keep existing physical stock/history semantics.
  Each successful lifecycle change is a signed ledger row, not a legacy
  independent product write.
- [x] Add the catalog operation to the ordered publisher; the 120 KB server
  payload cap needs a matching Android byte bound and transport action. A
  dependency-wait response retains the original immutable journal operation and
  does not acknowledge or skip its sequence.
- [x] Index the primary catalog journal by affected product; if the Room schema
  changes, retain pre-release v1 and update the trusted portable-backup schema
  fingerprint in the same PR. Local authority/journal remain device-only.
- [x] Match accepted public opening evidence to the exact signed local journal
  opening. Record the accepted evidence for private opening-cost metadata but
  never reinitialize the primary's balance: it may already have sold stock
  before the opening response. In a delayed accepted lifecycle projection,
  overlay the primary's newer signed operation (even if acknowledged but its
  public commit has not arrived), scoped to the installation/epoch instead of
  the currently logged-in cashier. Preserve the latest local lifecycle.
- [x] Actual Android + local Firebase acceptance: activate empty verified phone;
  create product quantity 10; checkout 3 while not yet published; sync opening
  and sale in order, apply delayed catalog evidence and verify both Room and
  server stock 7. Exercise delete/restore/archive and delayed accepted product
  heads, permission denial, lost responses and retries. Keep Room v1, JVM,
  Firebase and existing Android regressions green.

No runtime export/activation or hosted deployment until later complete cutover.

## Verified results

- 158 JVM tests, 201 pinned Functions tests, Android debug APK and test APK
  builds, lint, and Room schema lifecycle check passed. Room remains version 1;
  packaged schema and trusted portable-backup contract match.
- 47/47 actual API 37 tests with local synthetic Auth/Firestore/Functions.
  The real owner creates 10 units on an empty approved primary, sells 3 before
  any opening publication, retries missing catalog dependencies, and receives
  accepted opening evidence without changing its remaining 7. Lost responses,
  exact retries, changed replay denial, movement ordering, and delayed delete
  after a local restore were verified. Final zero-count/archive succeeds.
- The signed opening includes bounded public product fields and references.
  Private costs are separate Admin metadata; photo handling stays in its
  existing managed channel. Full photo/metadata UI routing and scale checks
  remain cutover acceptance gates.

Next: automatically mediated requests from other online installations (Phase
4), runtime integration, recovery and final scale/legacy-removal acceptance.
No hosted deployment, runtime activation or merge.
