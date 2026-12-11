# v2 live-sync backend deployment — 2026-12-11 (K1–K4 artifact)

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
2. **`lifecycle-restore` remains unattested** — Drive restore of v2 evidence is unproven, so that
   checklist key cannot honestly be `true`.
3. The remaining preflight keys would be false evidence while the app-side K1–K4 work
   (`ApplyLiveRecords`, `LiveTableCoverageTest`, schema 23) is still uncommitted in the shared
   checkout.

Nothing was activated, no marker written, no data changed. The v2 collections stay closed while
`sync/live` does not exist.
