# Backend deployment record — 2026-12-10 (pre-activation)

> Historical evidence only. This predates the current strict primary checkout authority and is not an active rollout or stock-write guide. See [ADR 0012](../adr/0012-primary-checkout-authority.md).

> Superseded in part: the v1 legacy-intent conversion mode and its `legacy-intents-settled` gate were removed by [ADR 0010](../adr/0010-remove-legacy-sync-protocol.md). This page remains the 2026-12-10 deployment record.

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
the shop phone, a read-only `--dry-run`/`--seed-plan`/`--activation`
run against `bikepart-e0528`, a verified backup plus restore rehearsal, and the ten
rollout checklist items in `BIKEPART_ACTIVATION_PREFLIGHT`.

## Activation readiness — read-only verification (2026-12-10T18:21Z)

The operator named the shop (`bikepart-shop`). Everything below was read with
authenticated GET/aggregation calls as `nadimakhtar97@gmail.com`; **no write of any
kind was issued** (`writes: 0`), and the backend was re-read and found unchanged
since the deploy.

| Item | Verified value |
| --- | --- |
| Shop | `shops/bikepart-shop` exists (`name: "BikePart"`, created `2026-11-28T17:18:14Z`); unauthenticated read `403` |
| Retained dataset | `roomCatalog/active.datasetId` = `9e827612-1173-4ded-95fd-baa611e80a89`, generation `1def7bbb-b185-4378-848b-2dbbfd19df25`, `wireVersion 1`, `sequence 1`, `pageCount 1`, `size 2596`, `sha256 55a8cba23091ba218b48332fa730a92fd00a7b230aa294c165d8e8fab6a33710`, created `2026-12-03T19:44:13Z` |
| Cutover binding | `roomCatalog/cutover` phase `activated`, same `datasetId`, `secondaryDatasetId` identical — no independent second dataset to reconcile |
| v2 marker | `shops/bikepart-shop/sync/live` → **HTTP 404**; v2 remains inert |
| Rules | release still `rulesets/4204096e-e5fb-424a-ad5a-ddba2f3952e7`, updated `2026-12-10T17:42:13.824542Z` |
| Indexes | `collectionGroups/sync/indexes/CICAgOjXh4EK`, state `READY` |
| Functions | all five `ACTIVE` in `asia-south2` with the revisions recorded above (unchanged) |

### Derived activation identity

Nothing here is hand-assigned: the dataset is the one the shop already retained and
the epoch is the deterministic function of it.

