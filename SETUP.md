# Build setup

Read this before installing build tools or running Gradle or theme commands.

## Required tools

- JDK 25. The Gradle daemon JVM is pinned in `gradle/gradle-daemon-jvm.properties`.
- Android SDK with the API 37.1 platform and Build Tools 37.0.0. Install these
  in Android Studio's SDK Manager or with `sdkmanager` using
  `platforms;android-37.1` and `build-tools;37.0.0`.
- Android SDK Platform Tools for `adb` when using a connected device.

Point Gradle at the SDK with `ANDROID_HOME` or a local `local.properties` file
containing `sdk.dir=<absolute SDK path>`. `local.properties` is ignored by Git
and is specific to each machine. Accept the Android SDK license in SDK Manager
before building.

## Build the app

**BikePart Debug** installs as `com.nadim.bikepart.debug` alongside Release
(`com.nadim.bikepart`). The Kotlin namespace stays `com.nadim.bikepart`.
An older Debug installation may share the Release ID. Leave it in place on
shop devices. The new package starts with separate storage.

Only Release uses the real Firebase configuration for `com.nadim.bikepart`
at `app/google-services.json` or `app/src/release/google-services.json`.
Keep the existing Release signing certificate and Firebase registration.

## Clean checkout and pull request checks

Debug requires the exact synthetic fixture below, including for device tests.
Gradle rejects a missing or changed copy and ignores the module-level file.
Use the checked-in wrapper from the repository root in a fresh checkout.

```sh
mkdir -p app/src/debug
( set -C; cat tools/ci/firebase-debug-fixture.json > app/src/debug/google-services.json )
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

On Windows PowerShell:

```powershell
New-Item -ItemType Directory -Force app/src/debug | Out-Null
if (-not (Test-Path app/src/debug/google-services.json)) {
    Copy-Item tools/ci/firebase-debug-fixture.json app/src/debug/google-services.json
} else {
    throw 'Debug Firebase configuration already exists; use a fresh worktree.'
}
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

The APK is `app/build/outputs/apk/debug/app-debug.apk`. Keep the fixture
installed for local testing. Debug uses only loopback Auth and Firestore.
It has no working Google sign-in credentials or Firebase Messaging. With
no emulator listening, Firebase operations fail or stay offline and local
inventory remains available.

For a disposable Android emulator, run `adb devices` and confirm the serial.
Before forwarding ports, test startup with Firebase stopped and a fresh Debug
install. Connect only the test emulator for this Gradle command.

```sh
./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.DebugFirebaseTest \
  -Pandroid.testInstrumentationRunnerArguments.offlineDebug=true
```

To connect the default Debug clients, forward both ports and start the local
suite with synthetic data. The [integration tests](tools/firestore/README.md)
also create named clients with their own explicit demo project and port arguments.

```sh
adb -s emulator-5554 reverse tcp:9099 tcp:9099
adb -s emulator-5554 reverse tcp:8080 tcp:8080
firebase emulators:start --only auth,firestore --project demo-bikepart-ci
```

[Pull request checks](.github/workflows/pr-checks.yml) run on PRs to `develop` and
`main`, including docs-only changes so a required check cannot remain pending
due to path filtering. No signing key or live Firebase configuration is used.
After the new workflow passes on a test PR, a maintainer can consider requiring
**Android debug checks** and **Firebase Functions unit tests** on both branches.

With the suite running, repeat the instrumentation command above with
`onlineDebug=true` in place of `offlineDebug=true`. The online check uses
anonymous Auth and expects the local rules to deny a read outside the shop.
After testing, remove the two forwards with `adb -s emulator-5554 reverse
--remove tcp:9099` and `adb -s emulator-5554 reverse --remove tcp:8080`.

## Functions unit checks on Windows

Use [Git Bash](https://gitforwindows.org/) from the BikePart repository root.
Check that `node --version` matches [the pinned Functions Node version](functions/.node-version)
(with a leading `v`). Then run the same local Functions check that PR CI uses:

```bash
node --version
bash tools/ci/test-functions.sh
```

Use a clean checkout. The helper checks the Node Unicode runtime, downloads and
verifies a reference file, and reinstalls the Functions packages before running
the unit tests. If you use [WSL](https://learn.microsoft.com/en-us/windows/wsl/filesystems)
instead of Git Bash, use Linux Node and a separate checkout on the Linux file
system so Windows and WSL do not replace each other's `functions/node_modules`.

You do not need Firebase login, a service-account key, Android Studio or a
running emulator for this unit check. Expect a test summary with zero failures.
A pass does not deploy Functions or verify hosted sync. For emulator tests,
see the [Functions runbook](functions/README.md); for an approved deployment
and on-phone verification, follow the [connected Staging runbook](docs/sync/connected-staging.md).

## Connected Staging APK

Use the [connected Staging runbook](docs/sync/connected-staging.md) for the
opt-in `-PconnectedStaging=true` build. It requires the registered Staging
key and configuration. Plain `assembleStaging` still builds the offline APK.

## Offline Staging APK

`assembleStaging` builds **BikePart Staging** with application ID
`com.nadim.bikepart.staging`, so it can be installed alongside the normal app.
This first variant is for testing installation isolation and offline screens
with sample data. It has no network permission and does not support Google
sign-in, Firebase sync, Drive or the production updater. It is not the connected
test shop proposed in [issue #134](https://github.com/nadimakhtar97/bikepart/issues/134).

In a fresh worktree, use the checked-in synthetic fixture without overwriting an
existing file:

```sh
mkdir -p app/src/staging
( set -C; cat tools/ci/firebase-staging-fixture.json > app/src/staging/google-services.json )
./gradlew :app:assembleStaging
```

On Windows PowerShell:

```powershell
New-Item -ItemType Directory -Force app/src/staging | Out-Null
if (Test-Path app/src/staging/google-services.json) {
    throw 'Staging Firebase configuration already exists; use a fresh worktree.'
}
Copy-Item tools/ci/firebase-staging-fixture.json app/src/staging/google-services.json
.\gradlew.bat :app:assembleStaging
```

Use `app/build/outputs/apk/staging/app-staging.apk` on an emulator or a
dedicated test device. Do not use live accounts or shop data. For sync tests
today, use the [Firebase emulators](tools/firestore/README.md).

### Download the checked offline APK

Once the workflow change is present on the repository's default branch, open
**Actions → Pull request checks → Run workflow** and select **develop**. After
the run is green, download the **bikepart-offline-staging-…** artifact and
extract `app-staging.apk`. The artifact contains the exact APK inspected by the
Android build job. It expires after seven days and isn't published as a release.
Normal PR checks still build the APK without publishing it.

Make sure Android shows **BikePart Staging** on install. Android may reject an update from another build if its test signing key differs
(for example, a local build versus a CI build). On a test device only, back up any staging-only sample
data you want first, then remove **BikePart Staging**, not **BikePart**, before
installing. The offline APK cannot run a Firestore sync test. See the
[connected staging runbook](docs/sync/connected-staging.md) for the next step.

## Theme tooling

The Material 3 contrast test checks the production BikePart light and dark
color schemes. Run it from the repository root:

```sh
./gradlew :app:testDebugUnitTest --tests '*ThemeContrastTest'
```

See [UI guidelines](docs/ui-guidelines.md) for rendered-screen verification.

## Device tests

Instrumented tests live in `app/src/androidTest`. Running them requires a
connected Android device or an emulator with a compatible system image; they are
not needed to assemble the APK.
