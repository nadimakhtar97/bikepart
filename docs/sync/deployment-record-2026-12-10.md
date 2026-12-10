# Backend deployment record — 2026-12-10 (pre-activation)

**Scope: rules, indexes and Cloud Functions deployed. v2 live sync is NOT activated.**
No `sync/live` marker exists, no migration/seed/parity operation ran, and no Firestore
shop data was written by this deployment. This record exists because the J8 task requires
the exact project, deployment versions, migration operation IDs, parity reports and
recovery checkpoint to be recorded rather than inferred.

This record supersedes the deploy prohibition in
[implementation-status.md](implementation-status.md) **for this authorized backend
deployment only**. That document's activation prohibition and its remaining
implementation gates are unchanged and still in force.

## Authorization on record

| Item | Recorded value |
| --- | --- |
| Project | `bikepart-e0528` (operator-named explicitly, not inferred from `google-services.json`) |
| Billing | Blaze on `bikepart-e0528`, owner Nadim Akhtar, ceiling 200/month (operator-stated) |
| IAM | deployer `nadimakhtar97@gmail.com`; recovery owner Nadim Akhtar |
| Region | `asia-south2` (Delhi) — chosen because the project's Firestore `(default)` database reports `locationId: asia-south2`; v2 Firestore/Eventarc triggers are co-located with it. Earlier proposal of `asia-south1` was wrong for this project and was corrected before any trigger function existed. |
| Artifact | Created locally as commit `b63780e` (not pushed). Operator authorized artifact creation. |
| Indexes | Ship `firestore.indexes.json` as reviewed (operator-stated) |
| Deploy command | `firebase deploy --only firestore:rules,functions,firestore:indexes --project bikepart-e0528` — no other targets, no default project. `--force` was added only because the CLI requires it to acknowledge the functions' `retry: true` failure policy. |
| Rollback | Authorized by Nadim Akhtar for the pre-activation window |
| Parity | Not yet required, not yet proven (operator-stated) — and not produced here |
| Recovery | No backup taken yet (operator-stated) — activation must not run without one |

## Deployed artifact

- Git commit: `b63780e` on `feature/automatic-live-sync` (local only, no push).
- Deployed files present in that commit: `firestore.rules`, `firebase.json`,
  `firestore.indexes.json`, `.firebaserc`, `functions/` (source + tests),
  `tools/firestore/` migration tooling, `docs/sync/` contracts.

| File | sha256 (as deployed) |
| --- | --- |
| `firestore.rules` | `20bbc03fadb8442234b946b5d337a08267bf47eda78bcfe0c7e8898495e32f2e` |
| `firestore.indexes.json` | `c84d4c7678bb3cc436d348907a3fa85d630c817b9c1e195a9bf2bbecfa6f46ff` |
| `firebase.json` | `f59eac53e3377633940b3bac2280406d4f2c679d53d201dbd36a826b99f7e261` |
| `.firebaserc` | `edae8e3b9270ca7edad6434538bc7be79652b8b22877439f5ab3e583c5ab62de` |
| `functions/src/index.mjs` | `efefbc7d4dd10c33c5d69b80319473768f9441cbcf1eb884137cd61fa1749c40` |

Digests above are of the on-disk bytes that were uploaded/deployed. Git normalises line
endings on commit, so `git show b63780e:firestore.rules` hashes as
`998ed70e6776d2d6d8d6b5f728191f7849f34b69279b222b096b4890f61f095f` and
`git show b63780e:firebase.json` as `d56b353e584d008fc2713c11b88a17551e41cb093e4cb92f188ef13d750d112f`;
those are the same files with LF endings. The deployed Firestore ruleset was verified
byte-for-byte against the working-tree `firestore.rules` digest below.

## Pre-deploy gates (all green before the first deploy command)

| Gate | Result |
| --- | --- |
| Auth | `firebase login:list` → `nadimakhtar97@gmail.com`; `projects:list` contains `bikepart-e0528` |
| Required APIs | `cloudfunctions`, `eventarc`, `run`, `cloudbuild`, `artifactregistry`, `cloudscheduler` all report `ENABLED` (cloudscheduler was still disabled and was enabled through Service Usage before deploying) |
| Functions unit suite | 42/42 pass (`npm --prefix functions run test:unit`) |
| Migration tooling | 17/17 pass (`node --test tools/firestore/live-sync-migrate.test.mjs`) |
| Rules permission suite | 16/16 pass on an isolated Firestore emulator (port 8380, `demo-bikepart-permissions`) |
| Rules vs deployed client | Removed lines are loosenings (`hasOnly` widened; `activeAttemptDesignation` guards dropped). New predicates `liveProductAvailable`, `checkoutLifecycleCurrent`, `checkoutOriginAuthorized` return true while `shops/{shopId}/sync/live` does not exist, so the pre-v2 client is not denied. |

