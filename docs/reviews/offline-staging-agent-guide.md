# Pick the right Android build for the test

The agent guide listed only debug and release, even though BikePart now
also has a separate Offline Staging build. The guide now says when to use
each build and why the staging APK cannot exercise cloud sync.

If you only need to check layout or local behavior, start with the
[Offline Staging instructions](../../SETUP.md#offline-staging-apk). On a
dedicated device, look for **BikePart Staging** with the staging app ID.
For Firestore behavior, use the [isolated emulator guide](../../tools/firestore/README.md)
instead. Do not install normal debug over a shop app for this comparison.

Checked the application IDs, staging fixture guard, permissions, and setup
links against the repository. Docs only. No APK was built or installed in
this PR. This follows the [Android build-variant distinction](https://developer.android.com/build/build-variants)
between a build type and the app ID that determines whether two builds can
be installed as separate apps.
