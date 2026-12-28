# Portable backup on Android: business subset and isolated restore

[Start here](README.md) · [Independent backup registry and manifest](backup.md).

A managed backup freezes a consistent business snapshot, not a collection of whichever photos are cached locally. The Android subset contains `schema.json`, all v3 business table CSVs and an incomplete manifest (`complete:false`, `managedSubsetVersion:1`). There are **no blobs/** entries. Exact ordered product and template reference lists are derived from the same captured rows. All bytes require separate verified backup pins; pending Admin photo edits or incomplete metadata block a capture rather than silently omitting data. The legacy backup reader deliberately rejects the incomplete subset.

The subset is app-private in no-backup storage, bounded to 64 MiB business material and 2 MiB manifest; the existing legacy snapshot verifier preserves exact v3 Room identity and business-table contracts. Local cached photos can be opened as bounded streams after exact SHA/size verification and current Admin/capture scope checks, not held in memory as a complete image collection.

Restore takes the exact independent backup snapshot and each deduplicated verified blob, reconstructs a complete existing v3 archive in isolated local staging, and validates current schema, relationships, receipt/history, hashes and photo dependencies. The restored material can be previewed; it does not silently replace live shop data. A later separately approved recovery-generation protocol is needed for destructive replacement of a live dataset. Historical backup bytes never need today's live photo locator.

## Verification

Current-develop integration build: Debug/AndroidTest, 148 JVM, lint passed. Actual API37 managed subset test **1/1**, existing LocalBackup **7/7**, RestoreValidation **5/5**: pending-photo capture blocked, no blob duplication, legacy subset rejected, altered blob rejected, valid reconstruction retained stock 3, Admin cost ₹65 and exact photo bytes, Staff denied capture/stream. Synthetic Android-generated ZIP independently parsed successfully by strict Node inspector (same hash, exact Room identity and ordered photo refs). Combined legacy RestoreActivation **7/11 pass**, four failures reproduced on untouched pre-photo develop `2b84f6b` API37 (same 4/11 failures, 34.708s): device-local numbering origin included in full safety-copy snapshot comparison though live_sync_clock is excluded from backup. No correction to existing activation contract in this PR; separate approval required. The streaming restore verifier leaves all existing schema/history/blob checks intact. No hosted upload, actual Drive, activation, merge or deletion of real data.

The next phase integrates explicitly authorized independent account and bounded resumable transport, complete-marker proof, restore preview UI and temporary local staging retirement. Backend/Android synthetic verification and real physical rollout are separate.
