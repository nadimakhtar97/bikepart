# Implementation plan: managed photo assets

[Hub](../../sync/managed-photos/README.md) | [Design](../specs/2026-12-28-managed-photo-assets-design.md).

Separate PRs, target develop or explicit stacked dependency branch if preceding PR unmerged. Never deploy/merge or configure real provider during development. Build/test via synthetic project and isolated Android emulators, not shop phones. Each phase includes security/contract review, docs update, red-green behavior tests, exact test outcomes and remaining activation gates.

## Phase 1 — inactive foundation (this PR)

- [x] Add `functions/test/managed-photo-assets.test.mjs` first; test 500000 cap, empty/oversize/noncanonical reference, exact SHA/size, no cross-scope/destination/adapter mismatch, read-back corrupt provider, repeated stable operation, same bytes copied to a second provider; no product/registry publication.
- [x] Add `functions/src/managed-photo-assets.mjs`: strict `assetReference(bytes)`, `verifyAssetBytes(reference,bytes)`, `stageVerifiedAsset(adapter, request)`, `readVerifiedAsset(adapter,scope,location,reference)`. Adapter accepts bounded Buffer, trusted scope/destination, opaque operation ID; only verified candidate returned, not committed locator. Max500000 for new canonical bytes; no claims of JPEG validation yet.
- [x] Register tests in functions/package.json, no dependency/exported trigger/network/rules/Room changes.
- [x] Run pinned Node 22.15.1 `node --test functions/test/managed-photo-assets.test.mjs`, `bash tools/ci/test-functions.sh` (ICU76 checks and all Node units), `git diff --check`. Documentation links check. No Android code changed, no emulator needed for this pure contract.

## Phase 2 — server authority and Drive (depends on 1)

Planned new files functions/src/managed-photo-auth.mjs, managed-photo-registry.mjs, managed-photo-service.mjs, managed-photo-drive.mjs, managed-photo-oauth.mjs; separate inactive Staging-only callable entry (normal functions/src/index.mjs remains unchanged); firestore.rules explicit deny client registry access as needed, never widen existing audiences. Implement tests before each layer.

1. Trusted Firebase Auth/active membership/current marker + dataset/epoch/product access; exact role allowlists; test forged caller/role/dataset, pending/revoked, owner/staff catalog read vs Admin only writes. Recheck after provider I/O.
2. Firestore registry reservation, immutable op digest/idempotency, transaction CAS and publication only of verified refs; fake adapter tests with real Functions/Auth/Firestore emulator, duplicated/out-of-order operations, wrong hash, missing/deleted product, conditional conflict, bounded list/head/cursor. Deny direct client metadata/writes. Separate version/cutover marker, legacy guard, no activation yet.
3. Drive adapter REST requests fixed endpoints/ids, idempotent create, verify exact private account/folder/file provenance and readback; bounded download, retry status mapping; mocked HTTP tests (wrong account, public/foreign file, oversize/corrupt, transient).
4. Explicit OAuth enrollment with state/PKCE/code exchange, subject binding, secret storage adapter, revocation/reconnect. Synthetic token/secret-store fixtures; no actual secrets/consent. If secure design can't work with supported endpoint and scopes, stop and report specific requirement.

Acceptance: pinned Functions unit and emulator scripts from functions/README.md plus new real callable emulator tests; deny tests for all new rules/paths; no client ability to call fake mode in hosted build. Real staging OAuth/Drive remain pending separately.

## Phase 3 — Android sync and staff reads (depends on 2)

Existing files ProductPhotos.kt, ProductPhotoDraft.kt, ProductPhotos UI (PhotoField), PrivateProductPhotoSync.kt, ProductPhotoSyncState.kt, Shop DAO/Database, ShopSession coordinator, PhoneSetupDownloader.kt, account routes; planned new ManagedPhotoEncoder.kt, ManagedPhotoClient.kt, ManagedPhotoSync.kt. Refactor exact interfaces after review; no duplicate writer. Implement bounded orientation/quality/dimensions, explicit errors and preview/cache tests, durable Room intent + WorkManager retry, callable client and distinct photo head checkpoint. Staff accepted head/cache read only, no Drive prompts; admin connection UI explicit. Core setup can finish if managed blob unavailable but photo heads status honest; test existing private costs and stock/sales unchanged. Validate restart, offline, duplicate, superseded edit, 20 photos/order, removal, tombstone, role change and legacy gating. Room v1 policy regenerate current schema only if needed; no destructive app reset.

Acceptance: `./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleStaging :app:lintDebug`. Actual Android API37 + local Auth/Firestore/Functions + synthetic provider two phone/workspaces: admin add/edit/remove, fresh staff and Admin, denied access, retries, process restart, missing assets and cache. APKSim only optional visual smoke, not sync proof. Verify no networking in offline Staging and production unchanged before marker.

## Phase 4 — capacity, move, reconcile (depends on 2 and 3)

