# Portable backup and recovery

[Start here](README.md). Live sync updates today's shop; a backup is a recovery point independent of it. A Drive folder containing photos is not itself a backup.

**Status: inactive authenticated server transport.** The versioned manifest, exact-byte verification, private durable pin registry, shop-scoped independent backup consent, bounded provider writer, strict Android subset inspector, authenticated bounded callable ingress/egress and independent restore history are implemented. The callable factory is exercised only in a local emulator harness and not exported by production `index.mjs`; real provider configuration and end-to-end Android client/activation are not enabled by this stack.

```mermaid
flowchart TD
  S[Consistent Room business snapshot] --> M[Manifest: snapshot digest and ordered photo refs]
  M --> V[Copy each distinct blob and verify SHA/size]
  V --> P[Record durable pins and complete marker]
  P --> R[Restore verifies manifest and all blobs in isolated staging]
  R --> A[Existing RestoreValidation and activation]
```

## Durable contract

Admin must separately authorize backup storage (optionally another account/provider); a live photo grant never silently authorizes backups. Source project/shop/dataset/epoch and capture ID/revision/time record provenance. The capture descriptor records LocalBackup archive format 3, Room version 1 and schema identity. The provider-held canonical manifest version 1 includes a digest/size for the consistent business snapshot, ordered product/template photo references and exact opaque backup handles. It includes no credentials. Reference hashes are deduplicated within the selected backup account/folder and by object kind; order within each owner's gallery is preserved. Existing retained legacy/template blobs may be up to 20 MiB: backup copies exact bytes, not another compression pass or a live-adapter 500 KB limit. Explicit size/reference/manifest limits are required and reads are bounded by 64 KiB chunks.

The private shop-level registry is intentionally independent of source live generation:

- `portableBackupAccounts`: separately authorized backup-purpose account/provider/folder and authorization revision; explicit separate consent, reconnect and suspension are implemented in the internal service.
- `portableBackupCaptures`: immutable capture identity and actor while pending, plan digest, expected/verified pin counts and a completion marker only after all evidence verified.
- `portableBackupObjects`: one verified immutable locator/revision per backup scope, object kind and content hash/size. A known locator on a subsequent capture still requires exact readback before pinning.
- `portableBackupPins`: one immutable capture/object association; atomically created with object and pin count in a Firestore transaction after provider readback. Retry does not double-count, and competing locators cannot overwrite the first accepted one. The writer reserves/reuses durable generated provider object IDs and never overwrites content.

Internal server calls require current Admin and active source generation while capturing, with current backup consent checked before/after reads and on commit. Completion reads all expected durable pins and object evidence in bounded batches, constructs and verifies the exact canonical manifest bytes, then atomically checks the source/account/plan/count and creates an immutable completion marker. An interrupted capture cannot be offered as a complete recovery point. Concurrent live edits/moves cannot mutate an immutable capture or pinned backup bytes. Future source copying must pin exact live locator/revision or use retained immutable copies until verified; no fallback to a different live location.

## Trusted resumable job API

`makePortableBackupService` is a server-only facade, constructed from trusted environment configuration and an authenticated request, not exported as a Firebase entry point. `beginEnrollment`/`finishEnrollment` require a one-use separate consent code within five minutes, bind a distinct private backup-purpose folder, and store the refresh credential in the dedicated `bikepart-backup-*` Secret Manager namespace (explicit version, CRC32C, subject and purpose checked). Existing live `bikepart-photo-*` credentials/folders cannot authorize this purpose. The bounded list of up to five backup accounts returns only opaque account IDs and enabled state. `disableAccount` increments authorization revision and stops new access without deleting recovery evidence or folders; re-enable requires separate reconnect to the original verified subject/folder. The service currently does not expose enrollment UI or externally callable endpoints.