| Field | Value | Source |
| --- | --- | --- |
| `shopId` | `bikepart-shop` | operator-named document id, verified to exist |
| `datasetId` | `9e827612-1173-4ded-95fd-baa611e80a89` | `roomCatalog/active` (must equal the Room export's `datasetId`; the export is not yet available) |
| `epoch` | `da6e5901-152d-555b-88ba-92dcccc0ae5f` | `migrationOperationId(datasetId,'epoch',datasetId)`, reproduced twice with identical output |

Deterministic ids a future activation would mint (computed, **not created**):
seed `3ec47f94-d4a0-5abc-bc97-0b98e01d075a`, activation `b0cdfbd7-31f1-5293-b31a-17061564f06b`.

### Current production data footprint

Read-only aggregation counts, same timestamp:

| Collection | Count | Note |
| --- | --- | --- |
| `members` | 1 | |
| `sales` | 4 | receipts are immutable; parity must match the Room export's sale ids |
| `stockBalances` | 1 | `onHand 11`, `revision 4`, updated `2026-12-05T18:23:47Z` |
| `stockCheckoutAttempts` | 4 | |
| `roomCatalogEdits` | 1 | **unsettled** legacy intent, only `operationId 62c861b0-0cb7-4f90-a248-8280a8c367ea` + `revision 2`, last write `2026-12-10T17:50:56Z` (after the deploy) |
| `roomCatalogGenerations` | 0 | v1 generations were written per-page; the parent is absent by design |

### Why activation still cannot run

1. **Room export missing.** `--dry-run`/`--seed-plan`/`--activation`
   all take a per-phone "Export catalog for cutover" JSON (`{datasetId, revision,
   payload, stock, sales}`); this workstation has only synthetic fixtures. The
   export's `datasetId` must equal `9e827612-…`.
2. **Legacy intent is pending, and the shop keeps producing them.** One unsettled
   `roomCatalogEdits` document already blocks the `legacy-intents-settled` gate, and
   the deployed pre-v2 client writes new intents whenever the shop edits the catalog
   (the last one landed after the deploy). Convenience note: the export control
   (`ui/catalogsync/LegacyCatalogControls.kt`) is deleted in the current working tree
   by the uncommitted I7 UI-retirement work; it still exists at `HEAD ea3ad6c`, so
   build the export from a HEAD-based build or use the shop phone's installed build.
3. **Parity unproducible.** Without the export there is no inventory comparison and
   therefore no `parityDigest`; `--activation` rejects stale evidence, so the digest
   must be computed after the final quiet-moment read, not now.
4. **No recovery checkpoint.** No backup exists and no restore was rehearsed, and a
   seed/activation writes Firestore data.
5. **The ten checklist gates are not attestable.** [implementation-status.md](implementation-status.md:3)
   still states the plan is not implemented, and its "Still required" list keeps
   stock/receiving/allocation/checkout cutover, enrollment, shared-cart aggregates,
   private photo LWW, status-UI retirement, device matrices and restoration
   integration outstanding. Marking those ten keys `true` today would be false
   evidence, and the tool accepts only literal `true`.
6. **Activation approval is not on record.** Only pre-activation rollback is.

### Preflight evidence template (do not fill until each item is true)

```json
{
  "rulesVersion": "projects/bikepart-e0528/rulesets/4204096e-e5fb-424a-ad5a-ddba2f3952e7",
  "rulesSha256": "20bbc03fadb8442234b946b5d337a08267bf47eda78bcfe0c7e8898495e32f2e",
  "functionsVersion": "asia-south2: liverequestcreated-00001-kav, livepublicrecordwritten-00001-fet, liveprivaterecordwritten-00001-tih, livedependencycommitted-00001-lob, livereconcile-00001-hug",
  "functionsSha256": "efefbc7d4dd10c33c5d69b80319473768f9441cbcf1eb884137cd61fa1749c40",
  "indexesVersion": "projects/bikepart-e0528/databases/(default)/collectionGroups/sync/indexes/CICAgOjXh4EK",
  "indexesSha256": "c84d4c7678bb3cc436d348907a3fa85d630c817b9c1e195a9bf2bbecfa6f46ff",
  "parityDigest": "<from the --activation output; a stale value is rejected>",
  "checklist": {
    "wire-backend-rules": false,
    "lww-normalization": false,
    "durable-deletion": false,
    "dependencies-atomicity": false,
    "table-coverage": false,
    "financial-regression": false,
    "carts": false,
    "privacy-photos": false,
    "lifecycle-restore": false,
    "ui-end-to-end": false
  }
}
```

`functionsSha256` is the digest of the deployed entry point (`functions/src/index.mjs`),
the same file whose sha256 is recorded above; it is not a bundle digest.

## 2026-12-11 — activation authorization received; live state re-verified

The operator posted: *"There is no backup currently. This is a brand new application
without any data."* and *"Activation is authorized."* The authorization is recorded
here; the "no data" premise is **not supported by the live project** and was
re-verified read-only at `2026-12-11T02:57Z` (GET + aggregation only, `writes: 0`):

| Check | Observed |
| --- | --- |
| `shops/bikepart-shop/sync/live` | HTTP **404** — v2 is still inert |
| `shop` document | HTTP 200 |
| `roomCatalog/active` | HTTP 200 — `datasetId 9e827612-…`, generation `1def7bbb-…`, `size 2596`, `pageCount 1`, `wireVersion 1`, `sequence 1`, `sha256 55a8cba2…` (2026-12-03T19:44:13Z) |
| `stockBalances` | **1** row — product `61051d8f-…`, `onHand 11`, `revision 4`, `operationId ac565047-…`, updated 2026-12-05T18:23:47Z |
| `sales` | **4** |
| `stockCheckoutAttempts` | **4** |
| `roomCatalogEdits` | **1** unsettled legacy intent — `operationId 62c861b0-0cb7-4f90-a248-8280a8c367ea`, `revision 2`, last write 2026-12-10T17:50:56Z |
| `members` | **1** |
| Deployed functions | all five `ACTIVE` in `asia-south2` (`firebase functions:list` re-run 2026-12-11) |

Consequences:

1. **"No data" is not accurate for this project.** There is a published catalog
   generation, one product with 11 units on hand at revision 4, four receipts and four
   checkout attempts. An activation that treats the seed as empty would either be
   blocked by the dataset-binding gate or would seed no stock baseline for a product
   that has one, risking a double-count on the first sync. Records and receipts are
   immutable, so this is not a cosmetic mismatch.
2. **The activation command still cannot be run.** `parseArgs` requires
   `--activation PROJECT SHOP SOURCE_JSON` and `parseRoomExport` requires a real
   `datasetId` (lowercase UUID), a decimal `revision`, and a non-empty `payload`
   containing a `products` array. No such file exists on this host; the only producer
   is "Export catalog for cutover", which is deleted in the current working tree and
   exists at `HEAD ea3ad6c` / `b63780e`. There is no automatic export path.
3. **The recovery checkpoint is still absent.** "No backup" is recorded, but the
   project is not empty, so "nothing to lose" does not apply. A seed/activation writes
   stock baselines and history to Firestore; a verified backup (for example a managed
   Firestore export to a GCS bucket) and a restore rehearsal remain necessary before
   that write.
4. **The ten `BIKEPART_ACTIVATION_PREFLIGHT` keys remain false.**
   [implementation-status.md:3](implementation-status.md:3) still forbids activating
   v2 and lists stock/checkout cutover, enrollment, shared carts, photo LWW, status-UI
   retirement and device matrices as outstanding. Authorization changes who may approve
   a write; it does not turn those engineering gates green, and the tool accepts only
   literal `true`.
5. **The legacy-intent gate is open**: one unsettled `roomCatalogEdits` intent, written
   after the deploy, must be converted/settled by the legacy-intent conversion mode that existed at that date before activation.

No activation marker was written, no migration/seed operation ran, no data was
changed, and no commit/push/deploy was performed in this check.

## 2026-12-11 — operator chose a destructive greenfield reset (option B); checkpoint + restore rehearsal completed, activation still fails closed

The operator answered the three-way question with: *"B - wipe/reset the current
bikepart-shop data and activate on a fresh empty dataset/epoch."* That is explicit
production-data authorization for a reset. **Nothing was wiped and nothing was
activated.** This section records what was executed read-only, the recovery
checkpoint that now exists, and the two engineering facts that stop option B from
being executable as written.

### Recovery checkpoint (new — previously absent)

| Field | Value |
| --- | --- |
| Project / shop | `bikepart-e0528` / `bikepart-shop` |
| Captured (UTC) | 2026-12-11T03:32:50Z |
| Documents | **17** (shop root, 1 member, `roomCatalog/active`, `roomCatalog/cutover`, edit-generation + 2 receipts + 1 record, 4 sales, 1 stock balance, 4 checkout attempts) |
| Checkpoint SHA-256 | `260693d9ca517c98529bc08c8f25974cff541cfbd05def618447ba4ec8857a71` |
| Fields-only SHA-256 | `c70e1eb6c953dce14913d705bde337b5807f154d33be35446086ca6b6544eceb` |
| Storage | protected recovery storage, **not** Git: `C:/Users/somyp/BikePart-recovery/j8-2026-12-11/bikepart-shop-checkpoint.json` |

Capture is GET-only (`writes: 0`) and deterministic: two consecutive captures
produced the identical digest (field-key order canonicalized).

**Restore rehearsal passed.** The checkpoint was replayed into an isolated
`demo-bikepart-j8` Firestore emulator (`emulators:exec --only firestore`, port 8587):
17/17 documents written, read back, and re-hashed to
`c70e1eb6c953dce14913d705bde337b5807f154d33be35446086ca6b6544eceb` — byte-identical
to the source. This closes the "verified backup + restore rehearsal" gate item.

### Deployed versions re-verified (unchanged)

| Surface | Value |
| --- | --- |
| Rules release | `projects/bikepart-e0528/releases/cloud.firestore`, `rulesets/4204096e-e5fb-424a-ad5a-ddba2f3952e7`, updateTime `2026-12-10T17:42:13.824542Z`; deployed source sha256 `20bbc03fadb8442234b946b5d337a08267bf47eda78bcfe0c7e8898495e32f2e` |
| Index | `collectionGroups/sync/indexes/CICAgOjXh4EK`, `COLLECTION_GROUP`, state `READY` |
| Functions | all five `ACTIVE` in `asia-south2`: `liverequestcreated-00001-kav`, `livepublicrecordwritten-00001-fet`, `liveprivaterecordwritten-00001-tih`, `livedependencycommitted-00001-lob`, `livereconcile-00001-hug` |
| Functions artifact | `functions/src/index.mjs` at `b63780e` sha256 `efefbc7d4dd10c33c5d69b80319473768f9441cbcf1eb884137cd61fa1749c40` |
| Local gates re-run | `npm --prefix functions run test:unit` 42/42; `node --test tools/firestore/live-sync-migrate.test.mjs` 17/17 |

### Why option B could not be executed

1. **The deployed backend forbids the marker.** `functions/README.md` at the deployed
   commit `b63780e` says *"Do not enable the marker in a real shop"* and lists under
   "Explicit rollout blockers / uncovered scope": *"Cart aggregates, origin/checkout/terminal
   integration, immutable-history commands, template/barcode policies, private photo
   manifests/blob verification and complete table coverage are not implemented."*
   [implementation-status.md:3](implementation-status.md:3) says the same. The
   `--activation` plan therefore cannot honestly carry `table-coverage` (nor the parts
   of `carts`/`privacy-photos` that live in that backend subset); it fails closed with
   `preflight-checklist-incomplete`, and filling those keys `true` would be false
   evidence in a durable record.
2. **A wipe without activation is not a greenfield start.** The authoritative catalog,
   stock and receipts live in the shop phone's Room database; Firestore holds 4
   receipts, 1 balance (`onHand 11`, rev 4), 4 attempts, 1 legacy intent and the v1
   generation metadata. Wiping only the server would delete immutable financial
   history (recoverable from the checkpoint, but not from the shop's perspective),
   leave the phone's local truth untouched, and let the next catalog edit re-open
   legacy intents. The server-side `roomCatalog/active` claims `pageCount 1` but no
   page document exists, so the catalog payload is only on the phone.
3. **A server-minted dataset id is not a client identity.** `Shop.open` mints
   `datasetId = UUID.randomUUID()` on a fresh Room database (`Shop.kt:129`) and
   `ActiveShopProtocol` binds the local dataset to the marker. An activation marker
   written with a dataset id invented server-side would be one no installed client can
   bind; the fresh-install export from the device is the only correct source.

No `sync/live` marker exists (HTTP 404 re-confirmed), no reset was run, no seed or
conversion operation ran, and HEAD is unchanged.

## 2026-12-11 coverage-complete resume — still not executable

The four missing backend/coverage cards are now complete:

| Card | Scope | Result |
| --- | --- | --- |
| K1 / K1b | `productPhotos-*` private LWW, outbound publish, inbound verified blob cache | green |
| K2 | marker-ACTIVE cart checkout, one immutable `sales/<cartId>`, terminal intent, idempotency | green |
| K3 | 43-table coverage matrix + `LiveTableCoverageTest` gate | green |
| K4 | production enrollment from the normal outbox drain + legacy-writer blocking | green |

**These changes are not deployed.** `git diff --stat b63780e -- functions/ firestore.rules
firebase.json firestore.indexes.json tools/firestore/` shows the finished backend is
`functions/src/validate.mjs` (+33), `functions/test/*` (+139) and
`tools/firestore/live-sync-migrate*.mjs` (+136/−20) vs the deployed commit. The live
functions/rules/index are still the `b63780e` artifact recorded above, so any attestation of
`wire-backend-rules` or `privacy-photos` against the *deployed* version would be stale.

**Live state re-verified 2026-12-11 (GET-only, `writes: 0`):** `shops/bikepart-shop/sync/live`
still **HTTP 404** (v2 inert); `roomCatalog/active` 200; counts `sales 4`, `stockBalances 1`,
`stockCheckoutAttempts 4`, `roomCatalogEdits 1`, `members 1`. The settlement premise "brand new
application without any data" is still contradicted by live reads.

### Remaining gates before activation

1. **Redeploy the finished coverage.** Requires explicit authorization to commit the new
   artifact and run `firebase deploy --only firestore:rules,functions,firestore:indexes
   --project bikepart-e0528`. Without it the deployed backend predates K1–K4.
2. **Phone-origin dataset export.** `--activation` still requires a `SOURCE_JSON` with
   `datasetId`, decimal `revision` and a `payload` containing a `products` array
   (`live-sync-migrate.mjs:1070-1093`). No export exists on this host; only `emulator-5554`
   is attached, so the host cannot produce the shop phone's dataset. A server-minted id binds
   no installed client.
3. **Lifecycle-restore evidence.** Drive restore of v2 evidence remains unattested (K4 and K1
   both state this), so `lifecycle-restore` cannot honestly be `true`.
4. **Reconcile activation-forbidding docs.** `implementation-status.md:3` still says "Do not
   activate v2 or deploy this checkpoint to a live shop", and `functions/README.md` §"Explicit
   rollout blockers" still lists carts/privacy-photos/table-coverage as unimplemented. The
   ten-key checklist is false evidence until these match the shipped artifact.

No wipe, deploy, commit, marker write or activation was performed in this resume.
