# Portable backup and recovery

[Start here](README.md). Live sync updates today's shop; a backup is a recovery point independent of it. A Drive folder containing photos is not itself a backup.

**Status: inactive server foundation.** The versioned manifest, exact-byte verification, private durable pin registry and isolated restore staging interfaces are implemented. They are not exposed as callables or integrated into the Android backup flow. Existing LocalBackup behavior is unchanged.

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

- `portableBackupAccounts`: separately authorized backup-purpose account/provider/folder and authorization revision; enrollment and credential resolution are future integration.
- `portableBackupCaptures`: immutable capture identity and actor while pending, plan digest, expected/verified pin counts and a completion marker only after all evidence verified.
- `portableBackupObjects`: one verified immutable locator/revision per backup scope, object kind and content hash/size. A known locator on a subsequent capture still requires exact readback before pinning.
- `portableBackupPins`: one immutable capture/object association; atomically created with object and pin count in a Firestore transaction after provider readback. Retry does not double-count, and competing locators cannot overwrite the first accepted one. The provider writer must eventually reserve/reuse durable object IDs and never overwrite content.

Internal server calls require current Admin and active source generation while capturing, with current backup consent checked before/after reads and on commit. Completion reads all expected durable pins and object evidence in bounded batches, constructs and verifies the exact canonical manifest bytes, then atomically checks the source/account/plan/count and creates an immutable completion marker. An interrupted capture cannot be offered as a complete recovery point. Concurrent live edits/moves cannot mutate an immutable capture or pinned backup bytes. Future source copying must pin exact live locator/revision or use retained immutable copies until verified; no fallback to a different live location.

## Restore boundaries

Restore selects the completed marker from the independently authorized backup scope. Current Admin and current consent are required, but the historical source epoch need not still be active. The manifest is read and verified, then a trusted inspector of the staged business material must return exactly the captured descriptor and ordered dependencies; every referenced blob is streamed into isolated staging with hash/size checks and authorization fences. Missing/corrupt/incomplete/mismatched evidence discards staging, never changes the active shop. `verified-staging` means only this foundation's checks succeeded, not a ready-to-activate shop.

Future Android integration must capture all consistent LocalBackup business tables plus product/template photo dependencies (not device-specific queues), retrieve missing verified blobs, upload immutable backup objects through a dedicated backup-capable provider adapter, and reassemble the complete v3 archive independently of today's live registry. Only the existing `RestoreValidation` schema/Room/business evidence and authorized target activation path may then activate it; exact canonical bytes must be registered for the target live account. Old incompatible Room identities fail safely, never silently reset. Staff cannot capture or restore.

## Remaining work and verification

Verified: all 110 Functions unit tests passed, including 13 new focused tests. The pure domain and transaction-store fixtures exercise exact deduplication, reference order, legacy byte limits, corrupt/missing evidence, interruption, stable retry, authorization changes, competing locators and independent historical restore; All 3 focused local Auth/Firestore emulator tests passed: transaction races, role/purpose authorization and private collection denial with synthetic identities, independent historical restore and revocation fencing. Provider bytes were fake. No actual Drive-backed backup, consent, immutable streaming provider upload, business archive reconstruction, Android activation or two-device/real-provider recovery has been verified or enabled. Before rollout those integration paths and actual provider quota/fencing must be tested end to end.

No automatic deletion of old live, moved or backup blobs. Future retention needs proven inventory of every pin, in-flight reader and committed restore point, separate approval, dry-run and recoverability verification. Independent backup reduces single-account loss risk, but recovery still requires access to the backup account and surviving verified bytes. Lost unsynced phone edits cannot be recovered without a completed backup.
