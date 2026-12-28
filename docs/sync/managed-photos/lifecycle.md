# Managed backup lifecycle safety (follow-up)

[Start here](README.md). This follow-up is separate from the existing legacy restore activation issue. It changes only temporary managed backup/preview lifecycle; no hosted rollout, live generation replacement, photo deletion or provider backup retention change.

## Why cancellation needs proof

A phone records that a capture *may* have been submitted before sending the first request. A dropped request or cancelled socket leaves an uncertainty: no pending server row right now does not prove that a delayed BeginCapture cannot commit. The phone must retain its draft until cancellation returns a terminal proof.

For cancelling a local draft, the phone sends the same exact source, capture identity, backup account and snapshot hash/size used for Begin. The server checks current Admin and the exact scope/account. If no job exists, the Firestore transaction creates a **cancelled tombstone** in that capture's own job slot, without taking a pending-upload budget slot. The small terminal tombstone is retained rather than expiring a safety fence. Missing ingress with independent durable capture/completion or active-budget evidence fails closed instead of issuing cancellation proof. Begin and Cancel read/create the same document, so whichever transaction wins, a successfully cancelled identity cannot later start. A known job must match that descriptor and actor; a cancelled job is idempotent, and a completed/fully pinned job rejects cancellation rather than deleting a recovery point. Existing current-Admin cancellation by ID for known orphan pending jobs remains supported. A disabled but previously approved account may cancel its exact never-begun draft.

Only after the exact cancelled response does the phone delete its own immutable temporary subset/journal. No server-list absence inference, no provider-object deletion. A lost cancellation response can be retried with the same descriptor. If the backup already completed, Resume verifies the completion before local retirement.

## Why restore previews no longer retain archives

The current restore route displays only the verified summary. Downloaded subset, exact photo blobs, full archive and isolated validation DB are therefore scoped to a single private UUID staging folder. Validation returns product count and revision only. The full folder is removed in a non-cancellable cleanup on success, failure, cancellation or membership/session change; dismiss/Back/recreate holds no downloaded archive. Leaving the route or changing its authorization generation cancels the current socket immediately; cleanup runs without requiring the old membership.

A process-wide gate serializes active managed restores with cleanup. Shop reopen and a subsequent restore reclaim abandoned exact canonical UUID staging folders under the current shop's private no-backup drive root. Top-level symlinks, non-UUID entries, durable backup drafts, live database, live photo cache and provider objects are not deleted. Nested symlinks are not followed. A reopen never waits for or sweeps an active restore; its own finally handles cleanup. There is no new automatic provider retention/deletion.

## Verification

- Synthetic Functions red: three exact-descriptor cancellation expectations and an independent-evidence case failed before the correction; green focused 12/12 and full 177/177 pinned Node units.
- Actual local Auth/Firestore/Functions callable test: 1/1 final (32.0s) includes cancellation before begin, begin before cancellation, concurrent transaction contention, exact replay, unauthorized/wrong descriptor denial, complete conflict, orphan durable evidence denial and independent historical restore.
- Actual pre-fix API37 restored business data but failed the staging-directory-empty assertion. Final exact stack API37 32/32 (72.633s) passed: two interrupted local slots safely retired, delayed starts denied, next backup completes, repeated historical preview and real session-current interruption leave no staged archive, cancellation/reopen preserves active transfer and sibling/symlink targets. Debug and test APKs, lint and 146/146 JVM tests passed. These exercise the exact Shop operations used by the route; actual system-Back/recreate taps and OS process death were not separately driven, and no real Drive or shop device was involved.
- Reproduce using the [integrated local emulator config](portable-phone.md), plus com.nadim.bikepart.ManagedRestoreStagingLifecycleTest. The same production Shop cancellation and preview operations are used in the managed Backup route and exercised via actual synthetic Android HTTP integration.
