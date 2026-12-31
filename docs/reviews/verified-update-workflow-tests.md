# Review: restore the real update workflow test coverage

## Problem

The update reminder test could not reach Stock, even on unchanged develop.
It timed out before it exercised the reminder. Since phone setup now verifies
the signed-in account and shop, supplying an in-memory Admin is no longer
sufficient for a real MainActivity workflow.

## What changed

Use the existing VerifiedActivityTest fixture, which creates synthetic
anonymous Auth and approved membership in the loopback Firestore emulator,
seeded for the local test dataset. It exercises the app's verified workspace
rather than forcing a ready screen or removing the sign-in checks.
Grant notification permission consistently in this test class.

No production code, update behavior, reminder timing, checkout, stock,
authorization or signing configuration changes. All five original tests retain their assertions.

## How to try

Use only a disposable Android device/emulator, a synthetic Debug build
([build setup](../../SETUP.md#clean-checkout-and-pull-request-checks)), and
the local demo project in [the Firebase emulator runbook](../../SETUP.md#debug-firebase-emulator-mode).
For these tests Auth and Firestore alone are sufficient:

```sh
firebase emulators:start --only auth,firestore --config firebase.primary-checkout-dev.json --project demo-bikepart-ci
```

In a second terminal, check the emulator serial with `adb devices`, then
forward ports for the disposable emulator (replace the serial if needed):

```sh
adb -s emulator-5554 reverse tcp:9099 tcp:9099
adb -s emulator-5554 reverse tcp:8080 tcp:8080
./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.UpdateWorkflowTest
```

Expect all five cases to pass: app version in More, manual check and retry
without changing shop records, release details in light/dark at 100% and
200% text, cancellation when backgrounded, and a deferred update reminder
that preserves Stock filter input and saved shop data.

## Verification

- Before: the original test on the unchanged develop runtime, distributed in
  an otherwise unrelated test-only branch, timed out waiting for Stock at
  UpdateWorkflowTest.kt:191 even with the local emulators running (1 failure).
- After: all five UpdateWorkflowTest cases passed together on the same API 37
  emulator with Auth and Firestore running in `demo-bikepart-ci`, in 41 seconds.
  This includes activity recreation and the original reminder/filter assertion.
- Debug and test APK builds, unchanged JVM task (165 passing results from
  Gradle cache), and Android lint passed. No physical phone/hosted Firebase,
  update download or release publication was tested.

Reference: [Firebase Authentication emulator](https://firebase.google.com/docs/emulator-suite/connect_auth)
supports testing anonymous sign-in and cross-service rules using matching
synthetic project IDs, instead of touching real accounts.
