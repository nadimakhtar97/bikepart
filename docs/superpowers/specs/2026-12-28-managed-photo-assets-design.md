# Design: provider-independent verified product photos

Approved direction, phased implementation, not activation. [Start here](../../sync/managed-photos/README.md).

## Why this architecture?

Today `ProductPhotos.kt` already hashes local files (20 MiB maximum), but `PrivateProductPhotoSync.kt` uploads from each phone and publishes private productPhotos heads with Drive fileId. Staff have catalog access but cannot read those private heads. `PhoneSetupDownloader.kt` pre-caches photo bytes before applying Admin private history. Keeping this flow would require every phone to hold Drive authorization; sharing public URLs would defeat membership revocation. The chosen alternative is server-mediated access, with one separately consented storage account and provider adapters. It costs backend traffic but avoids both problems. [ADR 0009](../../adr/0009-automatic-live-sync.md) decision 4 is superseded only on approved cutover; keep Room-first writes, stable identity, existing conflict evidence and financial boundaries.

## Data model (planned managed photo protocol v1)

PhotoReference = lowercase 64-hex SHA-256 + exact byte size. Internal size is integer; wire uses canonical decimal string when required by existing conventions. New photo imports are valid JPEG, 1–500000 bytes (target 200–500 KB; smaller is fine). No artificial padding. Ordered list max20 unique hashes, primary first. Same bytes deduplicate within environment/shop/dataset only, never globally. Current live epoch must be checked on every action.

Proposed server-owned collections under shops/{shopId}/liveGenerations/{epoch}; each carries dataset binding:

| Collection | Content |
| --- | --- |
| managedPhotoAssets/{sha256} | schemaVersion1, dataset, hash/bytes, verified provider/accountKey/folderKey/objectKey, locationRevision, verification time, retained former locations in bounded child records |
| managedPhotoAccounts/{accountKey} | opaque account key, verified provider subject, environment/dataset/purpose live or backup, folder binding, configured priority, capacity/reservation and reconnect state, secret reference only |
| managedPhotoHeads/{productId} | ordered hash/size references, dataset, accepted edit/operation ID, version/conflict evidence; no storage locators |
| managedPhotoOperations/{operationId} | immutable request digest, actor, dataset, lease/stage/terminal result; same digest retry, changed digest rejected |
| backup manifests and pins | immutable snapshot ID and verified backup blob handles independent of live locator |

Clients cannot write registry/operations directly or read internal account/locator metadata. Callable Functions expose only authorized head/reference metadata and bounded bytes. Distinct managed photo audience and cursor; never expose existing private heads or costs to Staff. One explicit server-owned managedPhotoProtocol/current marker document inside each generation (schemaVersion1, matching dataset/epoch and active state) will select sole writer/reader per generation, combined with compatible client gate and rejection of legacy photo edits when managed. Phase 2A checks this marker internally but implements neither cutover nor legacy writer fencing; no real marker activation. No dual independent authoritative heads; marker stays absent until reviewed cutover. No legacy migration needed for initial fresh empty synthetic/Staging test dataset, but no reset by these PRs. Existing production adoption/archives and old-client compatibility need explicit separate rollout.

## Import and publication

```mermaid
sequenceDiagram
  participant A as Admin Android
  participant L as Room and cache
  participant F as Functions
  participant P as Provider
  participant R as Registry
  A->>L: Sample image, canonical JPEG, hash
  L->>L: Durable blob and immutable pending edit
  L->>F: uploadAsset(operation, hash, size, bytes)
  F->>F: Verify Auth, Admin, dataset and epoch
  F->>R: Existing verified asset or reserve operation
  F->>P: Idempotent create exact bytes
  F->>P: Read back and verify SHA and size
  F->>R: CAS verified location and terminal result
  L->>F: publishPhotoHead(operation, ordered refs, version evidence)
  F->>R: Transaction verifies membership, product, all assets, concurrency
  F-->>L: Accepted or conflict/retry
```

Android import camera/gallery sampled decode off main thread, bound source size, pixels and dimensions, correct EXIF rotation, preserve aspect/detail, encode pixels to strip EXIF, bounded quality/downscale attempts, fail explicit invalid/oversize; never full-resolution bitmap or unbounded read. Keep form on rejection/cancel and existing process-death recovery. Canonical compression once before hash, no recompression on copy or restore. Server independently validates actual image format/dimensions and byte/hash (phase1 verifies identity only). Keep existing cache/prior photo edits, durable Room operation actor/session and WorkManager retry; no extra permanent originals. Publish only verified refs, recheck product lifecycle and accepted version; retain existing ordered-group conflict contract (not upload time). Upload retry separate from head retry, persist same operation identity. Superseded or interrupted upload may leave retained orphan; never auto-delete.

## Authorization and read flow

