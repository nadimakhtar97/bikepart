# v2 live-sync backend deployment — 2026-12-11 (K1–K4 artifact)

> Historical evidence only. This predates the current strict primary checkout authority and is not an active rollout or stock-write guide. See [ADR 0012](../adr/0012-primary-checkout-authority.md).

Operator-authorized redeploy of the coverage completed by K1/K1b, K2, K3 and K4 to the
exact approved project. This record covers the **code/config deploy only**; v2 is still
inert (no `sync/live` marker), no data was written, and activation remains gated.

## Authorization in force

| Item | Value |
| --- | --- |
| Project | `bikepart-e0528` (operator-stated, not inferred; same id as `app/google-services.json`) |
| Deploy principal | `nadimakhtar97@gmail.com` (`firebase login:list`) |
| Billing | Blaze, owner Nadim Akhtar, ceiling ₹200/month (recorded 2026-12-10) |
| Region | `asia-south2` — the Firestore `(default)` database `locationId`; re-read this run |
| Targets | `firestore:rules,functions,firestore:indexes` — no other targets, no defaults |
| Artifact | commit **`ee30a32`**, tag **`live-sync-backend-2026-12-11`** |
| Rollback | authorized for the pre-activation window |
| Activation | **not** part of this authorization beyond the operator's 2026-12-11 "full greenfield" choice; see *Activation still blocked* |

## Deployable diff versus the 2026-12-10 deploy (`b63780e` → `ee30a32`)

| Path | Change | sha256 |
| --- | --- | --- |
| `functions/src/validate.mjs` | accepts `productPhotos-<uuid>` (private audience, complete-manifest shape, `products-<uuid>` dependency, delete keeps prior fields) | `4c71cf12a14319c32bc175e4a438f5ffaf5ad4b8dc6acdc1725fe6e51c6ceead` |
| `functions/test/schema.test.mjs` | productPhotos validation cases | — |
| `functions/test/replication.test.mjs` | productPhotos audience/leak cases | — |
| `functions/README.md` | states the implemented cart/photo/table-coverage surface and the still-gated families | `756da093a953accc93a3c87bcbe42b63bcd4417399eeada791ed8e512ee73f37` |
| `tools/firestore/live-sync-migrate.mjs` | pre-activation legacy-intent resume compares heads at the epoch it writes to | — |
| `tools/firestore/live-sync-migrate.test.mjs` | resume regression case | — |

`firestore.rules` and `firestore.indexes.json` are **byte-identical** to the 2026-12-10
deploy (`firestore.rules` sha256 `20bbc03fadb8442234b946b5d337a08267bf47eda78bcfe0c7e8898495e32f2e`,
`firebase.json` `f59eac53e3377633940b3bac2280406d4f2c679d53d201dbd36a826b99f7e261`,
`firestore.indexes.json` `c84d4c7678bb3cc436d348907a3fa85d630c817b9c1e195a9bf2bbecfa6f46ff`),
so no client rules contract changed in this deploy.

## Preflight gates (all green before deploy)

| Gate | Result | Evidence |
| --- | --- | --- |
| Auth + project | ✅ | `firebase login:list` → `nadimakhtar97@gmail.com`; deploy accepted `--project bikepart-e0528` |
| Six GCP APIs | ✅ | `cloudfunctions`, `eventarc`, `run`, `cloudbuild`, `artifactregistry`, `cloudscheduler` all `ENABLED` (Service Usage GET, this run) |
| Functions unit | ✅ | `npm --prefix functions run test:unit` → **45/45**, 0 fail, 0 skip |
| Migration tooling | ✅ | `node --test tools/firestore/live-sync-migrate.test.mjs` → **18/18**, 0 fail |
| Rules permissions (isolated Firestore emulator 8380) | ✅ | `tools/firestore/permissions.test.mjs` → **16/16**, script exit 0, on a copy of `firestore.rules` whose sha256 equals the deployed ruleset |
| Table coverage gate | ✅ | `:app:testDebugUnitTest --tests LiveTableCoverageTest` → tests=4 skipped=0 failures=0 errors=0 |
| Rules vs deployed client | ✅ (vacuous by construction) | the rules bytes are unchanged from the 2026-12-10 release, which was verified permissive for the deployed APK |

## Deploy run

```
firebase deploy --only firestore:rules,functions,firestore:indexes --project bikepart-e0528 --force
```

`--force` only acknowledges the exports' `retry: true` failure policy (retries are billed, up to
7 days per failure); it adds no targets. Output: rules compiled and released, indexes deployed,
functions source uploaded, all five functions updated successfully.

## Deployed versions (read back from provider APIs, not from local files)

