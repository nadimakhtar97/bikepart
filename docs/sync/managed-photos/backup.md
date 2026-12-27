# Portable backup and recovery (planned)

[Start here](README.md). Live sync updates today's shop; a backup is a recovery point independent of it. A Drive folder containing photos is not itself a backup.

```mermaid
flowchart TD
  S[Consistent Room business snapshot] --> M[Manifest: snapshot digest and ordered photo refs]
  M --> V[Copy each distinct blob and verify SHA/size]
  V --> P[Record durable pins and complete marker]
  P --> R[Restore verifies manifest and all blobs in isolated staging]
  R --> A[Validated activation]
```

Admin authorizes backup storage separately (can be another account/provider). Reuse an exact content blob already verified for that backup scope; record actual portable handle/revision and pin, never require today's live registry. The manifest version includes snapshot identity, archive format, hashes, byte sizes, ordered references and opaque backup handles, no credentials/live secret refs. Verify snapshot and every distinct blob before atomically committing completion marker. Interrupted backup remains incomplete and cannot be offered as a restore point. Concurrent live edits/moves cannot mutate a snapshot or pinned bytes.

Restore must read independently authorized backup handles, verify all hashes/size and consistent business archive before activating isolated generation with existing membership/stock/receipt validation. Changed provider or live folder must not prevent a valid restore. Missing/corrupt blob, wrong manifest/dataset or incomplete marker fails closed; original shop stays active, no fabricated zeros or missing photos. Restore into new live provider uses exact canonical bytes and new registry scoped to target dataset; no account credentials imported. Staff cannot back up or restore. A valid older archive follows reviewed compatibility policy; no silent migration/reset.

No automatic deletion of old live, moved or backup blobs. Future retention needs proven inventory of every pin, in-flight reader and committed restore point, separate approval, dry-run and recoverability verification. Optional independent backup reduces single-account loss risk, does not guarantee recovery if both copies lost. Lost unsynced phone edits cannot be recovered without a completed backup.
