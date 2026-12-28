# Automatic live sync implementation checkpoint

For the separate, inactive provider-independent photo architecture, see [Managed product photos](managed-photos/README.md). Its status is tracked there, not implied by this live sync checkpoint.

**The full automatic Room-first bidirectional sync plan is not fully implemented, but v2 IS activated on `bikepart-e0528` / `bikepart-shop` as of 2026-12-11 (marker `sync/live` active, dataset `9e827612…`, epoch `1def7bbb…`, activation `7731e74c…`; the shop phone is enrolled). The deployed backend, parity/preflight evidence and the in-place (non-destructive) activation record are in [the 2026-12-11 deployment record](deployment-record-2026-12-11.md). The protocol/rollout documents describe the target; the remaining gaps are listed below and in that record.**

For a plain-language explanation of how the mechanism works and what setup remains,
see [the automatic live sync explainer](live-sync-explainer.md).

## Implemented and exercised

- ADR 0009, scoped supersession notes in ADRs 0006/0007, protocol/table policy, console boundaries and rollout/rollback guidance.
- Kotlin and Node recorded-edit-time LWW primitives, deterministic tie-breaking and duplicate-identity rejection. Kotlin clock issuance uses checked counters/offset arithmetic; persisted intents are not restamped on reopen.
- Additive Room 20→21 migration: six live-state tables, independent `products.deleted`, cart/sale origin columns and origin-scoped cart-number index. The four legacy catalog queue tables were dropped in schema 24. Schema 21 is exported; the genuine schema 17 export is recovered from Git.
- Product scalar/category-attribute capture through `Shop.writeCatalog`, including before any catalog publication. Product change and immutable held intent commit/rollback together. The tracer excludes stock, buying cost and photo bytes. One operation identity is retained per edit for reconciliation.
- Unapproved intents retain a null epoch and `awaiting-enrollment` state and are not adopted by a later arbitrary sign-in. Explicit enrollment binds eligible held work without rewriting its captured body or stamp. The bounded existing-product submission/acknowledgment path below is implemented, and production startup enrollment now runs through the normal outbox coordinator when an active v2 marker exists.
- Backup classification preserves accepted version evidence and excludes live queues/inbox/checkpoints/clock/errors. Installed upgrades and portable restore are exercised from actual source schemas 1–7 and 17–20, without destructive fallback or relabeling current databases as old schemas.
- The schema-21 checkpoint classified 42 tables. Schema 22 adds one explicitly local-only enrollment table; the current policy tests pass for all 43 tables, including rejection of a synthetic unclassified table. Policy classification is **not bidirectional adapter coverage**.
- [Table coverage matrix](table-coverage.md) and the JVM `LiveTableCoverageTest` gate classify all 43 schema-23 tables (15 v2-replicated, 6 legacy-immutable, 22 local-only) and fail on an unclassified table, a v2 record type outside the wire vocabulary, a missing declared apply/publish adapter, or documentation drift. This is classification and adapter-presence coverage, not behavioural coverage.
- A bounded Node 22 backend product/category/private-cost tracer, current-membership decisions, immutable result/digest checking, atomic inline commits, dependency retry, console triggers, conditional mirrors and audience-separated rules. See [the backend's exact supported subset and blockers](../../functions/README.md).
- [C14 bounded commit validation](bounded-commit-manifests.md) now rejects incomplete accepted stamps, aggregate dependency overflow and actual digest-inclusive UTF-8 byte overflow before publication. Real Room incomplete-manifest/reopen/cursor tests and exported-trigger rejection tests pass; multi-document large-aggregate staging remains unimplemented.
- Read-only `ActiveShopProtocol` and `LiveShopSync` implementations verify an existing dataset/epoch/member and deliver accepted public commits through Room. They are now reached from normal startup through `ShopSyncCoordinator` and `OutboxSyncCoordinator`; real multi-device convergence and Drive restore of v2 evidence are not attested at that checkpoint.

## Finding lookup/set verification checkpoint — still inactive

[E3 makes/models/locations and complete product sets](finding-sets.md) now extend
local capture, explicit enrollment, backend/rules and FK-safe Room application.
Parent-first/reversed delivery, normalized names, rename/retirement, retained refs,
independent exact clears, pending LWW, offline reopen and create-once graph replay
are exercised. Existing Shop/CatalogDraft validation and copy filtering were reused.

Current gates: 51 JVM tests and debug/lint/test APK builds passed; Node unit /
existing permissions / exported backend / live rules passed 36 / 15 / 72 / 21.
All 20 new E3 tests pass; the finding domain and corrected real-app workflow pass.
Selected Android latest unique results are **120 passed / 1 failed** (121 cases):
receiving-price public intent capture remains absent and is recorded on E6
`t_4cb0af94`. This is not a full-suite pass or full A–J completion. The contract
page preserves failed fixture runs, actual evidence, UI limits and approval-blocked
cleanup of the original E3 emulator tree. No production activation occurred.

## Category/schema verification checkpoint — still inactive

See [category, attribute and option replication](category-attributes.md) for the
typed public record contract. This extends the existing inactive transport; it
does not enable production enrollment, remove manual controls or complete A–J.

- Standalone category creation/rename/position/delete/Admin restore converges
  through actual exported triggers to a second Room. Schema 23 adds the category
  tombstone without deleting products, stock, carts, values or history. Genuine
  schema-21/22 upgrades and current/historical portable restore retain identities
  and exclude installation enrollment authority.
- Text, exact Decimal, SingleChoice and MultipleChoice definitions/options/values
  synchronize as typed records and coherent product groups. Custom definition +
  value creation, promotion, required flags, type replacement, retirement and
  explicit clears reach a second Room. New product + category + custom choice
  schema + opening stock commits as one bounded aggregate and retries without
  another opening effect. Fitment/location families remain held, not stripped.
- Category moves retain former category values as history and preserve custom
  definition identity/category metadata. Promotion after a move uses the current
  category. Console schema rename/required edits and option hard deletion reach
  Room without manual revisions; retained selections survive option retirement.
- Accepted and optimistic graphs are validated separately before SQL, including
  retained values and normalized names reserved by retired/deleted rows. Pending
  edits cannot conceal invalid accepted values/names. FK-safe insert/update paths
  remain; no `REPLACE`. Immutable opening evidence stays in the stock projection,
  not the editable graph. Receiving Rooms emit no editable echo intents.
- Backend lookup normalization now has pinned ICU 76.1 / Unicode 16.0 NFKC,
  whitespace and full default-fold parity, checked with actual ICU4J reference
  execution. The earlier ASCII-only limitation below is historical. Production
  runtime parity remains a gate; a mismatched runtime fails closed.
- Valid 16-record Staff graph admission originally exceeded the Rules expression
  budget. Reusing the already-verified membership decision preserves all public
  field/key/audience checks and now admits the graph while denying a private
  final record. Fresh emulator coverage readback matched the repository rules.

| Parent verification | Actual result |
| --- | --- |
| JVM/debug/lint/test APK gate | BUILD SUCCESSFUL; 51 JVM cases across 15 suites, no failures/errors/skips; lint gate passed |
| Category/schema/UI/outbound | 97 cases across 7 classes, including 32 real outbound cases and 40 Light/Dark × normal/double-text category configurations |
| Durability/schema/policy/backup/restore | 65 cases across 12 classes |
| Stock/checkout/worker/history/legacy/live transport | 63 cases across 11 classes |
| Existing product lifecycle/UI/workflows | 52 cases across 4 classes |
| Disjoint selected Android total | 277 cases across 34 classes; no failures/skips/missing selected cases in these final batches |
| Node unit / existing permissions / real exported backend / live rules | 15 / 15 / 63 / 20; no failures or skips |

Profile-scratch evidence: `schema-family-verified`, `schema-durability-final`,
`schema-engine-regression` and `schema-product-lifecycle-regression` each have
machine-checked `.json` and raw `.txt` output. Backend logs are
`schema-verified-{permissions,backend,rules}.log`; the build log is
`schema-final-build.log`. Two additional category-move/console cases first passed
as post-change verification (`schema-move-console`), not claimed behavioral REDs.

Retain failure evidence: the first 95-case family run had one unlocalized category
sync timeout. Named barriers were added without increasing the timeout; three
focused retries and both subsequent full family runs passed. Its cause remains
unresolved, not established as unrelated or fixed. The initial durability run had
two stale schema-21 fixture expectations (positional category insert and target
version/column comparison); named-column inserts and comparison of every genuine
source column fixed the fixture without relaxing business-row preservation.
The final 65-case run passed. The missing product-group eligibility and custom
graph budget assertions were observed failing before their parser changes; other
supplemental graph assertions are not retroactive test-first claims.

Verification used the approved synthetic `emulator-5554` and isolated demo services
on Auth 9310 / Firestore 8310 / Functions 5310. No commit, push, deployment,
production activation or physical-phone operation occurred. These endpoints are
task-owned verification services, not evidence of a deployed backend.

## Previous verified product lifecycle checkpoint — still inactive

See [product deletion and restoration](product-lifecycle.md) for the bounded
implementation contract and approved checkout-fence tradeoff.

- Local delete and Admin-only restore atomically persist the lifecycle flag and
  immutable intent; duplicate commands are no-ops and queue failure rolls back
  both. Nonzero balances, stable identities, receipts, history and cart references
  remain. Legacy catalog refresh cannot implicitly clear deletion.
- Accepted `$deleted` versions merge independently from descriptive fields and
  pending lifecycle intents. Unseen tombstones are durable without invented stock;
  rejected edits catch up accepted commits before retiring their optimistic overlay.
- Active search/QR/barcode/receiving/editing entrypoints exclude deleted products.
  Confirmed deletion and explicit restoration are wired through the real app;
  read-only detail/history remain reachable. Cart lines remain visible and
  individually removable, including multiple unavailable lines and later zero-stock
  confirmations; quantity changes and checkout remain blocked.
- The original server race was reproduced: a hold staged before deletion could
  still publish a sale afterward. The approved backend fence now increments in the
  same transaction as a live-to-deleted product transition. Rules check captured
  epoch/revision at preparation, staging, final attempt commit and sale publication.
  A 24-product regression verifies unrelated deletion invalidates the old final
  commit and a fresh attempt succeeds, without per-product finalization lookups.
- Android captures the barrier, cancels/reclaims stale pending holds and returns a
  review/retry conflict instead of silently renewing an in-flight attempt. Restarted
  attempts cannot bypass it; a separate explicit retry gets a new attempt ID.
  Already-committed receipt recovery/materialization and designated offline-sale
  reconciliation remain valid after the fence advances.
- A real legacy regression exposed an original pending offline attempt blocking
  revoked-actor Admin reconciliation. The client now retires that original attempt
  and starts the review's distinct proof-bound identity. Rules permit only a state
  cancellation backed by an exact pending review, valid installation proof, current
  designation and no committed sale; negative tests reject unrelated cancellation,
  identity mutation, forged proof and cancellation-plus-deduction batches.

| Final gate | Actual result |
| --- | --- |
| JVM tests, debug APK, lint and instrumentation APK build | BUILD SUCCESSFUL; 51 JVM tests, zero failures/errors/skips; lint 163 warnings and 2 hints, no Error/Fatal issue |
| Feature / actual app / Light-Dark × normal-double text | 61 cases across 5 classes, including both real navigation/Room workflows and 32 component configurations |
| Sync / financial engine / listener / recovery | 58 cases across 6 classes, including all 26 outbound and 9 legacy emulator cases |
| Core durability / schema / policy / photo persistence | 34 cases across 7 classes |
| Checkout / worker / barcode / history | 26 cases across 6 classes |
| Portable backup and validation | 11 cases across 2 classes |
| Restore activation and phone replacement | 16 cases across 2 classes |
| Disjoint selected Android total | 206 cases across 28 classes; zero failures/skips/missing selected cases in the final batches |
| Parent-run Node unit / existing permissions / exported Functions / live rules | 13 / 15 / 42 / 18 cases; zero failures/skips |

Machine-checked Android evidence is in profile scratch:
`lifecycle-feature-final.{txt,json}`, `live-lifecycle-sync-final.{txt,json}`,
`lifecycle-core-final.{txt,json}`, `lifecycle-checkout-final.{txt,json}`,
`lifecycle-backup-final.{txt,json}` and `lifecycle-restore-final.{txt,json}`.
Parent-run final Node logs are `lifecycle-{unit,permissions,functions,rules}-fresh.log`.
`lifecycle-handoff-build.log` records the final build gate. A real synthetic screenshot
(`live-product-deleted-workflow.png`) was inspected; no physical hardware verification
is implied.

Retain the failed/RED evidence: initial deletion/restore/apply/eligibility tests,
server staged-sale and counter failures, Android fence admission and stale-hold
conflicts, the original Admin-review failure and the two-line removal/clamping bugs.
One enrollment test also exposed an unproven fixture clock ordering assumption:
the fixture now waits until the device's recorded time is strictly after the accepted
seed stamp, without restamping business work or weakening the winner assertion.
An interrupted broad run was stopped rather than counted; its suites subsequently
passed in the smaller batches above. A Firestore emulator reset hook returned 500
after completed Android watch streams; only the owned isolated emulator was restarted,
then all final security suites passed. A new app-workflow selector was disambiguated
between the Carts dashboard card and navigation tab; the corrected workflow and full
feature batch passed. None of these failed runs is a pass.

This completes the bounded product lifecycle slice, not the full A–J plan. No commit,
deployment, production activation or physical-phone installation was performed.
Task-owned isolated Firebase endpoints and the headless Android test emulator were
stopped after verification; the isolated endpoint ports were read back as closed.

## Previous verified creation checkpoint — create-once stock, still inactive

- The explicit `create-product` command now captures a newly created scalar product, its immutable original opening quantity/time and optional category created in the same Room transaction. Business rows and intent still commit/roll back together before catalog publication; same-dataset/actor/device approval binds eligible new identities without requiring their own prior accepted product head. Unsupported attribute/finding families remain held, not silently stripped. Private buying costs/photo bytes remain separate.
- The backend validates this command independently of generic editable records, reads all dependencies/identity claims/financial references before writes, and atomically creates the existing stock-engine head, immutable `stockOperations` opening receipt, accepted product/category heads, complete public commit and matching result. Prior live/tombstoned product, balance or receipt identities reject without resetting stock. Actual Firestore int64 values are written with BigInt, including Long.MAX_VALUE. Public heads/mirrors cannot retain the command-only opening field; generic/console financial injection remains rejected.
- A digest-covered immutable `stockInitializations` proof lets Android materialize a previously absent product/category/opening graph in one Room transaction, using the existing confirmed-stock projection (not LWW balance assignment). It preserves pending movements and newer confirmed stock, stores portable immutable opening evidence, advances one visible revision for a complete new creation, and checkpoints only the whole manifest. Zero stock does not invent an opening-history movement. Untracked local stock differences defer reconciliation instead of losing local business values.
- A lost acknowledgment reopens and reuses the same operation/body/stamp/result without another opening effect or commit. A second Room receives the accepted product, category and confirmed opening without a remote legacy publication marker. Same-actor edits captured before creation acknowledgment are bound automatically after acceptance, preserving their immutable body/digest/stamp. Rejected creation retains local business rows and diagnostic evidence even when no accepted product exists to reproject.
- Final source review found a backend/client lifecycle mismatch: a new product with `archived: true` could be accepted by the backend but rejected by Android's ordered commit decoder. A real exported-trigger regression reproduced `applied` instead of `rejected`; backend validation now requires `archived: false` before any business writes. The regression verifies terminal `unsupported-created-lifecycle` and no product/category/head/stock/receipt/commit effects. The full backend emulator suite and all 19 Android outbound cases passed after this fix.
- Behavioral REDs observed: new product captured as `edit` rather than `create-product`; enrolled creation remained `awaiting-enrollment`; the receiver rejected the valid new proof as an unsupported shape; creation rejection failed with `missing-accepted-evidence`; dependent edit stayed held after actual creation acceptance; unsupported finding groups incorrectly became `pending`. Each corresponding local path subsequently passed. Backend REDs covered unsupported command kind, tombstone overwrite, nonterminal existing-stock failure, category-only shape admission and authorized two-change rule denial. Supplemental bounds/privacy/replay cases are post-change verification, not retroactive RED claims.

| Latest gate | Actual outcome |
| --- | --- |
| Full debug build, JVM, lint and test APK assembly | BUILD SUCCESSFUL; 47 JVM tests, zero failures/errors/skips; lint 160 warnings, no errors |
| Sync/enrollment/opening-apply/listener/retry batch | 51 cases across 6 classes, including 19 outbound and 4 local creation-apply cases |
| Persistence/schema/policy/restore/outbox/photo persistence batch | 61 cases across 11 classes, including all 10 local write cases |
| Checkout/worker/barcode/history repeat | 26 cases across 6 classes |
| Final disjoint Android batches | 138 successful cases across 23 classes; no skipped or missing selected cases |
| Parent-run backend unit / existing permission / backend emulator / live-rules suites | 13 / 15 / 38 / 5 passed, no failures/skips; real exported triggers exercised |

The first 26-case checkout/history batch had one `SalesHistoryQueryTest#syncingANewerReceiptKeepsTheVisibleRowAtTheSameScrollPosition` timeout waiting for initial list text at line 94. Both isolated history cases and the full 26-case repeat subsequently passed without code/test changes. This remains observed intermittency; no baseline reproduction establishes that it is unrelated to this change. Do not erase that failed run or claim the entire Android suite was exercised.

Machine-checked logs/summaries in profile scratch: `live-created-sync-final.{txt,json}`, `live-created-persistence-final.{txt,json}`, `live-created-checkout-final.{txt,json}` (initial failure), `live-created-history-rerun.{txt,json}` and `live-created-checkout-repeat.{txt,json}`. Backend child RED/final logs are `create-product-*.log`; parent independently reran the corrected current backend/rules suites. The production transport is now wired, but no production marker, deployment, commit or live-phone installation is authorized by this checkpoint. Creation is bounded to the documented scalar/empty-attribute subset, not completion of all editable-family or stock/checkout cutover gates.

Post-review outbound verification: `live-created-post-review.{txt,json}` records all 19 cases passing against the final backend guard. The handed-off creation-test emulator tree was stopped after verification; Auth/Firestore/Functions/hub/logging/websocket/eventarc task endpoints were verified closed. Unrelated default-port services were not touched.

## Previous verified checkpoint — bounded existing-product outbound

- Added Room schema 22 with additive 21→22 migration and local-only `live_sync_enrollments` authority keyed by dataset/actor. Registered genuine schema export and excluded enrollment from portable restore. No destructive migration or rebind-by-upsert is used.
- Observed migration RED (`Installed schema 21 must gain live_sync_enrollments on upgrade`) and enrollment RED after real demo-backend acceptance of an existing product. After implementation, all four `LiveOutboundMigrationTest` cases and `enrollmentBindsOnlyOwnedExistingEditsWithoutRestampingTheirBody` passed. This includes genuine schema-21 upgrade preservation, CAS binding/state guards, immutable intent evidence, duplicate-approval rejection and current/historical restore without enrollment authority.
- `LiveProductOutboxDrain.enrollExistingProductEdits` verifies the current protocol/member, catches up accepted public commits and stores explicit account/shop/epoch/device approval in Room. Only public title/description/selling-price/threshold patches to already accepted local products are eligible. Create-shaped, private, lifecycle/category/group and unaccepted-product operations remain held; no patch is split or silently dropped.
- Reproduced the missing automatic-binding behavior after reopen (`epoch = null` despite prior approval), then verified GREEN. `LiveSyncWrites.kt` now consults durable enrollment and accepted version evidence when constructing each new immutable eligible intent. Previously captured held bodies keep their original null-epoch evidence; enrollment binds their separate epoch column, and submission computes the bound wire digest without restamping them.
- `LiveProductOutboxDrain.run` now submits immutable authenticated requests transactionally, verifies exact SERVER read-back, matches result operation/actor/wire digest, catches up accepted public commits, and retires only the matching local operation/digest after the required Room checkpoint. Missing results/dependencies request recovery; rejected evidence is retained rather than silently dropped. Stock, allocations and receipts are not uploaded through this generic path.
- Reproduced a superseded optimistic price remaining visible after retirement with an already-current cursor (`expected 100, actual 90`). Acknowledgment now atomically rebuilds affected products from accepted evidence plus newer pending fields and reprices unfinished carts, without inventing a commit or modifying the cursor. A first acknowledgment cannot clear a second edit.
- Safety review found and tests reproduced two additional defects. A genuine backend `clock-skew` rejection left a rejected price active (`expected 80, actual 90`); terminal rejection now retains immutable diagnostic evidence but excludes it from optimism and transactionally restores accepted product/cart quotes. A fetched old-epoch page changed Room before a final verification could reject enrollment; catch-up now reverifies every fetched page and retains marker/member/auth invalidation subscriptions through local application and acknowledgment, removing them in `finally`. Completed receipts and stock remain unchanged.
- Extended the existing `OutboxSyncCoordinator` mutex and worker, not a second worker/lock. The foreground observer and scheduler observe committed eligible live intents; startup/account/periodic recovery remains. Explicit enrollment holds legacy editable drains to prevent submitting the same local work through both protocols. Real WorkManager tests verify commit-before-enqueue recovery, enqueue after the startup worker finishes, and foreground/worker shared-lock serialization with one accepted commit.
- **Production transport is wired:** `DefaultShopSession.liveProductOutboxRemote()` returns the real Firestore/Auth drain, startup/account/periodic drains enroll held intents when the active v2 marker exists, and an active marker blocks legacy catalog and photo-manifest writers. Real multi-device convergence and Drive restore of v2 evidence remain unattested; this bounded tracer record predates the 2026-12-11 activation.
- Supplemental post-change cases verify SDK-offline save/reopen/reconnect with unchanged IDs/stamps, real lost-ack replay without a second commit, revocation/restored permission, mismatched result and acknowledgment digests, and fetched-page epoch/member/sign-out invalidation. They are not retroactively claimed as test-first RED cycles. Scheduler mutations use the repository's actual observed Room handle; separate reopen handles are used only for durability assertions.
- Fresh parent verification is recorded below. The first backend rerun failed because an orphaned emulator reset raised `Stream is already completed` during `clearData`. After renewed approval, the exact task-owned alternate-port emulator tree was stopped and a fresh demo instance loaded the real exports. No production services or unrelated default-port emulator were stopped.
- The fresh backend run exposed two test-fixture issues, not relaxed production safeguards: the deletion-wait test still expected an ordinary edit to apply after deletion (it now requires terminal `product-deleted`, unchanged head/commit count and idempotent replay); the missing-result rules test raced a valid request trigger (its explicitly Admin-seeded rules-only fixture now has an inert mismatched epoch, while valid client envelope/path behavior remains separately tested).

| Current check | Observed result |
| --- | --- |
| `:app:testDebugUnitTest :app:assembleDebug :app:lintDebug :app:assembleDebugAndroidTest` | BUILD SUCCESSFUL; XML: 47 JVM tests across 14 suites, zero failures/errors/skips; SARIF: 160 warnings, no errors |
| Outbound/enrollment/listener/apply/retry batch | 44 successful cases across 5 classes, including all 16 `LiveProductOutboundTest` cases and all 4 `LiveOutboundMigrationTest` cases |
| Local durability/schema/policy/backup/restore/catalog-outbox/stock-outbox/photo persistence batch | 57 successful cases across 11 classes |
| Checkout/repository/worker/periodic/barcode/sales-history batch | 26 successful cases across 6 classes; both sales-history cases passed in this run |
| Android aggregate | 127 successful cases across 22 disjoint selected classes; actual case statuses and declared totals checked; no failures/skips/missing selected classes |
| Backend unit / existing permission / backend emulator / live rules suites | 13 / 15 / 27 / 4 passed respectively, no failures/skips in the corrected reruns; real request/console triggers executed; scheduler handler tested explicitly, not Scheduler delivery |
| Lockfile installation / cleanup | After stopping the watched emulator, `npm --prefix functions ci` succeeded (207 audited packages, zero reported vulnerabilities); unit suite reran with 13 passes. npm reported a deprecation and two unapproved dependency install scripts; no script approval was added. All task endpoint listeners were verified closed |

Raw Android output and machine-checked summaries are in the active profile's scratch directory: `live-outbound-verified.{txt,json}`, `live-persistence-verified.{txt,json}` and `live-checkout-verified.{txt,json}`. These are local verification artifacts, not portable shop data or committed fixtures. The full plan's remaining end-to-end and rollout gates below are not waived. No commits, deployment, production activation or physical-phone installation occurred.

## Previous fully verified listener checkpoint (schema 21)

No production Firebase, billing, deployment, migration activation, release or physical-phone installation was performed. No commits were made. Android checks used the approved `emulator-5554` target and synthetic fixtures.

| Check | Observed result |
| --- | --- |
| `:app:testDebugUnitTest :app:assembleDebug :app:lintDebug :app:assembleDebugAndroidTest` | BUILD SUCCESSFUL; JVM XML: 47 tests, zero failures/errors/skips; lint SARIF: zero errors, 160 warnings |
| Local/apply/migration/policy tests plus backup/restore/phone-replacement/catalog-outbox/stock-outbox/photo regressions | Instrumentation `OK (66 tests)`; all 12 selected classes and all 66 success statuses observed; no skips |
| New listener/verifier and SDK retry-policy cases | 12 real-SDK emulator cases plus 3 Android retry-policy cases passed; zero failures/skips. Combined with the regressions above: 81 unique successful cases across 14 classes |
| Checkout/repository/worker/periodic/barcode/sales-history batch | 26 cases, one intermittent Compose `IndexOutOfBoundsException` in `SalesHistoryQueryTest#syncingANewerReceiptKeepsTheVisibleRowAtTheSameScrollPosition`; that exact method passed a subsequent isolated rerun. This is not a clean full-suite pass; no baseline attribution or UI fix claimed |
| Backend unit tests | 13 passed, zero failures/skips |
| Real Auth/Firestore/Functions emulator run | Parent rerun: 15 existing permission tests, 24 backend tests and 2 live rules tests passed; zero failures/skips |
| Android real-SDK listener tracer | Original missing-update RED is now GREEN: accepted public commits update existing Room products without changing stock, SKU or dataset identity |
| Documentation links / diff | New documentation relative links resolved; `git diff --check` passed |

The default-port Firebase launcher was orphaned during earlier verification and was left untouched when stop approval timed out. Verification uses separate loopback ports (Auth 9199, Firestore 8180, Functions 5101, hub 4510, logging 4610) and a scratch-only Firebase config with a relative functions-source path. Historical runs reused the delegated launcher 47676 and Firestore child 38268 when cleanup was blocked. With renewed approval, the current checkpoint verified their command lines and stopped only that task-owned tree, ran fresh exported triggers, and stopped the replacement tree afterward. Auth/Firestore/Functions/hub/logging/websocket/eventarc task endpoints were verified closed. The unrelated default-port instance was not touched. Earlier trigger timeouts and a failed absolute-source-path launch are not counted as successful tests. Never replace dependencies while a Functions emulator is watching the package.

## Historical bounded inbound checkpoint

### Continuation checkpoint — bounded inbound application and transport verified

- Added `LiveRecordWire.kt` and `ApplyLiveRecords.kt` plus `Shop.stageLiveCommit` for the public scalar product/category tracer. The decoder checks complete inline manifests, canonical digests, identities, decimal strings, field stamps and audience separation. No production listener/startup wiring is enabled.
- Observed meaningful RED→GREEN on the approved Android emulator for existing-product application, revision-gap/duplicate handling, pending-field overlays, accepted field-level version evidence, parent-first category/product application, and durable missing-dependency staging. All nine current `LiveSyncApplyTest` cases passed within the latest 66-case run.
- Verified remote-price/cart repricing after observing the real regression (`expected 90, actual 80`), including unchanged immutable receipt and no outgoing echo. Session-cancellation rollback passed. The Unicode test reproduced Android `JSONObject.quote` escaping `/` unlike Node `JSON.stringify`; the encoder now matches Node string escaping for object keys and values. Real Node reference hashes cover slashes, U+2028/U+2029, Unicode/supplementary text, controls, quotes, backslashes and lone surrogates; all passed on Android.
- Replaced the two transport/protocol scaffolds after observing their behavioral RED cases. The verifier requires a noncached `Source.SERVER` marker read and a read-only server transaction checking marker and current membership at one consistent point, with UID/generation checks before and after. Invalid IDs, wrong dataset/epoch, unsupported protocol/state, role/permission changes, revoked membership and sign-out fail closed. Read-only transaction RPCs alone were shown to bypass SDK `disableNetwork()`; the explicit SERVER read closes that test gap.
- The public listener uses a bounded 50-commit query after the durable Room cursor, advances across pages, re-verifies before application, observes marker/member/auth changes, removes subscriptions on cancellation and retries transient SDK failures with bounded exponential delays. It never writes Firestore, adopts a dataset, reads private/cart streams or performs network work inside a Room transaction. The lifecycle owner must cancel it when replacing its repository/storage generation; the synchronous generation guard also rejects late callbacks.
- Real emulator checks cover accepted-commit application, wrong Room dataset, malformed accepted payloads, marker/member rejection, SDK-offline verification, revocation, epoch/account/generation changes, cancellation/restart, reconnection and catch-up across 51 commits. Retry error classification/backoff is checked using the real Android SDK. Supplemental edge cases were post-change verification, not retroactively claimed RED cycles.
- The latest build/JVM/lint checks passed. A long combined instrumentation invocation exceeded the Python tool's 300-second limit and was not counted; after confirming no instrumentation remained active, disjoint smaller runs produced 15, 23, 27 and 16 passing cases, aggregated from actual class/method/status output. No missing class or skipped case was counted as passing. Backend source/rules were unchanged in this listener-only step; their prior passing results above were not rerun for this step.
- Backend follow-up passed both delegated verification and the approved parent rerun: unit 13, existing permissions 15, backend emulator 24 and live rules 2, with no skips. Category names use a documented fail-closed ASCII subset checked against ICU4J 76.1 rather than claiming full Unicode parity; rename claims are released transactionally; mirror-null/absent live projections wait for console event evidence instead of inventing deletion time.
- No commit, deployment, production activation or physical-device operation was performed. Alternate-port demo processes remained running after cleanup approval was blocked; no forced cleanup or permission bypass was attempted.

## Still required before claiming the plan complete

- Complete typed wire/group schemas and backend policies for the remaining editable families, immutable history projections, bounded large-aggregate staging and full source reconciliation. Categories/attributes/options and pinned Unicode parity are covered above; waiting for missing console event evidence is not full source reconciliation.
- Extend the verified create-once scalar product/opening-stock path to the remaining typed creation families and console/enrollment/migration flows; finish v2 stock-readiness/receiving/allocation/checkout without generic LWW quantities.
- Integrate the verified bounded listener with the repository/coordinator only after the remaining stock/enrollment gates. Extend the implemented existing-product digest-matched acknowledgments to complete audience/typed FK-safe application, private/cart streams and end-to-end restore/storage-generation integration. Existing-product scalar transport does not complete Phase D or authorize production activation.
- Extend the verified existing-product worker/mutex/recovery path to every permitted business mutation, including non-product paths and receiving-price/cart-derived changes. Signed-out ownership and restored unconfirmed values require reconciliation, not fresh timestamps. A broken persisted edit clock still needs an explicit correction/recovery flow; existing intents must never be silently restamped.
- Preserve the verified product/category lifecycle safeguards through remaining-family integration; their bounded implementation above does not complete migration/activation.
- Shared cart aggregates, provenance in domain/UI/wire, origin-only checkout checks, terminal cart/receipt commit integration and stale-draft handling are implemented and exercised on the emulator for the marker-ACTIVE path: one immutable `sales/<cartId>` marker, exactly one terminal cart delete intent, stale-draft no-resurrection, foreign-origin rejection and replay/process-death idempotency. Remaining limits: multi-device offline convergence, real deployed rules and UI end-to-end remain unproven.
- Private `productPhotos-*` manifest LWW, outbound publication from the normal photo path and inbound verified blob caching are implemented and exercised. Remaining limits: account-setup Drive authorization flow, silent authorized startup and the status/UI replacement remain unproven.
- Status/recovery UI and removal/compatibility redirect of old manual controls only after complete replacement behavior is proven.
- Required existing emulator/UI regressions, two real emulator screen-propagation demo, network/process-death/restore/revocation matrices, light/dark/large text and accessibility evidence. No camera/USB hardware behavior verified.

The pre-v2 catalog and price protocol, its four Room tables, its Firestore client write rules and the cutover tooling were removed in [ADR 0010](../adr/0010-remove-legacy-sync-protocol.md); no legacy intent conversion or cutover step remains. Deployment and activation history is in [the 2026-12-11 deployment record](deployment-record-2026-12-11.md); the work still listed above is v2 coverage, enrollment, UI and multi-device evidence.

Use the original [implementation plan](../../.hermes/plans/2026-12-06_004044-automatic-room-firestore-sync.md) for the remaining acceptance cases. The safety gates above have not been waived by a green build or the tracer's passing tests.
