# Managed photo bulk move (inactive backend)

An Admin chooses a source and destination from approved live accounts. Preview freezes a page of up to 50 exact photo references and current location revisions; count/bytes describe this page only, not total account usage. The next cursor is the last included hash if more records exist. Explicit confirmation selects a nonempty subset. No provider locators, secrets, or filenames are returned. Existing product references remain unchanged.

All requests include the active `scope`. Callables are defined but not exported/deployed:

- `managedPhotoPreviewMove`: sourceAccountKey, destinationAccountKey, operationId (new UUID), afterSha256 (null or previous cursor), limit 1–50; returns job summary and assets (reference, locationRevision, state). Repeat same request returns frozen job, not a new page.
- `managedPhotoConfirmMove`: jobId, selectedSha256 (unique subset). Repeating same selection is safe; changing it after confirmation is rejected.
- `managedPhotoReadMove`: jobId; returns selected asset details and summary.
- `managedPhotoRunMove`: jobId; processes at most one selected asset, returning summary. Call again on ready; running means an existing in-flight lease; wait/retry. No background auto-run or deletion.
- `managedPhotoPauseMove` / `managedPhotoResumeMove`: jobId; pause stops future items, not an already executing provider copy. Explicit resume allows retry of blocked work.
- `managedPhotoListMoveJobs`: afterJobId (null or prior cursor), limit 1–50. Lists jobs for the same authenticated Admin in the current generation; permits recovery on another phone with that Admin account. No access to prior epoch.

Summary: jobId, sourceAccountKey, destinationAccountKey, state, assetCount, totalBytes, verifiedCount, conflictCount, pendingCount, blockedReason, nextAfterSha256. Read/preview/confirm also include assets. Complete means all selected items settled; a positive conflictCount means some were not moved and must be reviewed with a fresh preview. Empty page is complete. A new cursor pass starts another explicitly confirmed job; concurrent new photos before the cursor may require a fresh pass from null.

Each item has a server-generated stable operation UUID. A short durable lease prevents duplicate active processing; after timeout retry uses the same ID and verified CAS. Known quota/reconnect/verification/retry reasons block instead of silently changing the selected destination. Competing move may resolve as a visible conflict; all verified old copies are retained. No automatic deletion or provider listing. Only server account selection and active Admin role can authorize operations.

Real Drive OAuth and Staging remain gated. This backend is not a UI or production activation. Synthetic tests cover bounds, explicit selection, retries, lease/pause, conflict, and revocation.

## Android Admin workflow and verification

After verified managed mode, open Google account → Product photo storage. The Move stored photos section chooses two approved accounts, previews a maximum 50-photo batch with exact byte count, and requires explicit confirmation. A saved job is recoverable from the bounded server list after process restart; no automatic transfer on open. One provider move per callable, bounded interactive retries; Pause stops future items, source copies are retained. Continue to the next explicitly confirmed batch if a cursor is present. Conflict counts require a fresh preview, not false success.

Recover a missing stored photo lists approved account asset references/revisions (including a disabled source for discovery, never provider I/O) and opens the system file picker for a specific document. Android reads at most 500001 bytes, rejects wrong size/hash without recompression, then asks to confirm recovery to an enabled approved account. The server verifies canonical exact bytes and CAS location revision; old copy retained. No raw provider IDs, unrestricted scan or Drive access token passed to phone. The Android system picker itself requires physical acceptance; the actual callable and exact-byte client path are synthetic verified.

Sync status distinguishes full capacity and queued photo updates; a blocked upload does not prevent receiving previously accepted images. Actual API37 + local Auth/Firestore/Functions: all **9/9** managed callable, fresh setup, Room quota/queue and real Compose confirmation tests passed; real Admin→secondary move, exact selected-byte reconciliation, Staff current ref unchanged/read and direct denial verified. Existing 126 backend units and 4/4 actual authority/operation tests were verified by the preceding backend phase. Debug, AndroidTest, 148 JVM tests and lint passed. In a combined portable restore regression invocation, 4 legacy RestoreActivation tests failed on the existing device-only numbering-origin comparison; separate baseline diagnosis underway, unrelated scope not included here. No real Drive/OAuth, hosted activation or deployment.
