# Backup and restore regression fixtures

## Why this matters

The older UI tests sometimes stopped at the notification prompt, before the backup or restore screen was ready. One other test checked the backup button before the selected Drive folder had loaded. These failures did not prove that a customer's data was lost, but they left important recovery cases unverified.

## What changed

- Use the existing real, emulator-verified Admin session for backup UI checks and grant the test notification permission in both UI classes.
- Wait for Compose to be ready and the selected Drive target to be loaded. Keep the same enabled-control, recovery-copy, history and stock checks.
- Rename the local-capture test to identify the Admin role it actually uses; the app already restricts this action to Admin. No permission contract changed.
- Supply the mandatory local Auth port to the portable HTTP test during verification. This is a test-run argument, not a production configuration change.

## How to review

Follow [SETUP.md](../../SETUP.md) for the synthetic Debug build and local Firebase emulators. Run BackupWorkflowTest and RestoreWorkflowTest; run PortableBackupHttpDeadlineTest with the explicit `liveAuthPort` instrumentation argument matching the loopback Auth emulator (9099 in this run). Then run the full local backup, restore validation and activation, backup workflow, retention, portable chunks and managed snapshot/staging lifecycle suite. Check that existing recovery checks remain unchanged.

## Evidence

Exact develop base `0ee69c9942e3844810612015248e6660a09dee39`. Actual API 37 emulator: 36/44 baseline, 8/9 focused rerun, then 44/44 in a fresh run after waiting for the exact Drive status (157.328 seconds). All tests ran; no AndroidRuntime crash. Debug/test APK build passed. Cases include LocalBackupTest, RestoreValidationTest, RestoreActivationTest, RestoreWorkflowTest, BackupWorkflowTest, BackupRetentionTest, PortableBackupChunksTest, PortableBackupHttpDeadlineTest, ManagedPortableBusinessSnapshotTest and ManagedRestoreStagingLifecycleTest.

No real Drive, physical phone, hosted Firebase, Production or signed release was tested. Application runtime and data contracts are unchanged.
