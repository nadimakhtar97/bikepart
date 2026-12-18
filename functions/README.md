# Live-sync backend: bounded v2 implementation

This is a bounded implementation of A5/A6 and part of C. It is deployed to
`bikepart-e0528` (tag `live-sync-backend-2026-12-11`, five v2 functions in
`asia-south2`) and the activation marker is **active** on `bikepart-shop` since
2026-12-11 (dataset `9e827612…`, epoch `1def7bbb…`, activation `7731e74c…`,
phone enrolled). That activation was in place and
non-destructive; the identity, digests, preflight evidence and rollback are in
`docs/sync/deployment-record-2026-12-11.md`. The gated scope listed below is
still real: enabling the marker for any other shop needs the same parity,
preflight and rollback evidence, and synthetic emulator fixtures must keep
provisioning their own markers.

## Staging deployment troubleshooting

If an approved Staging Functions deploy stops at trigger creation, see
[how to distinguish a first-deploy retry from an actual failure](../docs/sync/staging-functions-deploy.md).

## Implemented contract

- Node 22, exact dependencies and reproducible `package-lock.json`.
- Strict schema-2 envelopes; decimal-string nonnegative signed-Long values;
  per-field recorded-time LWW, stable request digests, immutable terminal results,
  transactional current-membership checks, and explicit deletion/restoration.
- Public categories (`name`, `position`), typed attributes/options and products. A complete
  product requires `title`, `description`, `sku`, `priceRupees`, `threshold`,
  `archived`, and the coherent `categoryAttributes` group.
  `sku` must match `BP-` plus the uppercase stable product UUID and cannot change.
  Text, exact Decimal, SingleChoice and MultipleChoice values, historical values,
  custom ownership, promotion, required flags and retirement are validated against
  their dependency graph. See [the record contract](../docs/sync/category-attributes.md).
- Product `kind: edit` requires an existing, nondeleted accepted product head.
  The same transaction rejects absent heads with `missing-existing-product`,
  even if the patch contains all create fields; partial patches receive the same
  code rather than accidentally failing `incomplete-record`. Accepted tombstones
  reject ordinary edits with `product-deleted`, regardless of edit timestamp.
  Rejection publishes only the terminal result: no sibling changes, new head,
  projection or commit. Explicit newer authorized `restore` remains separate;
  generic `create` and the stock engine are unchanged.
- Terminal result/digest lookup precedes these edit checks. Lost-ack retries of
  an already accepted or superseded operation return the original result even
  after a newer edit or deletion, without rewriting heads or recreating a
  projection. The result schema is unchanged: a fully superseded result can have
  empty `revisions`; consumers reconcile accepted heads and commit watermarks,
  not a fabricated revision for that operation.
- Accepted live-to-deleted product transitions advance the trusted marker's
  checked `checkoutFence` once in the same transaction. Repeated/superseded deletes
  and restoration do not advance/reset it. Epoch-bound online attempts capture
  `lifecycleEpoch` and `lifecycleFence`; rules recheck them at admission, staging,
  final attempt commit and sale publication, with constant-size finalization reads.
  A deletion invalidates all pending online attempts, including unrelated carts.
  Committed receipt recovery/materialization and proof-backed offline/Admin
  reconciliation remain separate. See [the approved lifecycle contract](../docs/sync/product-lifecycle.md).
- A separate Admin-only `productCosts-{productUuid}` record accepts `buyingPrice`
  as a decimal string. No stock quantity or receipt field is accepted here.
- A separate Admin-only `productPhotos-{productUuid}` record accepts a complete
  photo manifest: `productId`, `operationId`, a decimal-string `version` and up to
  20 `{fileId, sha256, sizeBytes}` references (size 1..20971520, unique file id
  and hash). It never accepts image bytes; a delete keeps the prior fields and
  stamps `$deleted`. Its dependency is `products-{productUuid}`.
