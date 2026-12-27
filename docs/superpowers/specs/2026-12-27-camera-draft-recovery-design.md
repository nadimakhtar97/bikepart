# Product camera process-death recovery

The real Staging incident is a Linux low-memory kill while external camera is foreground, not just Activity recreation. The existing SaveableStateHolder/ActivityResultRegistry preserves transient navigation and saved instance state but cannot recover a new process without that state.

## Design
- Reuse the existing app-private camera capture files, with a bounded versioned AtomicFile journal in noBackupFilesDir. Scope it to the exact verified workspace, form mode/target and process instance. Persist the full unsaved form and pending capture filename before starting the external camera; skip launch if persistence fails.
- Only the already-authorized Ready workspace can restore a draft. Discard foreign/denied/expired and invalid-target records. Never open a screen on an unverified or changed workspace. No cloud data, product save or permission expansion.
- If the original ActivityResult is missing after a cold restart, reopen the original product form. A valid nonempty capture can be reviewed and explicitly accepted or discarded; empty captures leave a recoverable form. Ordinary camera callback handling remains normal; stale callbacks cannot add a second photo. Clear the journal before Save submission to avoid resurrecting a potentially committed Create; remove associated app-private camera files upon successful save or explicit form discard; expire abandoned records after 24 hours.
- Do not rely on state bundles, keep a permanent general-purpose autosave, or change Room/Firestore/backup contracts. Added journal is private, installation-only, bounded by size/lifetime. Existing user-provided photo picker URI access is not enlarged.

## Verification and limits
- The cold-start harness supplies a synthetic verified Ready gate to the actual MainActivity and ShopApp, with a separately instantiated disk journal and old process token. It does not rely on a prior ActivityResultRegistry, state bundle, or composition. Reverting only ShopApp recovery to its old routing causes the same regression to fail; the fixed APK passes.
- The camera journal is for interruption during the external camera operation, not general autosave. A resolved record is retained for cleanup but is never cold-restored; a process claim preserves pending data for a subsequent process if interrupted again.
- Existing gallery URIs are preserved but their Android picker grants are not expanded. If a gallery grant is no longer available after a restart, the existing unavailable-photo/error flow requires the user to reselect it. Camera outputs use private files and do not depend on an external picker grant.
- Synthetic API 37 tests pass, but the actual physical-device low-memory kill and vendor camera must be retested. ProductPhoto currently reads bounded compressed photo bytes into a ByteArray before sampled decoding; this is a possible transient memory cost, not established evidence of a leak. No memory optimization or lower RSS is claimed here.
