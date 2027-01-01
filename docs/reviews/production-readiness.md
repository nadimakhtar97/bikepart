# BikePart production-readiness audit

**Status: repository-level audit complete; production release blocked.** Latest tested develop: `5e5b4d9af9ff41bd980acfd78681c9a7d54cf67b` (1 January 2027). Audit baseline: develop `69574fe959b82a7827db39ac84ef8cb26c44a0a9`. This checklist is not a release approval. A green Debug CI run does not establish real device, signed release, hosted backend, or physical shop readiness.

Use synthetic data, Debug and isolated Firebase emulators for engineering checks. Maintain Room v1 until the first published Production release. Only the strict primary device authority can mutate stock; do not reintroduce direct checkout or manual stock allocation. Never deploy, publish, reset a hosted shop or modify IAM as part of this audit.

## Acceptance matrix

| Parameter | Required evidence | Baseline finding / status |
| --- | --- | --- |
| Release and configuration | Correct package, non-debug variant, separate Firebase project and signing; signed exact commit; reject a wrong or disabled runtime; matching backend readiness | **Blocking:** generated release BuildConfig has PRIMARY_CHECKOUT_RUNTIME=false; Production callable source now prepared separately and inactive by default (R-05). Publication and Production Firebase identity guards added (R-01, R-04); managed photo/backup remain Staging-only; capability decisions and hosted activation remain blocked (R-11). |
| Authentication and authorization | Rules emulator and callable tests: wrong role, device, epoch, dataset, malformed input, stale membership, retry, private prices and contacts | 148/148 isolated backend integration + 37/37 Firestore rules tests pass on develop aff45a9 (R-16); signed callable transport passes. R-03/R-18/R-19 address identified input, logging and dependency gaps; actual hosted identity, attestation and release acceptance remain unverified. |
| Privacy and abuse | Least privilege, safe logs, backup/device transfer isolation, dependencies, explicit App Check rollout plan, no customer data in fixtures or snapshots | Raw Room DB, activated-generation files, private local archives, initial photo blobs and installation-local preferences explicitly excluded (R-07/R-09/R-10); production Node dependency audit reported zero advisories on Dec 31. App Check feasibility and rollout gates reviewed (R-11); provider/enforcement not configured. Packaged privacy boundaries checked (R-15); fixed two raw database error log paths (R-18). Resolved Android release runtime dependency review and Guava patch (R-19); unknown vulnerabilities and embedded/native/build-tool dependencies remain outside this check. |
| Stock and checkout | Competing last-unit requests, primary offline, no independent secondary writer; atomic receipt and deduction; repeat response/retry; zero and max quantities; verified state and permission | Local signed callable transport and Android primary E2E pass; 47 focused regressions per variant. Real two-phone acceptance pending. |
| Offline/sync/recovery | Network loss, pending recheck, outbox, process death, reconnect, ordering, fresh setup, old primary retirement and lost-device physical counts | Isolated backend integration and rules rerun passes (R-16); 44/44 actual Android backup and interrupted-restore cases pass (R-17). Physical Staging drills remain pending. Unreplicated lost receipts cannot be magically restored. |
| Stability | Full relevant JVM, rules/Functions integration and actual Android instrumentation; process recreation, interrupted camera and scanner, background and idle | 47/47 focused primary Android regressions pass in each Debug variant after fixture repair; real primary callable E2E passes. 40/40 additional actual Debug Android tests pass after checkout/cart fixture corrections (R-16). 73/73 additional actual API 37 visual, accessibility, camera/scanner, receipt and navigation tests pass (R-20). CI still compiles rather than executes instrumentation; physical devices remain unverified. |
| Performance | Startup/interactions, memory and frame timing, 50k catalog/search/picker, bounded transfer, no main-thread stalls | [50k picker](background-picker-search.md) real Debug emulator diagnostic reproduced 8s main-loop gaps; background fix measured below 1.1s max in two after runs. [Barcode target picker](barcode-target-search-responsive.md) also reviewed (R-12). Physical phone frame/ANR/memory pending. |
| Visual/accessibility | Light and dark, 320dp and 200% font, readable labels/touch targets, keyboard and predictive Back, camera/USB hardware as relevant | 73/73 selected actual API 37 tests pass (R-20), including accessible labels, reduced motion, product details, receipts and interrupted camera flows. Earlier mockup and 320dp/200% font evidence is targeted, not exhaustive; physical accessibility, camera and USB remain pending. |
| Distribution and operations | Current SDK/distribution policies, update authenticity/rollback, release signing, privacy declarations if Play is chosen, telemetry and support, recovery runbook | Existing [release guide](../releases.md); no physical USB/tested release candidate or Play pre-launch report yet. |

