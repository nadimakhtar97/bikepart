# Diagnose a shop that is active but not syncing

The [sync guide](../sync/live-sync-explainer.md#if-this-phone-cant-confirm-live-sync)
now shows admins how to compare the phone's current shop ID with Firestore's
dataset ID without changing anything. Signing in can succeed while the phone
still has a different set of shop records. Live sync must not mix those records.

To review with synthetic data, compare the manifest of a test phone's local ZIP
with the test shop marker. Try a matching and a nonmatching pair. A mismatch
means stop and investigate; a match means continue checking access and setup.
Keep the ZIP private and do not edit the marker or restore either copy for this
check.

Checked the current marker reader, archive manifest and backup instructions in
source. No device, backup restore or Firebase action was performed for this PR.
This follows [Android's offline-first guidance](https://developer.android.com/topic/architecture/data-layer/offline-first)
by treating the records on the phone separately from the cloud connection.