## Deployed versions

| Surface | Identifier |
| --- | --- |
| Firestore release | `projects/bikepart-e0528/releases/cloud.firestore`, updated `2026-12-10T17:42:13.824542Z` |
| Active ruleset | `projects/bikepart-e0528/rulesets/4204096e-e5fb-424a-ad5a-ddba2f3952e7` (created `2026-12-10T17:41:53.881759Z`) |
| Deployed rules content digest | `sha256 20bbc03fadb8442234b946b5d337a08267bf47eda78bcfe0c7e8898495e32f2e` — byte-identical to the committed `firestore.rules` (verified by downloading the ruleset through the Firebase Rules API) |
| Index | `projects/bikepart-e0528/databases/(default)/collectionGroups/sync/indexes/CICAgOjXh4EK`, `COLLECTION_GROUP` scope, state `READY` |
| Function | `liveRequestCreated` — `asia-south2`, revision `liverequestcreated-00001-kav`, trigger `google.cloud.firestore.document.v1.created`, state `ACTIVE`, updated `2026-12-10T17:52:41.283879543Z` |
| Function | `livePublicRecordWritten` — `asia-south2`, revision `livepublicrecordwritten-00001-fet`, trigger `...document.v1.written`, state `ACTIVE`, updated `2026-12-10T17:52:39.157408299Z` |
| Function | `livePrivateRecordWritten` — `asia-south2`, revision `liveprivaterecordwritten-00001-tih`, trigger `...document.v1.written`, state `ACTIVE`, updated `2026-12-10T17:52:39.361795616Z` |
| Function | `liveDependencyCommitted` — `asia-south2`, revision `livedependencycommitted-00001-lob`, trigger `...document.v1.written`, state `ACTIVE`, updated `2026-12-10T17:52:37.200243590Z` |
| Function | `liveReconcile` — `asia-south2`, revision `livereconcile-00001-hug`, schedule `every 5 minutes`, state `ACTIVE`, updated `2026-12-10T17:52:13.782243280Z` |
| Scheduler job | `projects/bikepart-e0528/locations/asia-south2/jobs/firebase-schedule-liveReconcile-asia-south2`, state `ENABLED`, schedule `every 5 minutes` |
| Runtime | `nodejs22` (2nd gen) for all five functions |

Notes on this deployment:

- The first attempt created `liveReconcile` in `asia-south1` before the database
  location was confirmed; that function was deleted and re-created in `asia-south2`.
  No other function existed in the wrong region.
- The first attempt's four Eventarc triggers failed with the documented first-use
  `Permission denied while using the Eventarc Service Agent` error; the retry after
  propagation created all four successfully.
- Functions carry `retry: true`. A failing execution is retried (billed like any other
  execution) for up to seven days. This is a property of the reviewed artifact, not of
  the deployment, and should be kept in mind when reading Cloud Functions cost.
- `firebase-functions`/`firebase-admin` cleanup policies were auto-configured for the
  `asia-south2` Artifact Registry repository (images older than 1 day are deleted).

## Rollback targets (pre-activation)

- Rules: redeploy the previous ruleset
  `projects/bikepart-e0528/rulesets/de07a848-c134-4585-9a31-f215db7eeb08`
  (created `2026-12-03T19:26:13.270319Z`).
- Functions: no function existed before this deployment, so rollback is
  `firebase functions:delete` of the five `live-sync` functions (and the scheduler job
  with `liveReconcile`).
- Indexes: the `sync` collection-group index can be removed; removing it only slows
  `liveReconcile`, which is a no-op until a marker exists.
- No Firestore data was written, so no data rollback or export is required for this step.

## Activation: not performed

- `shops/bikepart-shop/sync/live` returns **HTTP 404** — no marker exists, so the v2
  live collections and legacy-writer blocks stay closed and the backend is inert.
- Migration operation IDs: **none created**. No inventory, seed, legacy-intent
  conversion or `sync/live` activation operation has been issued.
- Parity report: **none**. `tools/firestore/live-sync-migrate.mjs --activation` fails
  closed without inventory/binding/seed/history/origin gates plus
  `BIKEPART_ACTIVATION_PREFLIGHT` evidence; the seed input requires a Room export from
  the shop device, which this workstation does not have.
- Recovery checkpoint: **none**. No backup was taken and no restore was rehearsed.
- Shop id, dataset id and epoch are still unnamed ("set defaults" was recorded for the
  settlement fixture, not as an activation identity).

Activation therefore remains gated on: a named shop/dataset/epoch, a Room export from
the shop phone, a read-only `--dry-run`/`--seed-plan`/`--legacy-intents`/`--activation`
run against `bikepart-e0528`, a verified backup plus restore rehearsal, and the ten
rollout checklist items in `BIKEPART_ACTIVATION_PREFLIGHT`.
