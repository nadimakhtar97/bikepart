# Exclude activated shop databases from Android system backups

BikePart's verified portable shop backup must not be confused with Android's
own Auto Backup or transfer to another phone. A restored/setup generation is
not always stored under the Android database directory: `ShopStorage.database`
returns an absolute path below `filesDir/shop-activations/`. The same
directory contains the selected-generation journal, WAL/SHM files, blobs and
activation recovery copies. The previous XML exclusion covered the database
domain but not this file-domain tree.

Following the [Android Auto Backup documentation](https://developer.android.com/identity/data/autobackup#include-exclude),
all three supported Android backup modes now explicitly exclude
`file/shop-activations/`: legacy full backup, cloud backup and device-to-device
transfer. The directory exclusion covers all nested generations and journal
files. The normal database exclusion and existing cache/preference exclusions
remain. This is a configuration fix only; no active database is moved,
deleted or migrated. User-exported verified portable archives and independent
BikePart backup/restore functionality are unchanged. No cross-platform
transfer destination is configured.

**Verification:** JVM regression failed on the previous XML, then passed.
The actual packaged-resource instrumentation checks the real ShopStorage
activated database path, sidecar files and journal against all three
exclusion modes. That test plus RestoreActivationTest, LocalBackupTest,
and RestoreValidationTest passed 24/24 on a disposable API37 emulator.
No system backup transport, cloud transfer, physical phone or real data was
used, so actual OEM transfer testing remains pending. Existing raw DB copies
are not remotely erased by changing these rules.

Separate audit finding: RestoreWorkflowTest UI tests timed out at "Checking
this phone…" (3/4 failures), including after a fresh synthetic app-data reset.
The class uses the old HiltShopTest fake membership without the Firebase
real-auth/verified-marker fixture required by current phone setup. The
diagnostic captured the gated screen. This does not demonstrate a regression
from this XML-only change; repair and rerun the verified restore UI fixture
as a separate readiness item. Do not weaken setup gating to pass the test.