The additional private shop collections are `portableBackupSettings`, `portableBackupEnrollments`, `portableBackupSubjects` and `portableBackupUploads`. The latter reserves immutable generated provider IDs per scope/kind/reference, or per canonical manifest capture. Losing an upload response or interrupting a job does not discard verified pins; repeat the same capture and object. The new producer is a trusted frozen staged object, opened twice (preflight exact digest/size, then upload verification). It supplies at most 64 KiB chunks. The Drive adapter uses [the documented resumable upload protocol](https://developers.google.com/workspace/drive/api/guides/manage-uploads), aligned 256 KiB requests and server-only fixed Google HTTPS endpoint validation. Resumable session URLs never leave the adapter or persist in Firestore. A failed invocation retries the object from its start with the same generated ID; it does not yet persist byte offsets. A provider `409` is not proof of success: exact private folder/object metadata and complete streaming SHA/size readback precede verified pin publication. Unsupported or corrupt evidence fails closed and remains retained for explicit recovery, never overwritten.

Internal `reserve(plan)` binds the immutable capture; `upload(plan, {kind, reference}, openSource)` writes or rereads an exact object and returns redacted verified status; `complete(plan)` builds and writes the canonical manifest using the same immutable reservation, then commits the durable complete marker; `prepareRestore(selection, staging)` independently verifies all bytes. All verify current Admin and separate consent; source epoch remains active during capture while restore is historical. Account authorization revision is pinned across provider work and final transaction. The adapter credentials are independently refreshed against verified Google subject and current authorization; tokens may only be reused in memory for at most one minute and every use checks authorization; no token/secret reference, provider locator or upload session is returned to Android. Provider adapters are injected internally and no real Drive/OAuth/Secret Manager calls have been exercised.

### Bounded callable wire (inactive in production)

All callable names begin with `portableBackup` and capitalized action. Each request is authenticated with genuine Firebase identity and current Admin/backup consent; chunk requests are at most 64 KiB raw bytes (base64 envelope), strict shape, exact aligned offset/size and SHA-256. Data is never logged. A job is bound to one capture/actor; the server derives the plan independently from the verified staged Android subset rather than accepting a caller-supplied dependency list.

| Action | Request | Redacted response |
|---|---|---|
| `BeginEnrollment`, `FinishEnrollment`, `ListAccounts`, `DisableAccount` | shop `scope`, opaque account key or attempt ID/code as applicable | attempt ID/client ID; opaque account key/enabled status |
| `BeginCapture` | `source,capture,accountKey,snapshot` | `captureId,status,uploadId,nextOffset` |
| `AppendChunk` | `captureId,uploadId,offset,chunkSha256,bytesBase64` | `nextOffset` |
| `SealSnapshot` | `captureId` | `status,captureId,verifiedPins,totalPins,dependencyCount` |
| `ListDependencies` | `captureId,afterIndex,limit` | `references,nextIndex` (100 max, unique SHA order) |
| `BeginPhoto` | `captureId,reference` | `status,uploadId,nextOffset` (`uploadId:null` if independently verified backup copy reused) |
| `SealPhoto` | `captureId,uploadId` | `status,reference` |
| `CompleteCapture` | `captureId` | `status,captureId,planDigest` |
| `ListPendingCaptures`, `CancelCapture` | shop `scope` or `captureId` | bounded pending capture summaries; explicit cancelled status |
| `ListCompletedCaptures` | `scope,accountKey,afterCaptureId,limit` | `captures,nextCaptureId` (50 max, UUID order) |
| `OpenRestore` | `accountKey,captureId` | `source,capture,snapshot,dependencyCount,planDigest` |
| `ListRestoreDependencies` | `accountKey,captureId,afterIndex,limit` | `references,nextIndex` |
| `ReadRestoreChunk` | `accountKey,captureId,kind,reference,offset` | `kind,reference,offset,nextOffset,chunkSha256,bytesBase64` |

Private `portableBackupIngressJobs` documents hold immutable capture identity, bounded upload references and exact chunk offsets. `portableBackupIngressBudget` permits at most two incomplete captures per shop and one in-flight object per job; each staged object is bounded to the Android snapshot limit of 64 MiB or the existing 20 MiB photo limit. Duplicate requests with exact same bytes are idempotent; gaps/conflicts fail closed. Chunks are durable private Firestore records until the exact provider pin is verified. Only redundant **temporary staging chunks** are removed after such proof; explicit current-Admin cancel can remove incomplete staging even after old epoch/consent changes, never provider objects, durable pins or completed backups. Stale/pending jobs are discoverable without exposing data. Firestore staging uses additional reads/writes and storage; validate real cost, quotas and timeout behavior for large shops before rollout. Existing independently verified backup blobs are reread and reused without mobile upload. First-time missing local/cache bytes remain pending (server-side live-locator copy is not yet implemented).

The trusted parser uses pinned `yauzl` with strict bounded ZIP32 entry/descriptor/CRC/hash validation, UTF-8 CSV quoting/null tokens, exact Room v1 business column/PK/FK metadata and row counts, `shop_state` identity and independent ordered refs from `product_photos` and template `catalog.photo`. It accepts only the known v3 incomplete subset (`schema.json`, all sorted `tables/*.csv`, `manifest.json`, `complete:false`, `managedSubsetVersion:1`, no blob entries). It never executes archive DDL or extracts arbitrary paths. The exact Android synthetic API37 subset has been parsed by this Node inspector. Successful inspection is not full business invariants/restore activation or attestation of every local unsynced phone edit.

Completed history is committed with the immutable marker, independent of the old live generation. A one-hour current-Admin restore session re-verifies provider manifest and exact business subset before advertising dependencies. Each range reads the exact marker-bound immutable pin and independently consented provider account, validates HTTP range/size, and checks revocation before/after; only redacted verified chunk data is returned. Android must verify the **full** hash and size of every assembled object, compare the independently derived dependency sets, reconstruct the complete v3 archive and pass existing `RestoreValidation` before user-approved activation. A single successful range or session is not a successful restore.

No production Functions entry point is exported by this stack. The local-only harness is `functions/test/portable-backup-callable-harness`; run `npm run test:portable-backup-callable` within the Functions directory while the documented isolated demo Auth/Firestore/Functions suite runs on 9099/8080/8381. See `tools/ci/test-portable-backup-callables.sh` for the exact synthetic setup.

## Restore boundaries

Restore selects the completed marker from the independently authorized backup scope. Current Admin and current consent are required, but the historical source epoch need not still be active. The manifest is read and verified, then a trusted inspector of the staged business material must return exactly the captured descriptor and ordered dependencies; every referenced blob is streamed into isolated staging with hash/size checks and authorization fences. Missing/corrupt/incomplete/mismatched evidence discards staging, never changes the active shop. `verified-staging` means only this foundation's checks succeeded, not a ready-to-activate shop.

Future Android integration must capture all consistent LocalBackup business tables plus product/template photo dependencies (not device-specific queues), retrieve missing verified blobs, use the bounded authenticated job transport to supply exact staged streams, and reassemble the complete v3 archive independently of today's live registry. Only the existing `RestoreValidation` schema/Room/business evidence and authorized target activation path may then activate it; exact canonical bytes must be registered for the target live account. Old incompatible Room identities fail safely, never silently reset. Staff cannot capture or restore.

## Remaining work and verification

Verified locally: 138/138 Functions unit tests; real local Auth/Firestore/Functions HTTP callable workflow 1/1 passed with complete independent backup, historical restore by another Admin, exact multi-chunk bytes, Staff/direct private read denial, and consent suspension. Final stale-job discovery/cancel refinement separately covered by unit tests. Earlier 4/4 Auth/Firestore tests verified transaction races and consent fencing. Exact API37 Android synthetic subset inspection passed separately. The tests exercise exact deduplication, reference order, legacy byte limits, corrupted/missing evidence, immutable generated-ID retries, interrupted capture, manifest completion, separate consent, source/credential fences, private provider folder binding, safe upload session URLs and independent historical restore. Mock Drive and Secret Manager transports are synthetic; local Auth/Firestore tests use genuine emulator identities and transactions but fake provider bytes. No hosted provider or real OAuth enrollment, Android-to-callable client workflow, final activation or two-device real-provider recovery has been verified or enabled. Before rollout those integration paths and actual provider quota/fencing must be tested end to end.

No automatic deletion of old live, moved or backup blobs. Future retention needs proven inventory of every pin, in-flight reader and committed restore point, separate approval, dry-run and recoverability verification. Independent backup reduces single-account loss risk, but recovery still requires access to the backup account and surviving verified bytes. Lost unsynced phone edits cannot be recovered without a completed backup.