Account capacity/reservation service + pure deterministic selector + move/reconcile background service, Admin settings and progress. Test primary full, secondary approved, all unavailable, unknown quota and throttle, concurrent reservations. Move read/verify/create/verify/CAS with old-location pins; interruption at every boundary, conflict, revocation, concurrent reader, exact bytes and location revision. Manual picker explicitly grants selected files, hash mismatch and foreign scope deny; never scan unrestricted. Test fake provider cross-provider moves, actual local callable and Android Admin UI, no actual Drive quota claim.

## Phase 5 — backup/restore (depends on 4)

LocalBackup.kt, DriveBackup.kt, provider-backed backup manifest and pin service; optional separately authorized backup account. Explicit format version; coherent snapshot, dedup blob copy and independent verified manifest, incomplete cannot restore. Android staged restore existing isolated validation and preview; no credential restore or automatic live replacement. Fresh test-phone activation follows the existing restore contract and requires separate verification; no new recovery-generation protocol in this stack. Tests: backup while moving and editing, failure before completion, manifest/blob tampering, expired grant, provider swap, old backup recoverability, permissions, cross-dataset denial, unchanged stock/sales/contacts/cost. No deletion automation. Actual isolated Android + backend integration and portable archive tests required.

## Status table

| Phase | Status and evidence |
| --- | --- |
| 1 | Implemented inactive contract; 6/6 focused fake-adapter tests and 66/66 pinned Functions unit tests + ICU parity passed. Relative links and diff checked; no exported functions or live behavior |
| 2A | Internal Auth and transactional verified registry: 7/7 focused and 84/84 full actual local Auth/Firestore/Functions emulator tests. No exported callable or product heads. [Evidence and limitations](../../sync/managed-photos/server-authority.md). |
| 2B | Internal head/commit/cursor and authorized reads, legacy writer fence. Pure memory-store 5/5 and real local Auth/Firestore/Functions focused 12/12 (5.96s). [Details](../../sync/managed-photos/heads.md). |
| 2C | Inactive Drive transport with durable generated-ID reservation, 14/14 pure asset+mock and full 90/90 local backend emulator. [Details](../../sync/managed-photos/drive-adapter.md). |
| 2D | Inactive OAuth/system-code exchange, one-use Admin enrollment, private folder ID reservation, scoped Secret Manager version transport. 14/14 focused actual backend emulator and 18/18 pure transport/enrollment; real provider pending. |
| 2E | Inactive canonical JPEG validator, 4/4 actual synthetic decoder tests, full 94/94 pinned Functions units + ICU parity. Android compatibility pending. |
| 2F | Inactive composed Gen2 callable factory, 2/2 pure service and 1/1 actual local callable/Auth/Firestore test (7.49s); production index exports nothing. Android wire/Room integration and real provider pending. |
| 3A | Inactive Android sampled encoder and callable client; actual API37 red→green 4/4, corrected Debug/test APK/lint, 148/148 JVM + Offline Staging earlier check. [Evidence](../../sync/managed-photos/android-encoder.md). |
| 3B | #291 durable Room/outbox/local cache: 7/7 API37 actual local callable; #292 coordinator/fresh Admin+Staff setup and worker: 43/43 API37, stock/private-cost invariants; #293 explicit Admin account consent UI, 4/4 API37, offline Staging build. |
| 4 | #295–#297 private capacity/failover, exact managed relocation, bounded Admin batch preview/jobs and explicit selected-byte reconciliation: 126/126 backend units and 4/4 actual local Auth/Firestore. #299 Admin storage UI and Android callable regression: 9/9 actual API37 managed tests. Real provider remains pending. |
| 5 | #294/#298/#301 independent backup pins, authorization, writer, strict subset inspector and 64KiB ingress/egress: actual Auth/Firestore 3/3 then 4/4, actual local HTTP callable backup/restore 1/1. #300 Android subset/reassembly 1/1 + LocalBackup 7/7 + RestoreValidation 5/5; final Android actual portable end-to-end after server marker denial/fixture fix 1/1 (32.579s), historical restore exact stock/price/photo, Staff denied. Final combined API37 30/30 (66.484s), 148 JVM, Debug build/test APK/lint; exact delayed-response/cancel same-capture retry and live photo regression green. Existing legacy RestoreActivation baseline 4 failures separate, no activation change. |
| Guarded local rollout | Separate inactive 20 managed photo + 17 portable backup endpoints, disabled-by-default flags, explicit capacity policy, purpose-specific secrets/workloads, fixed textual project ID Secret Manager paths, canonical numeric version evidence and explicit cutover preflight. Combined backend 173/173 pinned unit tests; earlier actual cutover/authority 15/15. Local artifact created with commit provenance, deployed=false; wrong project rejected. |
| Hosted Staging consent, two real phones, move/reconcile, backup restore | Not authorized or verified. Explicit approval required |
| Production deployment/migration/reset/deletion | Not authorized |