| Surface | Version |
| --- | --- |
| Firestore release | `projects/bikepart-e0528/releases/cloud.firestore`, `updateTime 2026-12-11T10:11:45Z` |
| Active ruleset | `rulesets/4204096e-e5fb-424a-ad5a-ddba2f3952e7` (unchanged); downloaded `firestore.rules` sha256 `20bbc03f…` = byte-identical to the committed file |
| Index | `collectionGroups/sync/indexes/CICAgOjXh4EK`, `COLLECTION_GROUP`, state `READY` |
| `liveRequestCreated` | `asia-south2`, rev `liverequestcreated-00002-voc`, ACTIVE, updated `2026-12-11T10:12:29Z` |
| `livePublicRecordWritten` | `asia-south2`, rev `livepublicrecordwritten-00002-din`, ACTIVE, `2026-12-11T10:12:27Z` |
| `livePrivateRecordWritten` | `asia-south2`, rev `liveprivaterecordwritten-00002-jaf`, ACTIVE, `2026-12-11T10:12:27Z` |
| `liveDependencyCommitted` | `asia-south2`, rev `livedependencycommitted-00002-zeh`, ACTIVE, `2026-12-11T10:12:17Z` |
| `liveReconcile` | `asia-south2`, rev `livereconcile-00002-wel`, ACTIVE, `2026-12-11T10:12:26Z`; scheduler job `firebase-schedule-liveReconcile-asia-south2` ENABLED, `every 5 minutes` |
| Runtime | Node.js 22, 2nd gen, service account `396158866558-compute@developer.gserviceaccount.com` |

### Artifact-content proof

The deployed source archives were downloaded from
`gs://gcf-v2-sources-396158866558-asia-south2/<fn>/function-source.zip` and their `src/validate.mjs`
hashes to `4c71cf12a14319c32bc175e4a438f5ffaf5ad4b8dc6acdc1725fe6e51c6ceead`, equal to the
committed file and to the working tree; it contains the `productPhotos` record type. `README.md`
in the archive hashes to `756da093…`, equal to the committed README. Checked for
`liveRequestCreated`, `liveReconcile` and `livePrivateRecordWritten`; all five functions are
packaged from the same upload.

## Live state after the deploy (read-only)

| Check | Value |
| --- | --- |
| `shops/bikepart-shop/sync/live` | **HTTP 404** — v2 is inert |
| `shops/bikepart-shop` | 200 |
| `sales` | 4 |
| `stockBalances` | 1 |
| `stockCheckoutAttempts` | 4 |
| `roomCatalogEdits` | 1 unsettled legacy intent |
| `members` | 1 |

Counts match the pre-deploy footprint: the deploy wrote no Firestore data. The shop app keeps
running the pre-v2 protocol unchanged.

Recovery checkpoint on file from earlier today:
`C:/Users/somyp/BikePart-recovery/j8-2026-12-11/bikepart-shop-checkpoint.json`
(17 documents, sha256 `260693d9…`, fields-only `c70e1eb6…`, restore rehearsal passed on an
isolated emulator). Because the shop keeps writing, a **fresh** checkpoint must be captured
immediately before any activation write.

## Rollback targets (pre-activation window)

| Surface | Rollback |
| --- | --- |
| Functions | redeploy `b63780e` / tag `live-sync-backend-2026-12-10` → revisions `liverequestcreated-00001-kav`, `livepublicrecordwritten-00001-fet`, `liveprivaterecordwritten-00001-tih`, `livedependencycommitted-00001-lob`, `livereconcile-00001-hug` |
| Rules | no change needed — release still points at `rulesets/4204096e…` |
| Indexes | no change — `CICAgOjXh4EK` unchanged |
| Data | none written by this deploy, so no data rollback applies |

## Activation still blocked (not performed)

1. **No phone-origin export.** `--activation PROJECT SHOP SOURCE_JSON` needs an export
   (`{datasetId, revision, payload}` with a non-empty `products` array). No such file exists on
   this host; only `emulator-5554` is attached. The producing control is deleted in the current
   dirty app tree and present at `ea3ad6c`/`b63780e`.