## Finding R-01: prevent accidental publication while primary runtime is off

The release variant inherits false from `app/build.gradle.kts` while shared production sessions depend on the primary-only architecture (see [ADR 0012](../adr/0012-primary-checkout-authority.md)). `functions/src/primary-checkout-staging-runtime.mjs` and the dedicated local package builder are explicitly Staging-only. The approved [rollout guide](../sync/live-rollout.md) keeps release disabled. A signed APK alone cannot make checkout operational.

The public-tag workflow now validates the actual generated **release** BuildConfig after its build. It rejects a disabled/missing/ambiguous flag, debug or Staging identity before release assets can be published. Manual artifact-only rehearsal remains possible. This guard is necessary, **not sufficient**: enablement, matching production backend preparation, verified physical Staging drills, and exact signed release candidate are separate gates. No flag was enabled, no hosted resources changed, and no tag was pushed.

Verification: generated real release BuildConfig reproduced false; 4 local Python regression methods (including malformed/missing/wrong variants and explicit enabled fixture) passed. The guard rejects the generated current release configuration. The existing five publication contract tests and 165 Debug JVM tests passed. PR CI executes the new regression tests. The public publication workflow was not triggered.

## Finding R-02: primary-enabled regression fixture isolation

Baseline on the actual local primary-enabled Debug APK (`-PprimaryCheckoutEmulator=true`): 47 focused Android tests, 23 errors. Existing ledger/projection/setup fixtures relied on the build's default `Shop.open` mode to seed local-only stock or directly bind a synthetic authority; with the production-like flag on, those deliberate shortcuts were correctly rejected. Failure evidence: `Primary checkout authority requires the new stock ledger` and missing activation-member evidence. These are test setup faults, not a reason to relax product guards.

The four fixture classes now explicitly select their local-only mode when seeding/reopening the isolated synthetic databases. All original tests and assertions remain, including direct writer denial after authority binding, duplicate handling, last piece contention, rollback, sequence, recovery and permission checks. Tests exercising real shared setup remain explicitly primary-enabled. No application or backend source changed.

Actual API37 disposable emulator with local Auth/Firestore/Functions:

- 47/47 focused primary tests, primary-enabled Debug (92.954 s).
- Same 47/47, default Debug (91.498 s).
- Separate actual signed Android callable E2E test on the primary-enabled baseline: 1/1 (51.64 s).
- Separate Node callable transport: 1/1; actual backend emulator integration 110/110 and Firestore rules 30/30; 165/165 JVM; default APK and test APK builds, lint green.

To reproduce the focused matrix, prepare the checked-in Debug Firebase fixture and local `firebase.primary-checkout-dev.json` emulators per [the rollout guide](../sync/live-rollout.md), using project `demo-bikepart-ci`. Build/install Debug and its test APK with and without `-PprimaryCheckoutEmulator=true`, only on an isolated emulator, then run the same classes with `adb shell am instrument -w -r -e class CLASS_LIST com.nadim.bikepart.debug.test/com.nadim.bikepart.ShopTestRunner`. The class list is all `Primary*Test` classes in the Android test source except `PrimaryCheckoutCallableEmulatorTest`, which requires the separate callable test configuration and three explicit emulator ports. Verify the instrumentation output says `OK (47 tests)`, not merely the shell exit status. For the signed callable integration use [the local Firestore guide](../../tools/firestore/README.md).

No real Samsung phone, hosted shop, published release or Production backend was tested.

## Finding R-03: fence self-requested access to a real shop and verified email

Local RED reproduced three previously admitted pending writes: a matching but unverified email, a membership descendant under a nonexistent shop, and an oversized matching email claim. Each returned HTTP 200 in the local Firestore test. None granted checkout or Admin access by itself, but they allowed untrusted identity in the Admin approval queue or orphaned documents (including a potential notification/storage abuse path).

The pending self-signup validator now requires the shop root to exist, the authenticated token's verified-email claim to be true, and a matching nonempty email of at most 254 characters. UID, inactive pending role, empty permissions, exact field types and server timestamp rules remain; the existing Admin approval and immutable approved role rules are unchanged. This does not enforce a new live authentication provider or revoke any existing membership. Real Google sign-in supplies the verified identity; the Android emulator test uses local email/password only as a controlled fixture.

