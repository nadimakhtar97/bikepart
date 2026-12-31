# Only the verified BikePart backup should move shop data

Android's automatic backup and phone-transfer rules previously excluded known
Room, photo, archive, update and SDK preference paths, but left other file
domains or future files eligible. A new SDK or app file could silently fall
outside the hand-maintained directory list. The main manifest still opted in
to Android system backup.

BikePart already has its own verified local/Drive backup and restore flow.
That is the only supported way to transfer private shop state and inventory.
This change opts out of Android automatic system backup and explicitly
denies all documented raw file, root, database, shared-preference, external
and device-protected domains in both legacy and modern cloud/device-transfer
rules. Keep explicit named exclusions as readable documentation of the
important existing data trees. Android manufacturers may honor the device
transfer rules differently even when automatic backup is off; a physical
OEM transfer test is a separate gate.

We inspected the cached Firebase Installations 20.0.0 implementation: it
uses a non-backup directory for current installation state and attempts to
move a previous dynamically named file from filesDir. We did not inspect
any actual credentials or claim the current SDK normally backs up its
tokens. Denying unknown file paths prevents a future or leftover file from
becoming eligible by default.

No backup archive, export, Room data, stock, primary authority, or remote
Firebase data is changed or deleted. Explicit BikePart backups still use
the existing application APIs. Do not infer that a system backup was ever
created or that an OEM transport was exercised. There is no iOS companion
app or cross-platform transfer association; a future iOS app needs its own
explicit transfer policy, not a fabricated platform identity.

Reference: [Android's Auto Backup and device-transfer configuration](https://developer.android.com/identity/data/autobackup).

## Verification

The two JVM regression checks failed on unchanged develop: the main manifest
was opted in and legacy raw domains were not wholly excluded. Both pass
after the change, along with all 171 JVM tests. Debug and instrumentation APK
builds pass. On a disposable API 37 emulator, all 16 focused packaged-rules,
real local Auth filename, local backup and restore validation tests passed
using synthetic data. Device transfer and actual backup transport were not
run; the APK resources and normal explicit backup behavior were verified.
