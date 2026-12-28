# Managed photo capacity, moves and reconciliation

[Start here](README.md).

The server now selects from the Admin's existing ordered account list. It never
creates or connects a provider account by itself. New uploads first check Drive's
actual account usage and limit through the existing private, subject-bound
drive.file grant. An unknown quota, rate limit or temporary network problem
is a retry, not permission to send bytes to another account. A known full or
reconnect-required account can fall back to the next explicitly connected,
enabled account.

## How the upload remains safe

Before creating a file, a Firestore transaction checks current Admin access,
dataset, generation, account membership and the capacity ledger. The ledger
uses exact decimal bytes, subtracts conservative headroom (default 50 MB),
held reservations and commits after the quota sample, and applies a trusted
configured budget. The provider still controls the real quota; outside writes
and delayed quota accounting can race the estimate.

A stable outer operation contains an immutable candidate identity for each
approved account it has attempted, bounded by the enrollment maximum of five.
The existing upload registry reserves the provider object key before writing
and verifies SHA-256 and size on readback. On retry it uses the same candidate.
Only a successful verified publication settles reserved bytes to committed
bytes. An ambiguous attempt is kept and counted; it is never deleted, expired
or reclaimed automatically. If another upload already verified the same
hash, the server reads the actual registered account instead of assuming the
primary account, confirms the bytes, and deduplicates.

Private records live under the active generation:
`managedPhotoCapacity/{accountKey}`, `managedPhotoOperations/{operationId}`,
`managedPhotoAssets/{sha256}` and `managedPhotoRetainedLocations/{hash}-{revision}`.
Clients, including Admins, cannot read or write these Firestore paths directly.

## Move a photo

An explicit Admin operation chooses a connected destination account and
supplies the current expected asset location revision. The server reads the
verified source, reserves space on that destination, creates an immutable
candidate and rereads exact bytes there. A transaction compares the original
registry locator/revision, current generation and destination grant, retains
the original location record, and changes only the current locator/revision.
Product photo lists, ordered reference hashes and sizes never change.

Concurrent moves cannot both replace a locator. The losing candidate and its
reservation are retained. A successful operation can be retried with the same
identity without copying a second time. Failed moves never fall back to an
unselected destination. Both old and new copies remain private; no delete
operation is implemented. Backup/source pins cannot be invalidated by cleanup
because cleanup is not part of this phase.

## Reconcile a relocated/missing provider copy

An Admin can explicitly reconcile **one specifically granted object key** from
an approved account, using the expected registry revision. The server verifies
ownership/permissions and exact SHA-256 and size. An existing bound managed
file may be adopted directly; a specifically drive.file-granted private file
without managed metadata is instead copied into the registered private folder
using a durable capacity reservation and verified readback. Its original
bytes remain untouched. There is no whole-Drive listing, search by file name,
arbitrary URL, folder or new permission grant. If access to that exact file
was not granted, recovery stops. If the registry itself is missing, use a
reviewed recovery path rather than reconstructing it from an untrusted filename.

## State and boundaries

The internal callable service defines `managedPhotoMove` and
`managedPhotoReconcile` (one asset per bounded request), returning only stable
reference, status and location revision. They are **not exported by the
deployed Functions entry point**. No Android Move/Picker/preview or batch queue
is implemented by this server PR. An operator may still need explicit
reconnect, sufficient account capacity or assistance recovering a held
candidate. A separate reviewed cleanup workflow must validate all pins and
actual provider contents before any deletion; no automatic cleanup here.

Tests use only synthetic provider bytes and Auth/Firestore emulators. Real
Drive quota, OAuth, provider copies, user consent, deployment and activation
remain unverified and require separate approval. No real credentials were
accessed or stored.

## Explicit selected file recovery from Android

Native system file picker grants access to exact chosen bytes, not a Drive object ID. The inactive `managedPhotoReconcileBytes` callable accepts scope, registered reference, operationId, destinationAccountKey, expectedLocationRevision and canonical `bytesBase64` (maximum 500,000 decoded bytes). It verifies the exact pre-existing registered hash/size and Admin authority, reserves destination capacity, writes a new private managed object, verifies readback, and atomically changes the locator revision while retaining the previous locator. It accepts an explicitly selected approved destination even if it is the same account. The original file is not modified/deleted and bytes are never resized or recompressed. A changed image or stale revision is rejected; this is not arbitrary photo replacement. It returns `{status:'reconciled',reference,locationRevision}`. No broad storage permission, Google access token, raw Drive object ID, or public file link is needed by this route. Actual Android picker UI and hosted Drive remain gated.

`managedPhotoListAssets {scope,accountKey,afterSha256,limit}` gives Admin-only bounded registry discovery (1–50 references, exact revisions and nextAfterSha256 or null). It works with one approved account and even a disabled but still approved source handle because it reads no provider. The destination for recovery must still be enabled and verified. The app can match the chosen file's hash against these references without raw provider identifiers.