Gen2 callable Functions in existing region asia-south2 check verified Firebase Auth, current active membership, fixed shop and exact dataset/epoch, accepted product and product-to-ref relation. Admin writes/manages; active Owner and Staff with normal catalog access read photos only. No private cost, contact, stock/sales permission expansion. Guessed hashes do not authorize reads. Deny wrong shop/dataset, inactive/pending, stale account, tombstoned product, unreferenced asset. Admin SDK bypasses rules: recheck authorization before side effect, inside CAS and after provider I/O before response. Return bounded verified bytes, not provider URLs/credentials. No raw payloads, IDs or tokens in logs. Allowlisted denied/session-changed/invalid-photo/verification-failed/reconnect-required/capacity-exhausted/retry/conflict. Enforce byte/count caps and rate/concurrency limits. App Check optional and never replaces authorization.

Android validates every response before atomically caching bytes. Serving locally cached photos follows existing authorized offline membership policy; known denial, account/role/dataset change stops work and clears presentation eligibility. Staff never prompt for Drive. Setup preserves proof of public catalog, stock, permitted sales and Admin private costs; new distinct photo head/cursor records confirmed references independently from individual blob availability. Missing/unavailable shows pending/retry, not an accepted empty list, product removal, false photo-ready, or skipped invalid manifest. Core setup can complete with proven business state while managed photo bytes retry; old protocol is unchanged before cutover.

## Provider boundary

`putIfAbsent(scope,destination,reference,operationId,bytes) -> location` and `read(scope,location,maxBytes) -> bytes`; adapter must bind opaque IDs to trusted scope and configured account/folder, create immutable idempotently, bound read before buffering, private object provenance. Server selects provider, not client supplied URL/path/locators. Capacity/grant/reconcile added in their own phase. Provider I/O outside retried Firestore transactions: reserve first, I/O, then CAS. Interrupted jobs retry same identity; never pretend unverified pointer committed. Phase1 pure module functions/src/managed-photo-assets.mjs verifies bounded identity and destination and stages candidate bytes via fake adapter; no endpoint, registry, auth, image decoder, OAuth or production adapter. Future Drive/S3/Firebase Storage implementations pass same contract.

Admin one explicit connection per legitimate account, minimal drive.file OAuth. Use existing Android supported AuthorizationClient offline server authorization-code consent with a one-use short-lived Admin enrollment attempt and exact current workspace binding; exchange code server-side, verify Google subject through OIDC userinfo using access token obtained directly from Google. Browser fallback only if required, with state nonce/PKCE and equivalent verified client binding. Never infer subject from email or Firebase sign-in. Secret Manager server-only refresh token, short-lived access token server memory; no credentials in Android, Firestore, backup, logs. Separate env OAuth clients/folders/secrets. Reconnect explicitly for invalid_grant/revocation, no routine prompts or missing-token success. If supported exchange/refresh or quota under drive.file cannot be verified, remain gated; no wider scope. No public sharing or unrestricted scan. [Drive scopes](https://developers.google.com/workspace/drive/api/guides/api-specific-auth), [server OAuth](https://developers.google.com/identity/protocols/oauth2/web-server), [Functions secrets](https://firebase.google.com/docs/functions/config-env), [callables](https://firebase.google.com/docs/functions/callable).

## Capacity, move and reconcile

Primary then explicitly consented secondary in priority order. Conservative configured cap/headroom plus atomic concurrent reservations; check real about.get storageQuota access with drive.file, unknown quota not infinite. Separate storage full from throttling/transient failure; if all unavailable keep pending with actionable state. No account creation, payment or deletion. 10k unique maximum-size photos = 5 GB decimal, excluding backups, metadata, other account contents.

Managed move explicit Admin chooses configured source/destination; bounded resumable job pins source revision, reads exact bytes and re-verifies, idempotently writes destination, reads back, verifies then transaction CAS expected revision and current authorization. Never change refs or recompress. Old location retained/pinned across in-flight reads/backups. Interrupted or failed CAS retains original; retry stable operation. Manual reconcile explicitly grants selected known relocated files through minimal picker access; verify exact hash/size and folder/account provenance, CAS expected missing revision. No name-based search, arbitrary scan, deletion or unsupported recovery claims. See [operations](../../sync/managed-photos/operations.md).

## Portable backup

Independent committed snapshot + manifest with all exact verified blobs and pins; restored using staged generation and existing validation/activation. Separate optional backup account consent. Never restore live locator credentials or merely assume assets at current location are safe. See [backup](../../sync/managed-photos/backup.md).

## Acceptance

[Phased plan](../plans/2026-12-28-managed-photo-assets-plan.md) includes interfaces, test gates and verified status. No hosted changes, data resets, physical device install, OAuth consent, live quota/billing, deploy or irreversible cleanup. Synthetic tests do not prove real provider access. Room remains v1 under current pre-release policy; explicit schema/portable/wire compatibility boundaries. Existing production stays unchanged until separate approval.