2. **`lifecycle-restore` was unattested at deploy time** — Drive restore of v2 evidence was
   unproven then. K5 closed this on 2026-12-11 with emulator evidence (see
   [K5 lifecycle-restore evidence](#k5-lifecycle-restore-evidence-2026-12-11)); that key is no
   longer a blocker, and the remaining activation blockers are (1) and (3).
3. The remaining preflight keys would be false evidence while the app-side K1–K4 work
   (`ApplyLiveRecords`, `LiveTableCoverageTest`, schema 23) is still uncommitted in the shared
   checkout.

Nothing was activated, no marker written, no data changed. The v2 collections stay closed while
`sync/live` does not exist.

## Operator follow-up: "there is no data in shop phone to export" (2026-12-11)

Read-only re-verification this run (authenticated as `nadimakhtar97@gmail.com`; GET + aggregation
only, `writes: 0`). Deployed artifact unchanged: commit `ee30a32` / tag
`live-sync-backend-2026-12-11`, rules ruleset `4204096e…` (sha256 `20bbc03f…`), index
`CICAgOjX4EK` READY, five functions at `-00002-*` ACTIVE in `asia-south2`, scheduler ENABLED.

Live state, unchanged since the redeploy:

| Check | Value |
| --- | --- |
| `shops/bikepart-shop` | 200 |
| `shops/bikepart-shop/sync/live` | **404** — v2 inert |
| `roomCatalog/active` | 200 (v1 dataset `9e827612-…` retained) |
| `sales` | 4 |
| `stockBalances` | 1 |
| `stockCheckoutAttempts` | 4 |
| `roomCatalogEdits` | 1 unsettled legacy intent |
| `members` | 1 |

The operator states the shop phone has **no data to export**. That removes the migration premise
but does not make activation executable, for three structural reasons:

1. **The marker must carry a client's datasetId.** `--activation` writes `sync/live` from a
   `{datasetId, revision, payload}` export; `Shop.open` mints a fresh random dataset per install
   (`Shop.kt:129`), so a server-minted or reset dataset binds no client. Even an **empty** catalog
   export is valid input (`parseRoomExport` accepts `payload` with a `products: []` array; the
   seed gate `seedOk = blocking==0 && operations==0` passes with zero products), but the export
   still has to be produced *by the device that will run v2*. No such file is on this host, and the
   producing control (`ui/catalogsync/LegacyCatalogControls.kt`) is deleted in the dirty tree
   (present at HEAD).
2. **Activating flips `legacyWriters → blocked`.** A shop phone still running the pre-v2 build
   would lose its legacy catalog/photo writes while it cannot perform v2 writes — a production
   outage. The K1–K4 app build is still **uncommitted** (`ApplyLiveRecords`, `LiveTableCoverageTest`,
   schema 23 in the shared checkout), so it is not shipped to any shop device.
3. **`lifecycle-restore` is attested for emulator v2 evidence** as of 2026-12-11 (K5); see
   [K5 lifecycle-restore evidence](#k5-lifecycle-restore-evidence-2026-12-11). It is still not
   attested for a physical shop phone, two-device convergence, a real Google Drive account, or
   OS-driven process death.

A server-only wipe cannot fix (1)–(2): it deletes the 4 immutable receipts while the phone keeps
its own local truth, re-opens `legacyCatalogOpen` if `roomCatalog/cutover` is removed, and still
binds no client. Greenfield is only valid after a v2 build is installed on the shop device and
that device emits an export.

Nothing was activated, no marker written, no data changed, no commit or deploy performed this run.
`sync/live` stays 404.

## K5 lifecycle-restore evidence (2026-12-11)

Scope: `BIKEPART_ACTIVATION_PREFLIGHT.checklist['lifecycle-restore']` — kill-after-commit,
mutex/drain serialization, reconnect, permission change, sign-out, and a Drive backup→restore
that preserves a v2 private `productPhotos-<id>` head, its blob and the applied v2 state. All
cases were exercised on `emulator-5554` (API 37, `sdk_gphone64_x86_64`) against an **active v2
marker** (`sync/live` with schemaVersion 2 / minimumClientProtocol 2 / state active /
legacyWriters blocked), not against the legacy pre-v2 path.

| Case | Test entry point | Proves |
| --- | --- | --- |
| Kill after commit, before enqueue | `LiveSyncWorkerTest#processDiesAfterV2PhotoCommitBeforeEnqueuePublishesOnePrivateHead` | A locally committed photo manifest survives `Shop` close/reopen with the same operationId, then the worker and `OutboxSyncCoordinator` publish exactly one Drive upload, one `productPhotos-<id>` intent and one `liveGenerations/<epoch>/requests/<operationId>`, with no legacy manifest or receipt |
| Kill after enqueue, before send | `LiveSyncWorkerTest#processDiesAfterV2PhotoEnqueueBeforeWorkerRunsSendsOneRequest` | After the private head is enqueued and the process dies, recovery sends exactly one request with the enqueued operationId, does not re-upload the blob (per-sha checkpoint) and settles at version 2 |
| Mutex / drain serialization | `LiveSyncWorkerTest#foregroundAndWorkerPhotoDrainsSerializeIntoOneHeadAndUpload` | The real WorkManager worker plus three concurrent foreground `coordinator.drain` calls, with the first upload blocked on a latch, produce one upload, one private-head intent and one request; a later drain adds none |
| Drive backup→restore of v2 evidence | `RestoreActivationTest#driveBackupRestorePreservesV2PrivatePhotoHeadAndSyncState` | A real `DriveBackup.publish`→`restorePoints`→`validateRestore`→`activateRestore` cycle carries the private head's blob and the `product_photo_sync` version, and the portable `live_record_versions` row (`productPhotos-<id>`, acceptedRevision 1, payload version "2"); a replayed older head loses LWW and the next publish continues at version 3 without duplicating the intent |
| Reconnect after offline | `LiveShopSyncEmulatorTest#listenerFailureReconnectsWithoutOpeningSyncScreen` | A transient listener failure reconnects without opening a sync screen, keeps exactly three active registrations, applies the missed revision and cancels every registration on teardown |
| Sign-out / restore / permission change cancel old callbacks | `LiveShopSyncEmulatorTest#signOutRestoreAndPermissionChangeCancelOldCallbacks` | Sign-out, storage-generation replacement and access-revision change stop the old listener before a late commit can mutate Room |
| Membership revocation | `LiveShopSyncEmulatorTest#listenerStopsCleanlyWhenMembershipIsRevoked` | A revoked member's listener stops normally and a later commit is not applied |
| Restart uses the durable cursor | `LiveShopSyncEmulatorTest#cancellationPreventsLateWritesAndRestartUsesDurableCursor` | Cancellation prevents late writes and a restarted listener resumes from the durable checkpoint without double-applying |
| Outbound mutex | `LiveProductOutboundTest#foregroundAndRealWorkerShareTheDrainMutexAndPublishOneCommit` | The foreground and real worker share the drain mutex and publish one commit |
| Outbound reconnect | `LiveProductOutboundTest#sdkOfflineReopenKeepsOriginalIntentAndReconnectDrainsIt` | An offline intent survives reopen and a reconnect drains it once |
| Outbound permission change | `LiveProductOutboundTest#revokedMembershipRetainsWorkAndRestoredPermissionResumesSameOperation` | Revoked work is retained and a restored permission resumes the same operation |
| Outbound sign-out | `LiveProductOutboundTest#catchUpSignOutAfterPageFetchCannotMutateRoomOrEnroll` | Sign-out after a page fetch cannot mutate Room or enroll |

Result: 12/12 cases `OK (1 test)` / `INSTRUMENTATION_STATUS_CODE: 0`; no skips (`-3`) and no
failures (`-2`). No production defect was exposed, so there is no RED→GREEN production fix for
this card; the only earlier failures were fixture mistakes (a missing `photoActorUid` that
prevented the photo-sync row, a missing accepted public product baseline needed to bind the
private-head dependency, and raw SQL reading the pre-restore database instead of the active
restore generation). Those were corrected in the test files, not in production code.

How it was run:

- New and inbound cases: the long-lived Auth/Firestore stack already on 9099/8080 with
  `adb reverse`, `am instrument -e photoAuthPort 9099 -e photoFirestorePort 8080` (or
  `liveAuthPort`/`liveFirestorePort`) and a single `class#method` filter.
- Outbound cases need the `liveGenerations/.../publicRecords` Firestore trigger. The long-lived
  Functions emulator was not producing heads for the test project, so these four were run against
  an isolated `auth,firestore,functions` stack (Auth 9598, Firestore 8581, Functions 5502,
  Eventarc 9312) started with `firebase emulators:exec --project demo-bikepart-permissions` and
  the repo's `firestore.rules`/`functions`. The project id matters: a stack started under a
  different demo project registers triggers for that project while the app writes to
  `demo-bikepart-permissions`. A direct REST probe of the isolated stack produced the trigger
  head in 9 s before the tests ran.
- Build: `assembleDebug` + `assembleDebugAndroidTest` succeeded; `app-debug.apk` sha256
  `e33be800…`, `app-debug-androidTest.apk` sha256 `0eff3d63…`. HEAD was `261d488` and the shared
  checkout stayed at 138 dirty entries; nothing was committed, pushed or deployed.

Evidence is stored in profile scratch `cache/scratch/k5-evidence/` (`new-tests/`, `inbound/`,
`outbound-isolated/`, `VERDICTS.txt`, `SHA256SUMS.txt`); every raw `am instrument` log is kept.

Still not attested, and not implied by this key:

- A physical shop phone (this is emulator-5554 only) and OS-driven process death (the tests use
  `Shop` close/reopen as the process-death model).
- Two-device convergence on real hardware for the lifecycle cases; the existing convergence
  fixtures are the emulator/Room pairs used by the K1–K4 cards.
- A real Google Drive account and real network loss; the restore case drives the production
  backup/restore code through the `MemoryDrive` transport, and the reconnect cases inject a
  transient listener failure rather than losing Wi-Fi.
- Activation itself. `sync/live` stays absent, no seed, no marker, no data or billing change.

## J8 activation attempt: emulator as the shop device (operator option B), 2026-12-11

Read-only run after the operator confirmed option **B** ("confirm emulator-5554 is the shop
device so I greenfield/activate there"). `writes: 0`; no deploy, no commit, no marker, no data
change. The deploy half is unchanged and was re-verified from the provider APIs; the activation
half still cannot execute, for two reasons recorded below.

### Deployed versions (re-read 2026-12-11T11:58Z, unchanged)

| Surface | Value |
| --- | --- |
| Rules release | `projects/bikepart-e0528/releases/cloud.firestore`, updateTime `2026-12-11T10:11:45.411225Z` |
| Ruleset | `4204096e-e5fb-424a-ad5a-ddba2f3952e7`; deployed source sha256 `20bbc03fadb8442234b946b5d337a08267bf47eda78bcfe0c7e8898495e32f2e` = byte-identical to the working `firestore.rules` |
| Index | `collectionGroups/sync/indexes/CICAgOjXh4EK`, `COLLECTION_GROUP`, `READY` |
| Functions (`asia-south2`, all `ACTIVE`) | `liverequestcreated-00002-voc`, `livepublicrecordwritten-00002-din`, `liveprivaterecordwritten-00002-jaf`, `livedependencycommitted-00002-zeh`, `livereconcile-00002-wel` |
| Scheduler | `firebase-schedule-liveReconcile-asia-south2`, `every 5 minutes`, `ENABLED` |

### Live shop state (read-only)

`shops/bikepart-shop/sync/live` → **404** (v2 inert). Collection ids present: `members`,
`roomCatalog`, `roomCatalogEdits`, `roomCatalogGenerations`, `sales`, `stockBalances`,
`stockCheckoutAttempts`. Counts: members 1, sales 4, stockBalances 1 (`onHand 11`, revision 4,
datasetId `9e827612-1173-4ded-95fd-baa611e80a89`), stockCheckoutAttempts 4, `roomCatalog/active`
(generation `1def7bbb-b185-4378-848b-2dbbfd19df25`, `pageCount 1`, **no page document**),
`roomCatalog/cutover` phase `activated`.

The one legacy catalog intent is `roomCatalogEdits/1def7bbb…/records/makes-2c1b956b-…`
(revision 2, retired `Hero`). It has a matching success receipt
`receipts/62c861b0-0cb7-4f90-a248-8280a8c367ea` (same `recordKeys`, no `conflict` field) written
`2026-12-10T17:50:56Z`. Earlier records that called it "unsettled" are corrected here: it is
acknowledged by the legacy client, but never converted to a v2 head (no `liveGenerations`).

### Recovery checkpoint (fresh, current)

GET-only walk of every collection under the shop to depth 4, raw typed `fields` retained:
16 documents, captured `2026-12-11T11:58:37Z`.

- File: `C:/Users/somyp/AppData/Local/hermes/profiles/orchestrator/cache/scratch/j8/bikepart-shop-checkpoint-2026-12-11.json`
- Canonical digests (`scratch/j8/checkpoint-hashes.json`): full `e1244405c69f882b7999f4b236f0d773d4a73ed5aa4ddde94dadcc29b351b070`,
  fields-only `9651c5c30b7744c6ecf298eeb3f0bc3f8ed95ff1093a6a3541bec6b2c41d633b`,
  file body `b25d04a81a1ec77dc2ffdf995107f01195a00ad062b834465e4162e8d4c9430d`.

This does not replace the earlier 17-document checkpoint at
`C:/Users/somyp/BikePart-recovery/j8-2026-12-11/bikepart-shop-checkpoint.json` (deterministic
sha256 `260693d9…`) and its passed isolated restore rehearsal; it is the current-state capture and
the recovery point for any later wipe.

### Blocker 1 (new, decisive): no production-authenticated client exists on this host

The activation marker must carry the dataset id of the device that will run v2, because
`readLiveCheckoutFence` rejects any marker whose `datasetId` differs from the caller's local
dataset (`sync/LiveCheckoutFence.kt:38`) and `ActiveShopProtocol` never adopts a dataset
(`sync/ActiveShopProtocol.kt:11`, "Read-only, authoritative verification. Never adopts a dataset
or activates v2"). Verified on this host, all read-only:

| Check | Result |
| --- | --- |
| `adb devices` | only `emulator-5554` |
| `adb -s emulator-5554 shell dumpsys account` | `Accounts: 0` (history shows three `account_add` calls in December, none present now) |
| Debug app launched on the emulator | shows **Google account / Sign in with Google** (screenshot `scratch/j8/emulator-app2.png`) |
| App sign-in code paths | Google only: `ui/account/GoogleAccountRoute.kt:97` `signInWithGoogleToken`, `:199-200` `signInWithCredential(GoogleAuthProvider…)`; no email/password, anonymous or custom-token path anywhere in `app/src/main` |

So neither the per-phone export nor the client binding can be produced here: an export minted by
an unauthenticated emulator install would bind a dataset that no credential-holding device
adopts, and the app cannot read or write `bikepart-e0528` until the owner's Google account is on
the device. The shop's single `members/rTmVqdTQMHhNHvNBJ9wmiWESRvD2` (Admin) is intact, so a
signed-in owner would open the shop normally.

### Blocker 2: `ui-end-to-end` has no two-instance evidence yet

The rollout checklist row requires "two instances update Room-backed screens; light/dark; large
text". Existing evidence covers the halves, not the loop: a second Firebase client commits and
the shipped listener updates Room (`LiveShopSyncEmulatorTest#publicCommitUpdatesExistingRoomProduct`),
Room changes propagate to the shipped screens (`LiveSyncReactiveScreensTest#stockSearchDetailsPickerAndReceiptObserveRoomChanges`),
and light/dark/200% on the status screen (`SyncStatusAccessibilityTest`). No single test drives
instance A's outbound intent through the backend into instance B's Room and asserts instance B's
screen. Carded as K6, linked as a J8 parent; `--activation` fails closed with
`preflight-checklist-incomplete` until it is green.

**Resolved 2026-12-11 by K6** — the loop now exists and ran green twice; see
[K6 two-instance end-to-end evidence](#k6-two-instance-end-to-end-evidence-2026-12-11). The
key can be attested for that emulator scope; Blocker 1 (no production-authenticated client)
still blocks activation itself.

### Tool note for the greenfield path

`inventory()` adds `live-marker-missing` whenever `roomCatalog/active` exists without
`sync/live` (`tools/firestore/live-sync-migrate.mjs:556-558`), and `remote-dataset-mismatch` for
any retained `cutover`/`offline` dataset id different from the Room export. A greenfield
activation therefore requires deleting the v1 state first (`roomCatalog/active`,
`roomCatalog/cutover`, `roomCatalogEdits`, the 4 `sales`, the `stockBalances` row and the 4
`stockCheckoutAttempts`), which is authorized by the operator's "wipe all server data then
activate" but was **not** performed: deleting four immutable receipts to activate a marker no
authenticated device can adopt is net harm, so the wipe waits for the client identity.

### Ordered path to green

1. Put the owner's Google account on `emulator-5554` (Settings → Passwords & accounts → Add
   account → Google) while the app is installed — or attach/authorize a phone already signed in
   as `nadimakhtar97@gmail.com`.
2. Clear app data once, open the shop so `Shop.open` mints the fresh dataset, and export
   `{datasetId, revision, payload}` from that install (the I7 retirement deleted the cutover UI
   from the working tree, so this needs a reviewed export helper or a HEAD-based build — say
   which).
3. Run `--activation` with the ten-key `BIKEPART_ACTIVATION_PREFLIGHT`, after K6 is green, on a
   quiet shop; then perform the authorized wipe and write the single `sync/live` marker.
4. Verify marker read-back, `legacyWriters: blocked` on the client, and no legacy write.

Nothing in this section deployed, wrote, committed or activated anything.

### K6 two-instance end-to-end evidence (2026-12-11)

Closes Blocker 2: one test now drives instance A's real outbound intent through the Functions
emulator into instance B's own Room and asserts instance B's shipped screen.

- Test: `app/src/androidTest/java/com/nadim/bikepart/LiveProductOutboundTest.kt`,
  `twoInstancesPropagateThroughRoomBackedScreens`.
- Environment: `emulator-5554` (API 37), isolated `auth,firestore,functions` stack started with
  `firebase emulators:exec --config <repo>/k6-emulators.json --only auth,firestore,functions
  --project demo-bikepart-permissions` (Auth 9598 / Firestore 8581 / Functions 5502 / Eventarc
  9312, temp config deleted after), HEAD `261d488` plus the shared working tree. Codex delegation
  ran on `--profile go` (`deepseek-v4.1-flash`, provider `opencode-go`).
- What it proves: instance A's `Shop.writeCatalog` edit is queued, enrolled and drained by the
  real `LiveProductOutboxDrain`; the Functions trigger (`liveRequestCreated`) accepts it into
  `results/<operationId>` and a `publicCommits` revision. Instance B is an independent
  `FirebaseApp` with its own anonymous uid seeded as a member and an independent `Shop.open` Room
  database that adopts the same dataset; the real `LiveShopSync` listener applies that commit into
  B's Room, B's `live_sync_outbox` stays at 0 rows (no echo), and the shipped `MainActivity`
  launched on B's database shows A's new title on the Stock screen.
- Result: two consecutive runs `OK (1 test)` / `INSTRUMENTATION_STATUS_CODE: 0`, 0 skips
  (no `-3`). Raw logs and the launcher script live under
  `C:/Users/somyp/AppData/Local/hermes/profiles/orchestrator/cache/scratch/k6-evidence/`
  (`two-instance-test.log` sha256 `8dc2de37…0b68ae2` for the second run).
- Reproduction findings, all environmental rather than product defects:
  1. The stale `%TEMP%/hub-demo-bikepart-permissions.json` locator left by the long-lived
     suite makes a second suite under the same project register its Functions triggers with the
     other hub, so no `requests`/`publicRecords` trigger fires (writes commit; no
     `publicHeads`/`results`). Moving that locator aside for the isolated run (and restoring it
     after) makes triggers fire in 7–21 s.
  2. Instance B must build its `LiveShopSync` from its own `FirebaseFirestore` client
     (`phoneBStore.collection("shops").document(shopId)`). `ActiveShopProtocol.verify` runs its
     consistency transaction through that client; a staff user may not read another member's
     document, so a listener built on A's client returns false and exits silently.
  3. REST fixture ids used to seed `datasetId`/`epoch` must be UUID-shaped, otherwise
     `validateRequest` rejects the console envelope as `invalid-envelope` and no head appears.
- Not attested: physical phones, two-device convergence on real hardware, real network loss, or
  any production marker/data. Light/dark + 200% text remain the existing
  `SyncStatusAccessibilityTest` / `ProductMetadataVisibilityTest` evidence.

No deploy, marker write, commit, push or production data change was performed by K6.

## J8 activation — 2026-12-11 (in place, no wipe)

Operator instruction in the task thread: "nadimakhtar97@gmail.com account added to
emulator-5554", following option B (emulator confirmed as the shop device) and the earlier
"activation is authorized". Activation was executed **in place**: no shop document was
deleted, no immutable receipt, stock balance or catalog page was touched. The earlier
"wipe the shop" instruction was not used because a server wipe (a) destroys the four
immutable receipts and the on-hand stock that only the phone can re-seed, and (b) removes
`roomCatalog/active`, which the deployed rules require for every checkout attempt
(`checkoutDomain`/`checkoutDataset()` in `firestore.rules:389`, `:438`, `:625`, `:649`,
`:666`, `:681`) — the result would be a shop that cannot take a sale. In-place activation
preserves all of it and still satisfies every activation gate.

### Identity (derived, not chosen)

| Field | Value |
| --- | --- |
| Project | `bikepart-e0528` |
| Shop | `bikepart-shop` |
| Dataset | `9e827612-1173-4ded-95fd-baa611e80a89` (from the phone's Room export; equals `roomCatalog/active.datasetId`) |
| Epoch | `1def7bbb-b185-4378-848b-2dbbfd19df25` (the retained v1 catalog generation; the hash-derived epoch `da6e5901-…` trips `epoch-generation-mismatch` against that retained generation) |
| Activation id | `7731e74c-c283-57a2-9fa3-1028cca1a467` |
| Export | `C:/…/scratch/j8-2026-12-11/export-existing.json`, sha256 `180015f8933b314d78be3540277127f5fdb60924f4e433eb57191bd12485f96a`, `{datasetId, revision:"15", payload}` from the installed phone database |
| Marker state | `active`, `schemaVersion` 2, `minimumClientProtocol` 2, `legacyWriters: blocked`, `legacyCollections: read-only` |

### Two tooling defects found by rehearsal and fixed (uncommitted)

1. `tools/firestore/live-sync-migrate.mjs` could never converge against a real Firestore:
   REST reads omit empty `mapValue.fields` / `arrayValue.values`, so every applied operation
   still compared unequal and `seed-complete` / `legacy-intents-settled` could not pass. The
   seed plan also re-planned heads owned by the legacy-intent plan. Fixed with a REST-read
   normalization and by ignoring top-level `legacy*` provenance keys when comparing heads;
   `node --test tools/firestore/live-sync-migrate.test.mjs` → 20/20 (2 new tests).
2. `app/src/main/java/com/nadim/bikepart/sync/ActiveShopProtocol.kt` compared the raw
   `permissions` array with the parsed permission set, so the real Admin document
   (`permissions: [""]`, the legacy placeholder that both `SharedShop.member` and
   `FirebaseShopAccess.membership` parse to "no explicit grants") could never verify a
   session: the marker was active but the phone could not enroll. Fixed with `memberGrants`
   (unknown/blank strings ignored, duplicates and non-strings rejected); JVM suite 61/61
   (6 new `ActiveShopProtocolTest` cases).

### Writes (all idempotent, each with a precondition)

| # | Operation | Result |
| --- | --- | --- |
| 1 | create `shops/bikepart-shop/sync/live` `state: preparing` (inert: rules and client require `active`) | ok |
| 2 | legacy intent → `liveGenerations/1def7bbb…/publicHeads/makes-2c1b956b-c3b3-4dbc-bd1b-feb42a2cb213`, operationId `62c861b0-0cb7-4f90-a248-8280a8c367ea` | ok; re-plan `alreadyConverted: 1` |
| 3 | 15 seed heads (8 attributes, 4 categories, 2 options, 1 product) under `liveGenerations/1def7bbb…/publicHeads/`, deterministic `migrationOperationId`s | ok (one atomic commit); re-plan 0 pending, `alreadySeeded: 17` |
| 4 | update `sync/live` → `active` (read-back + `updateTime` precondition) | ok; re-run reports `alreadyActivated: true`, 0 operations |

`stockBalances/61051d8f-…` was already correct (onHand 11, revision 4) and was reported as
already seeded; no stock history, sale, cart, receipt or checkout document was written.

### Preflight evidence

`BIKEPART_ACTIVATION_PREFLIGHT` (sha256 `7b99130b25d5894f6de79ae72064e4884d282d9714e1ba9cf8ab48956532611b`):
`rulesVersion` `rulesets/4204096e-e5fb-424a-ad5a-ddba2f3952e7`, `functionsVersion`
`liverequestcreated-00002-voc/live-sync-backend-2026-12-11`, `indexesVersion`
`collectionGroups/sync/indexes/CICAgOjXh4EK`, `rulesSha256`
`20bbc03fadb8442234b946b5d337a08267bf47eda78bcfe0c7e8898495e32f2e` (deployed ruleset source),
`functionsSha256` `94bffa9a3080a1266f5c85b92164e692d8b42f36a7f559743552661414ea42d5`
(downloaded `gs://gcf-v2-sources-396158866558-asia-south2/liveRequestCreated/function-source.zip`,
generation 1796983939839860, function `liverequestcreated-00002-voc` `ACTIVE`), `indexesSha256`
`c84d4c7678bb3cc436d348907a3fa85d630c817b9c1e195a9bf2bbecfa6f46ff`, and all ten checklist
keys true with the K1–K6 evidence scoped as recorded in the rollout manifest.

### Digests recorded in the marker

| Digest | Value |
| --- | --- |
| inventory | `7fa3b46f19ca969d32ea490475f16e838421c293cc88c5894cdd6212f3cae417` |
| seed | `bec485fe567858c9ecab80ff9228acedce30bf49292f44c2f851e30dee54d5bf` |
| pending seed | `0dc30ef0adf9b3d425163a5c2bd15bb137be2e40e34dad6379af2cf60e2ec154` |
| converted (legacy) | `3c07bd24cb8b2f7ae9afd835cdbd0c57edfb552055f43e5922ba5f97d200c341` |
| pending legacy | `370662cd411f60c8816dbf25b6e70185cbe3907ca8e8c7cce1965487f1669080` |
| parity | `ce0c4803ba104d9fe079b2b633c37b1717640b0a792d27fa3091005bfe842787` |

Marker counts: `publicHeads 16`, `privateHeads 0`, `stockBalances 1`, `stockHistory 0`,
`sales 4`, `carts 0`.

### Recovery checkpoint and restore rehearsal

- Pre-write checkpoint: 18 documents (shop, member, `roomCatalog/active` + `cutover`, the
  active catalog page `roomCatalogGenerations/1def7bbb…/pages/0` — which has no parent
  document and is invisible to a flat collection walk —, the edit generation with its record
  and two receipts, 4 sales, 1 stock balance, 4 checkout attempts), captured
  `2026-12-11T15:09:22Z`, sha256 `45421e17420fb84442198d0ac797d41a5fc153ab5b36f57f2e3fc7ae6175a4b9`,
  fields sha256 `f01277edf16ff70d065ec4f68c4c26f48b53d0a78efbe73490d1da6fa8cfc4b4`,
  `C:/Users/somyp/BikePart-recovery/j8-2026-12-11/bikepart-shop-checkpoint-prewrite.json`.
- Restore rehearsal: all 18 documents replayed into an isolated `demo-bikepart-j8` Firestore
  emulator and re-hashed → fields sha256 identical (`match: true`).
- Post-activation checkpoint: 35 documents (the 18 plus the marker and the 16 seeded heads),
  sha256 `680b92bbbe8089d947a1a3c1c1efdd394d788593bcf48af2a102664c32cb6825`, stable across two
  consecutive captures, `C:/Users/somyp/BikePart-recovery/j8-2026-12-11/bikepart-shop-checkpoint-post-activation.json`.

### Verified result

- `sync/live` reads `active` with the identity and digests above; `roomCatalog/active`,
  `roomCatalog/cutover`, all 4 `sales`, the stock balance and the 4 checkout attempts are
  unchanged.
- Phone (`emulator-5554`, build sha256 `8ab3a09adb3342f042e38990f2aadef8c4cc09d9901b13f8057490bbbf77c565`):
  signed in as `nadimakhtar97@gmail.com` (`rTmVqdTQMHhNHvNBJ9wmiWESRvD2`, Admin). The shipped
  Sync status screen reports "Live sync is active", "This phone is enrolled for live product
  edits" and "Legacy catalog and photo writers are blocked"; `live_sync_enrollments` has 1 row
  (`epoch 1def7bbb…`, device `d7235925-89a0-48df-a48d-a550997475be`), with 0 pending outbox
  rows and 0 errors.
- Not exercised: a live product edit end-to-end on the production shop (would write marketing
  data without a separate instruction), two real phones, real network loss, and a real Google
  Drive restore of v2 evidence (K5 attests the Drive path only in the emulator harness).

### Rollback (pre-activation window, already authorized)

Delete `shops/bikepart-shop/sync/live` → v2 becomes inert again (`sync/live` 404, rules
`matchingLiveDataset` false, client `ActiveShopProtocol` null). Optionally delete the 16
documents under `liveGenerations/1def7bbb-b185-4378-848b-2dbbfd19df25/publicHeads/`. Business
data (sales, stock, catalog page, receipts) is untouched by both operations; the 18-document
pre-write checkpoint is the authoritative restore source if anything else changes.