Verification on local Firebase only:

- All 3 new rules tests failed as expected on the previous rules, then passed; full combined rules suite 33/33 and backend integration 110/110, no skips.
- Actual API37 Android onboarding 1/1: unverified pending request denied, no pending record created; real Auth emulator verification code applied, fresh token obtained; verified self request saved as pending, then Admin approval unlocked membership.
- Node `npm --prefix functions audit --omit=dev --json` reported zero known vulnerabilities (Dec 31, 2026; registry result, not a security guarantee). 165 JVM, app/test APK, lint checked.
- Existing permission tests continue to cover denied self-granted role, foreign UID, inactive access, private prices and legacy stock writers. No claim that the whole rules set is exhaustively secure; no hosted rules were deployed.

References: [Firebase Security checklist](https://firebase.google.com/support/guides/security-checklist), [Authentication emulator](https://firebase.google.com/docs/emulator-suite/connect_auth), [local verification-code REST API](https://firebase.google.com/docs/reference/rest/auth/).

## Finding R-04: Release Firebase project and source-set identity

Actual Gradle resource generation previously accepted a synthetic Debug project's JSON when its package was changed to the Release package. It also accepted a module-root fallback when the Release source-set file was absent (forced task rerun). This could package a Release variant with the wrong Firebase project, even with the correct application ID.

The Release Google Services task now consumes only `app/src/release/google-services.json`, after validating the declared Production project `bikepart-e0528`, numeric project number, unique matching Android package, consistent Android app ID, nonempty key and exactly one matching web OAuth client. Debug and Staging remain isolated. Validation errors are generic, not raw JSON or credentials. This checks local configuration consistency; it cannot prove actual hosted identity, key ownership, registered signing certificate or live access.

Verification: `bash tools/ci/test-release-firebase.sh --offline` in an isolated checkout rejected missing configuration, module-root fallback, wrong project, wrong package, inconsistent app ID, duplicate matching client, wrong/missing OAuth, missing key and malformed JSON. The correctly shaped synthetic fixture generated the expected project and Google sign-in resources. All cases also passed with configuration cache enabled. Debug and Offline Staging resource generation and Release BuildConfig generation passed with the Release configuration absent. The test is now part of PR CI; no real release configuration, signing, build installation or hosted service was used.

## Finding R-05: prepare an inactive, isolated Production callable source

The original primary callables were packaged only for Staging. Release must
not simply turn on its Android flag against a missing or mismatched server.
A separate Production-only entry and local SHA-stamped builder make
**no hosted changes**: both use the existing signed authority service with
the same 24 callable names, distinct codebase/configuration and fixed Production
identity. Runtime activation defaults false; the Staging flag, emulator hosts,
wrong project, missing Cloud Run markers, key files or another account are
rejected before initialization. Discovery itself is lazy. Existing Staging
source and default metadata Functions entry remain unchanged.

Local source tests validate invalid runtime environments and exact callable
export parity without initializing a real SDK app. All 269 Functions unit
tests, 110 backend integration tests and 33 Firestore rules tests passed
against local synthetic emulators; no skipped tests. CI also builds the
source-only artifact from the commit, compares all packaged file bytes to Git
(except the intentional package entrypoint), and tests wrong-project rejection.
This is not a deployed or usable Production backend. The planned dedicated
account is not created or granted roles. [Rollout prerequisites](../sync/live-rollout.md#production-source-preparation-inactive-not-deployment)
include real device drills, actual authorized IAM/project review, hosted
rollout approval, photo/backup requirements and a signed candidate.
Release runtime remains off and main untouched.

## Finding R-06: keep large-catalog picker input responsive

The actual cart/manual picker diagnostic with a 50,000-item snapshot
reproduced 7,982/8,413 ms maximum sampled main-looper gaps. Existing
synchronous search preparation and filtering were on the UI thread. Both
pickers now use a shared background preparation/filter helper and only
current snapshot/query products. While pending, show a truthful search
status; existing selection, availability and query semantics remain.

Same API37 emulator and fixture: final gaps 855/627 ms, field reachability
251/160 ms versus 9,806/4,394 ms, initial results 4,709/3,828 ms. A second
after run showed similar direction. See [measurement and test details](background-picker-search.md).
Actual 47 Android tests pass, including equal-but-distinct snapshot key,
updated item selection and existing theme/large-font metadata. The key
regression reproduced a timeout with structural equality, then passed.
No physical device, release frame benchmark or zero-jank claim.

## Finding R-07: raw activated Room generation was outside database exclusion

`ShopStorage.database(generation)` returns an absolute path under
`filesDir/shop-activations/`. The journal, sidecar files, blobs and recovery
copies share that file tree. Existing exclusions targeted the Android
database domain, not this location. Legacy backup, modern cloud backup and
device-to-device transfer now all exclude that file directory recursively.
No stored files moved or deleted, no backup format or stock contract change.

JVM RED reproduced the missing exclusion. Actual packaged-resource test
checks the real activated path plus WAL/SHM and journal; 24/24 emulator
storage/restore validation tests passed. [Review note](activated-shop-system-backup.md)
records separate RestoreWorkflowTest fixture timeouts. Follow-up
[restore verification](verified-restore-workflow.md) uses actual verified
local Auth, isolates retired-generation sync and Drive completion cleanup,
and preserves the restore row's accessible date/count text. The new
generation may not write until setup re-verifies. No physical/OEM backup
transport or hosted change.

## Finding R-08: Stock search can hang on an equal replacement snapshot

The real Stock route prepared results using a structural effect key but
accepted only the exact current snapshot reference. A synthetic equal copy
reproduced the indefinite Searching state (10-second actual Android test
timeout). Reusing the existing picker snapshot-identity key makes both
preparation and results refresh safely. See [review note](stock-search-snapshot-identity.md).
No stock contract change or new physical-device latency guarantee.

## Finding R-09: private archive and initial photo files fell outside OS backup exclusions

The `ShopStorage` initial product photo path is `filesDir/product-photos/`.
Local ZIP captures (including customer contacts, private prices and sales),
partials and pin metadata live in `filesDir/local-backups/` for both initial
and activated generations. Despite R-07's activated-generation exclusion,
these separate file trees were still eligible for automatic system backup or
phone transfer. Android OS copy is not the approved, verified BikePart backup
or new-device setup. Explicit ZIP capture, export and managed or classic Drive
backup remain unchanged; no local file is moved or deleted. The new exclusions
cover legacy backup, modern cloud backup and device transfer. See
[Android Auto Backup](https://developer.android.com/identity/data/autobackup)
and [review note](private-shop-backup-exclusion.md).

## Finding R-10: SDK authentication preferences were eligible for system transfer

The app explicitly excluded two named BikePart preference files, but the
Firebase Auth SDK generates its own SharedPreferences names at runtime. Android
system backup includes shared preferences by default. Transferring an old SDK
session can undermine the expected fresh-phone sign-in boundary even though
server membership and primary authority still require separate verification.
Exclude the shared-preference domain in legacy, cloud and device-transfer
rules. Existing app-owned preferences are only installation-local update and
verified membership metadata; business settings remain in Room and deliberate
BikePart backup flow. See [review note](auth-session-system-backup.md).

## Finding R-11: release capability and App Check decisions are still open

The managed photo/portable backup client and Functions paths remain Staging-only.
The current GitHub APK release does not install App Check, and the custom HTTP
callable transports must explicitly attach its token before any enforcement.
[Capability and abuse-protection gates](production-capability-gates.md) records
source evidence, first-release feature decisions, environment isolation, the
recommended off-Play attestation policy and physical/hosted acceptance. No flag,
SDK dependency, hosted setting, IAM, provider or app distribution was changed.

## Finding R-12: keep barcode target lookup responsive

A 50,000-product Android emulator diagnostic exposed main-thread filtering and
label creation in barcode linking/reassignment. Background snapshot/query
search and visible-row formatting improved field reachability from 2,362 ms
to 447–511 ms across three after runs. Initial/query timing varied; physical
performance remains unverified. Seven actual Android tests, two separate
template-enabled tests, 167 JVM tests, APK and lint passed. A scanner workflow
fixture failure reproduced on untouched develop; resolved by R-13 below.
See [measurement and review](barcode-target-search-responsive.md).

## Finding R-13: restore scanner acceptance coverage

The legacy scanner instrumented test depended on obsolete form navigation,
an old inline stock history label, and an unverified phone fixture. Updated
the tests for the current Home scanner and separate product/history routes,
without changing app runtime. On develop 51094c34, 13 actual Android
scanner/catalog tests passed with two template-only assumptions skipped.
See [scanner test review](scanner-current-workflow-tests.md) for evidence and limits.

## Finding R-14: fail closed for unknown raw Android backup paths

The earlier path-specific rules did not exclude all documented Android backup
domains, and the base manifest still opted into automated system backup. Because
BikePart has its own verified portable backup, disable the system opt-in and
exclude entire raw domains in legacy, cloud and device-transfer rules. This
protects against future or leftover SDK files without changing explicit
backups. See [review note](system-backup-deny-raw-data.md).

## References

- [Android core app quality guidelines](https://developer.android.com/docs/quality-guidelines/core-app-quality): visual quality, accessibility, compatibility, stability, performance and platform behavior.
- [Firebase launch checklist](https://firebase.google.com/support/guides/launch-checklist) and [security checklist](https://firebase.google.com/support/guides/security-checklist): environment isolation, configuration, access control, IAM, abuse prevention and operational readiness.
- [Primary Connected Staging drills](../sync/primary-connected-staging-drills.md) and [release candidate checks](../releases.md#check-the-exact-candidate-before-tagging).

Update this matrix with exact commit/test results and separate source review, synthetic device tests, and actual hosted/physical evidence. Resolve real defects in focused PRs. Do not mark an untested requirement as passed.


### IAM/Approval Hub release boundary
The [source cutover and exact staged rollout guide](iam-final-cutover.md) is the current permission lifecycle reference. The reviewed registry, shared grant writer and Approval Hub are locally enabled candidates only; ordinary hosted activation and physical device acceptance remain separate. A current Admin must retain management access after verified Rules-first rollout and reviewed revision initialization. Require exact green IAM contract, Functions and Android PR checks, real local Rules/transaction/UI evidence, and then the approved [physical Staging drills](../sync/primary-connected-staging-drills.md). Synthetic results alone do not establish retail deployment readiness.

## Finding R-15: verify privacy boundaries after APK packaging

The source-level raw backup regressions do not prove the final manifest or
the XML resource selected by the package merger. The new
[packaged APK privacy guard](packaged-apk-privacy-boundaries.md) checks actual
Debug and Offline Staging APKs in PR CI and the signed Release APK in its
existing build workflow. It follows the packaged resource ID (not a guessed
source filename), verifies whole-domain exclusions in legacy/cloud/device
transfer, exact Debug loopback policy, private FileProvider and Release
messaging, and variant-specific network/debuggable attributes. Six focused
guard tests pass; 198 Debug JVM tests, both assemblies, Debug lint and
freshly packaged Debug and Offline Staging APK checks pass. No hosted
change, signed Release build or real OEM device-transfer test performed.

## Finding R-16: restore checkout and cart regression coverage

On develop `aff45a963deb9fd763e2376cd15b416f5dd3628d`, a fresh API 37 Debug run initially passed 34/40 tests. The five checkout UI cases encountered Android's notification-permission prompt without a Compose root; the cart case selected a non-unique daily draft label. Repair test setup and selectors, not product behavior. The corrected two classes pass 10/10, followed by a fresh 40/40 full run in 159.497 seconds. No skipped tests or AndroidRuntime crash. Actual disposable Auth/Firestore/Functions and compiled rules also passed 148/148 and 37/37, respectively, on the same base. See [review note](checkout-cart-regression-fixtures.md). These are synthetic emulator results, not real Staging/Production or physical two-phone acceptance.

## Finding R-17: restore backup and recovery regression coverage

On develop `0ee69c9942e3844810612015248e6660a09dee39`, the initial API 37 Debug run passed 36/44 cases. Seven legacy UI fixtures failed before the expected screen; one portable HTTP deadline test lacked the required local Auth port. Use the verified Admin fixture and grant the notification permission, allow a temporary absence of a Compose root, and wait for the exact Drive target to load before asserting enabled controls. The old test named Staff actually used Admin; keep its capture assertions and name the real role. Final fresh run passed all 44 cases in 157.328 seconds, including interrupted activation, retention, local and portable integrity, restore UI and real socket cancellation. No skips, app crash, app runtime changes, or hosted verification. See [review note](backup-restore-regression-fixtures.md).


## Finding R-18: redact raw database failure logs

On develop `56de966cb284314777e9b495c7d860b0ccea2b5d`, two ViewModel paths forwarded database exceptions to Timber, which prints raw exceptions in Debug and Connected Staging. Replace both with fixed stage warnings, retaining identical recovery and UI error handling. 199/199 JVM tests passed, Debug and test APKs built, and lint passed. Targeted API 37 persistence/restore tests initially passed 9/10 (intermittent dialog visibility assertion), then 10/10 without modifying the APKs. No app crash or actual exposure demonstrated. See [review note](database-failure-log-privacy.md).


## Finding R-19: patch Guava in the Android runtime dependency graph

On develop `a7834418e0733291916bae142d3e0e3179aa68ca`, the resolved release runtime graph contained 245 unique coordinates including Guava 33.6.0-android (CVE-2026-102554). An Android-edition dependency constraint selects 33.7.2-android; the only other resolved version change is jspecify 1.0.1. A local OSV Maven snapshot comparison of the updated graph found no remaining matched affected versions; this is not comprehensive vulnerability assurance. 199 Debug JVM tests, Debug/test APK and lint passed; 18/18 actual API 37 local Firestore sync and setup tests passed. No signed Release or real hosted testing. See [review note](guava-runtime-security.md).


## R-20: final local accessibility, navigation and device regression gate

On clean develop `5e5b4d9af9ff41bd980acfd78681c9a7d54cf67b`, the actual Debug and
instrumentation APKs built successfully. A disposable API 37 Android emulator
and isolated Auth/Firestore/Functions project `demo-bikepart-ci` ran **73/73**
tests in 214.397 seconds, with 73 successful instrumentation statuses, no skipped
or failed cases, and no AndroidRuntime fatal exception captured. The 16 selected
classes were:

- GoogleAccountAccessibilityTest, ProductDetailsPresentationTest,
  ShopNavigationMotionDeviceTest, ShopReducedMotionDeviceTest,
  SyncStatusAccessibilityTest, UpdateProgressAccessibilityTest.
- receipt.SaleReceiptReadabilityTest, receipt.ReceiptShareConsentUiTest,
  receipt.ReceiptImageSharingTest.
- ScannerChromeTest, ScannerTorchToggleTest, CameraWorkspaceRestorationTest,
  CameraGalleryDraftTest, DurableCameraDraftTest, DurableCameraLaunchTest,
  DurableCameraRouteTest.

This is an actual Android test run, not a test APK compilation result or
a claim of universal accessibility/device compatibility. No app/runtime/UI
change was needed. Together with R-16 through R-19 and the earlier phased
evidence, it completes the planned local audit of identified repository gaps.
The separate runs were on the exact commits specified in each finding, not
one single exhaustive regression suite or a signed Production APK.

## First-release acceptance: outstanding gates

Do not tag, publish, enable Production runtime, deploy or change credentials
based solely on this audit. Record pass/fail/not tested, candidate commit and
APK hash, environment, device and observed result for each gate:

- [ ] Owner confirms first-release capabilities and distribution channel;
  choose managed photo/portable backup versus an explicitly verified
  alternative, and the App Check provider/rollout policy. See
  [capability and abuse-protection gates](production-capability-gates.md).
- [ ] Two authorized physical Connected Staging phones complete the
  [primary drills](../sync/primary-connected-staging-drills.md): verified
  sign-in, permission changes, last-unit contention, network loss/reconnect,
  retry/restart, replacement/recovery, and matching stock/receipt history.
  Test approved virtual/sample shop data only. Verify Approval Hub/IAM
  decisions and token binding with push disabled, then separately authorize
  a restricted Staging delivery test. Confirm real push receipt, fallback and
  retry before keeping delivery enabled. See the
  [notification acceptance checklist](staging-approval-notification-checklist.md);
  emulator push or source checks do not establish delivery.
- [ ] Verify required photo, backup and recovery workflows on physical
  Staging devices (real provider consent, cross-device photo equality,
  portable backup capture/restore/revoke). Verify TSC TE244 USB/OTG receipt
  and label printing on intended hardware; a generated image is not a print.
- [ ] Verify intended physical-device accessibility, camera/scanner,
  startup/frame/memory and stability, including a lower-resource phone.
- [ ] Obtain separate scoped Production backend and IAM approval. Prepare
  exact project identities, least-privilege runtime, matching rules/indexes,
  disabled-by-default source and any required capabilities; independently
  verify rollout, reversibility, abuse protection and operational monitoring.
  No hosted Production action was performed by this audit.
- [ ] Build and verify the exact signed release candidate with the approved
  runtime flags and matching backend; exercise packaged privacy/signing and
  update/rollback checks in [release guide](../releases.md#check-the-exact-candidate-before-tagging).
  Complete applicable distribution/privacy declarations and obtain the
  owner's explicit release approval. Apply the Room schema freeze procedure
  only after the first actual Production publication.

These items are not passed by local tests. They require capability decisions,
physical test access or separate hosted/release approval, not repeated
local checks. The product remains **not production-ready** until all
applicable first-release gates have verified evidence.
