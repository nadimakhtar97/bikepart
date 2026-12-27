# Review the offline Staging APK

This is the first step toward [issue #134](https://github.com/nadimakhtar97/bikepart/issues/134).
Staging has its own app ID and launcher name so it can be installed beside the
normal app. It cannot connect to a shop: it has no Internet permission and only
builds with the synthetic Firebase fixture. The normal build IDs and signing
settings are unchanged.

Follow the [build steps](../../SETUP.md#offline-staging-apk) on a fresh
worktree. On an emulator with the normal app installed, install the Staging
APK and check that both launcher entries appear and have separate app data.
Use synthetic products only. Staging is not ready for sign-in or delete-sync
testing. The connected Firebase project and product deletion test remain
separate follow-up work.

PR checks are configured to reject a missing staging fixture, build the APK,
and inspect its application ID, label and permissions. No APK or device test
was run locally.
