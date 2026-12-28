# Portable backup on the phone (inactive Staging implementation)

[Start here](README.md). This is the managed-photo replacement path, not the current production backup.

## What the Admin does

1. Open Backup. Authorize an independent backup account once, explicitly; it is not the live photo account or a phone-owned Drive folder.
2. Select the backup target and confirm **Create backup**. The phone captures a fixed business revision, including ordered product/template photo references.
3. The phone uploads bounded verified 64 KiB chunks. It remembers exactly where it left off; pause is not deletion. Retry resumes the same immutable capture and server offset, rather than creating another backup.
4. A photo already verified in the independent backup account can be reused after fresh verification. A missing first-time local photo remains pending until the exact photo is available; no partial capture is listed as complete.
5. Only when the independent snapshot, all referenced blobs, and the exact manifest are verified does the server publish a complete recovery point. An explicit successful cancel or verified completion removes only app-owned temporary capture files; never existing photos or provider backup objects.
6. Select a completed recovery point and **Validate restore**. The phone downloads exact pinned objects from the selected independent account even if the old live generation is no longer active, verifies all hashes, reconstructs a complete v3 archive, and runs the existing isolated database/relationship validation. This displays a preview and never activates a live replacement. The phone discards the private download and isolated validation files before displaying the summary; Dismiss preview only clears the summary. See [lifecycle safety](lifecycle.md) for exact cancellation proof and process-death cleanup.

Staff cannot enroll backup accounts, list backup history, upload backup data or restore. Current verified Admin membership and backup-account authorization fence every remote action. Local temporary material is in private no-backup storage, scoped to the actor, shop and generation. Another Admin can explicitly cancel orphaned server drafts; they cannot resume another actor's local source material.

## Costs and limits

The short-lived staged transport uses server-only Firestore chunk documents and Functions calls before storing verified immutable objects in independent Drive. This is a bounded correctness-first implementation, not a free unlimited backup service. Large snapshots cost Firestore operations, Functions execution and provider storage; review actual Staging usage before any production decision. Max 2 active captures per shop; one in-flight object per capture, 64 KiB chunks; restore pages are bounded. The phone checks conservative free space before reconstructing. Regular metadata/chunk requests retain a 30-second read deadline. Only SealSnapshot, SealPhoto, CompleteCapture, OpenRestore and CancelCapture have a 550-second read deadline matching the bounded 540-second server execution limit. Pause cancels the current HTTP socket and does not roll back server work that already committed; explicit resume reuses the same capture/offset and verifies the server state rather than issuing a new capture. No automatic provider deletion, expiry purge, billing change or hosted configuration is performed by this code.

## Verification boundary

Local synthetic Firebase Auth, Firestore and HTTPS callable harnesses exercise exact Android Room subset/manifest bytes against the same strict backend inspector. The final combined API37 run passed 30/30 (66.484s) on the integrated development checkout, including the actual backup workflow, delayed deadline/cancellation with identical retry payload, fresh Admin/Staff, relocation, Room, Compose, LocalBackup and RestoreValidation. Debug APK + instrumentation APK + lint and 148/148 JVM passed. The fake provider never calls Google. The existing independent backup and portable restore design is described in [Backup](backup.md). Live Google OAuth consent, Drive provider/account configuration, workload permissions, quota, and real-device acceptance remain pending. Fresh test-phone activation depends on the existing restore activation contract; the pre-existing exact baseline comparison issue described in [Android portable backup](android-portable.md) is separate and intentionally not altered here.


## Reproduce the isolated integration

Use pinned Node 22.15.1 and the project's local Firebase CLI, and a **disposable API37 emulator only**. Never point these tests at a real phone, Staging or Production. With the normal Debug fixture configured:

```sh
./gradlew --offline --no-daemon --max-workers=1 :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug
firebase emulators:start --config firebase.managed-photo-integrated.test.json --only auth,firestore,functions --project demo-bikepart-permissions
```

In a second terminal, confirm the exact disposable AVD serial/name, then install both Debug APKs on it. Reverse its local ports and run the representative real Android contract tests (not APKSim):

```sh
adb -s "$SERIAL" reverse tcp:9299 tcp:9299
adb -s "$SERIAL" reverse tcp:8280 tcp:8280
adb -s "$SERIAL" reverse tcp:8381 tcp:8381
adb -s "$SERIAL" shell am instrument -w -r -e liveAuthPort 9299 -e liveFirestorePort 8280 -e managedPhotoFunctionsPort 8381 -e class com.nadim.bikepart.PortableBackupHttpDeadlineTest,com.nadim.bikepart.PortableBackupCallableEmulatorTest,com.nadim.bikepart.ManagedPhotoCallableEmulatorTest,com.nadim.bikepart.ManagedPhotoFreshSetupTest com.nadim.bikepart.debug.test/com.nadim.bikepart.ShopTestRunner
```

The integrated config launches **only** local synthetic harness codebases; its fake provider does not access Google. Stop the local emulator processes when done. For standalone backend portable integration, run `bash tools/ci/test-portable-backup-callables.sh`. See the main [implementation plan](../../superpowers/plans/2026-12-28-managed-photo-assets-plan.md) for all phase evidence and activation gates.