- Explicit `kind: create-product` accepts exactly one public product with its
  complete supported fields plus command-only `openingStock: {quantity,
  recordedAtMillis}` (canonical nonnegative signed64 decimal strings), and
  optionally its matching category and relevant typed definitions/options, within
  the same 16-record budget. It cannot overwrite any product head,
  tombstone, stock balance or operation receipt. Missing dependencies wait with
  no stock effects. Ordinary editable/console payloads cannot supply this field.
  The transaction strips the command field before publishing accepted heads and
  mirrors; initializes the existing `stockBalances/{productId}` once with actual
  Firestore int64 values; creates the immutable `stockOperations/{operationId}`
  opening receipt; and publishes the complete public commit/result atomically.
  All retries use the original operation/digest and never reseed later stock.
  The commit's digest-covered `stockInitializations` proof is separate from LWW
  records. Android applies it through its existing confirmed-stock projection,
  preserving pending movements and retained opening history. See the
  [bounded creation contract](../docs/sync/live-protocol.md#implemented-create-once-product-command).
- Public `makes-{uuid}` / `locations-{uuid}` accept `name`, `retired`;
  `models-{uuid}` additionally requires immutable `makeId`. Pinned ICU normalization
  reserves make/location names globally and model names per make, including retired
  and tombstoned identities. Renames release only their own previous claim.
- Products optionally carry `fitments: [modelUuid]` and `locations: [locationUuid]`.
  Each complete set has its own LWW stamp; omission preserves the old value and
  `[]` clears. Wire sets must be strictly UUID-sorted, unique and at most 100 entries
  (noncanonical input rejects with `invalid-reference-set`, never silently repairs).
  Existing 16-dependency/record/commit and byte budgets still apply, so a legal
  individual set does not imply a 100-reference request fits the bounded protocol.
  Models depend on makes; product dependencies include models and locations.
  Retired/deleted model, make and location references may be retained from accepted
  selections but not newly selected; clearing removes that retention entitlement.
  New models cannot select retired/deleted makes. Lookup hard deletes retain the
  head/name and set `retired: true`, never delete children. Reactivation requires
  explicit Admin `restore` with `retired: false`, as for definitions/options.
  `create-product` can include selected models/locations and the makes of those
  included models, still within existing bounds and create-once stock semantics.
- At most 16 changed records and 100 KiB per request; commits contain one complete
  inline chunk, capped at 400 KiB **including its digest**, published atomically with
  heads/cursors/results. The builder requires 1–16 distinct complete records with
  matching field/deletion stamps and at most 16 distinct aggregate dependency keys
  (the Android reader's limit). Budget/evidence failures reject before business
  writes; larger operations are rejected, never staged/truncated or acknowledged as
  complete. This is not the future multi-document large-aggregate chunking protocol.
  See [C14 verification and boundaries](../docs/sync/bounded-commit-manifests.md).
- Conditional console mirroring, issued-token/full-payload validation, deletion
  mirror receipts, nanosecond source identity and durable event inboxes. Missing
  dependencies remain waiting and are retried on commits and reconciliation.
- Raw console record collections are Admin-readable only. Only sanitized public
  accepted heads/commits are member-readable; private streams and result ownership
  stay separate. Existing financial rules are unchanged. Cart streams are denied.

## Explicit rollout blockers / uncovered scope

- Generic `create` and console-created products do not initialize stock. Only
  the explicit validated `create-product` command performs the create-once
  extension of the transactional stock initializer. Full migration/cutover,
  v2 stock-readiness routing, receiving/allocation/checkout integration and
  unsupported editable families remain gated; no sale receipt engine is replaced.
- Cart aggregates, origin/checkout/terminal integration, the private
  `productPhotos-{productUuid}` manifest/blob verification and a complete Room
  table-coverage matrix are implemented. The marker-ACTIVE checkout publishes one
  immutable `sales/{cartId}` receipt marker with exactly one terminal cart delete
  intent, replay/duplicate suppression, stale-draft no-resurrection, foreign-origin
  rejection and process-death receipt preservation (emulator-verified); the 37
  schema-25 Room tables are each classified replicated/legacy-immutable/local-only
  by a JVM gate. Still gated: immutable-history commands (the legacy Room receipt
  engine remains authoritative), template/barcode lifecycle policies, the remaining
  typed families, and v2 stock-readiness/receiving/allocation/checkout cutover.
- LookupNames v1 uses the same ICU4J 76.1 / Unicode 16.0 data as Android.
  The backend applies NFKC, whitespace collapse and full default folding without
  calling the managed runtime's normalizer. A mismatched table fingerprint fails
  module initialization with `unsupported-normalization-runtime` before any claims
  are written. Names remain bounded to 4096 UTF-16 units. Malformed Unicode,
  disallowed controls and empty normalized names reject.
  To reproduce `src/unicode16-nfkc.json`, run
  `java --class-path "$ICU4J76_JAR" functions/test/GenerateNfkc.java` from the
  repo root and redirect stdout to the file. Unit tests regenerate the tables and
  check keys against ICU4J. Changing the pinned data requires reviewing existing
  name claims for collisions before changing the fingerprint.
- Accepted category renames acquire the new claim and release the prior claim
  only if still owned by that identity, in the same transaction as the head,
  commit and result. Rejected, waiting and superseded renames cannot release the
  current claim. Tombstones retain their names for retained Room identities.
  Concurrent collisions reject the loser; multi-record name swaps are rejected,
  not provisionally freed. Existing legacy claims/heads require audited inventory
  and reconciliation; no automatic claim migration or activation is provided.
- Every live accepted head with a missing console document, including a head
  whose `mirror` is null/absent, defers app writes with
  `status: waiting-console-deletion`, `code: pending-console-delete`, and
  `reconciliationStatus: awaiting-console-event-evidence`. Reconciliation retains
  this result and makes no head, commit, mirror or timestamp from absence alone.
  The original preserved console event can establish the tombstone and allow
  retry; ordinary edits never restore it, and only an explicit newer authorized
  restore may clear it. A seed head that never had a projection also waits: this
  is deliberately fail-closed, not a migration mechanism. Events that never reach
  the durable inbox cannot be reconstructed with a trustworthy deletion occurrence
  timestamp by scanning absence; original evidence is still required.
  Request/inbox reconciliation is not full source reconciliation.
- Scheduled handler logic is exercised directly against the emulator by its
  exported `.run`; the Auth/Firestore/Functions command does not emulate Cloud
  Scheduler delivery (the CLI reports the scheduled function ignored without
  Pub/Sub). Production scheduler/IAM/index/region/cost setup is unverified.
- Android's bounded public transport/apply and opening-stock path are covered in
  [implementation status](../docs/sync/implementation-status.md). Production
  activation/cutover is not provided here.

## Historical existing-product edit safety verification

This bounded slice was exercised with Node v22.13.1 against the already running
`demo-bikepart-permissions` emulators, using unique `live-{UUID}` shops only.
No project reset, permission suite, dependency replacement, process termination,
configuration/rules change or deployment was performed.

Behavioral RED before each production guard:

- `product edit rejects an absent accepted identity even with complete create fields`:
  `assert.equal(result.status,'rejected')` failed with actual `applied`, expected
  `rejected` (exit 1). The request included a complete product and a valid sibling
  edit, so missing required fields were not the reason for rejection.
- `ordinary product edits reject accepted tombstones without recreating their projection`:
  the same status assertion failed with actual `applied`, expected `rejected`
  (exit 1). Existing behavior retained deletion but accepted descriptive edits;
  the new explicit `product-deleted` policy leaves the whole tombstone unchanged.

Each named case subsequently passed alone (1 passed, 0 failed/skipped). Additional
lost-ack/duplicate coverage is post-change regression verification, not a claimed
new behavioral RED. It checks original applied/superseded results before and after
later deletion, stable product/SKU IDs, unchanged cursor/commit counts and absent
deleted projections. Existing explicit-restore and generic-create cases also pass.

Full package verification after the guards and regression tests:

```sh
npm --prefix functions run test:unit
FIRESTORE_EMULATOR_HOST=127.0.0.1:8180 \
FIREBASE_AUTH_EMULATOR_HOST=127.0.0.1:9199 \
GCLOUD_PROJECT=demo-bikepart-permissions npm --prefix functions run test:emulator
```

Observed: unit **13 passed, 0 failed/skipped**; complete backend emulator package
**27 passed, 0 failed/skipped**, exit 0, including actual request/console trigger
cases and scheduled handler execution. This does not rerun Android, permission
or live-rules suites or verify Cloud Scheduler delivery/production readiness.

## Category-key parity reference

`test/reference/CategoryNameParity.java` generates the reference pairs using
ICU4J 76.1 and checks the ICU version before running. With that jar available:

```sh
java --class-path "$ICU4J_76_1_JAR" functions/test/reference/CategoryNameParity.java
```

Its output is the `cases` array in `test/category-name-icu76-ascii.json`; these
historical reference pairs remain regression coverage. The schema unit suite
additionally invokes ICU4J 76.1 and checks the full generated Unicode fold mapping
and multilingual normalization, including canonical ordering and composition.

## Local verification

Use the Node patch version in [`.node-version`](.node-version) for local tests and a
JDK (the workflow uses Java 25). The CI helper checks the reference ICU and Unicode versions.
From the repo root, run the same helper as PR CI. It verifies the downloaded
ICU4J 76.1 jar's checksum, installs the locked dependencies, and runs the full
Node unit suite without Firebase credentials or a local Gradle cache.

```sh
bash tools/ci/test-functions.sh
```

Emulator verification is separate. Coordinate ownership of the demo emulator:
`permissions.test.mjs` resets the isolated project. Never run it alongside Android
integration or any other fixture reset.

```sh
npx --yes firebase-tools emulators:exec --only auth,firestore,functions --project demo-bikepart-permissions \
  'node --test tools/firestore/permissions.test.mjs && npm --prefix functions run test:emulator && node --test tools/firestore/live-sync.test.mjs'
```

Every emulator test requires local emulator endpoints and fails without them;
there are no assumption skips. Inspect actual trigger execution, not only package
exit codes. On Windows, stop the emulator tree **before** `npm ci`: replacing the
watched dependency tree can invalidate the running Functions emulator. Stopping a
tracked shell may leave child Firebase/Java processes owning ports; identify the
exact owned processes and obtain authorized cleanup rather than killing unrelated
Java/Node processes or changing production configuration.
