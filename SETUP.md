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

The clean pre-release Room version 1 baseline must be installed on a fresh test
installation; do not update any old Room databases in place. While the committed
policy is pre-release, explicitly clear app data or reinstall the test app each
time its Room v1 schema changes. Retire old test clients before resetting their data. Even two builds using Room 1
can have different schema identities. The current portable backup format is 3;
formats 1 and 2 and archives with a mismatched Room schema identity are unsupported.
See the [schema baseline](app/schemas/README.md). Firebase and Drive cleanup is a
separate reviewed operator action, not part of the build or install command.

**BikePart Debug** installs as `com.nadim.bikepart.debug` alongside Release
(`com.nadim.bikepart`). The Kotlin namespace stays `com.nadim.bikepart`.
An older Debug installation may share the Release ID. Leave it in place on
shop devices. The new package starts with separate storage.

Only Release uses the real Firebase configuration for `com.nadim.bikepart`
in project `bikepart-e0528` at `app/src/release/google-services.json`.
Gradle rejects the module-root fallback, the wrong project or app, and missing
or inconsistent Google sign-in configuration before generating resources.
Keep the existing Release signing certificate and Firebase registration; this
local check does not establish hosted registration or release readiness.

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
no emulator listening, Firebase operations fail or stay offline.

### Open the offline demo shop

Use a disposable Android device or AVD with sample data only. After installing
the Debug fixture above, sync Gradle in Android Studio, choose **debug** for
**app** in Build Variants, select the test device and run **app** with Launch
set to **Default Activity**. A run configuration targeting MainActivity directly
opens account setup instead.

Alternatively, from the repo root in PowerShell with ANDROID_HOME set, use the
serial printed by devices in place of emulator-5554.

```powershell
.\gradlew.bat :app:assembleDebug
if ($LASTEXITCODE) { throw 'Debug build failed' }
$adb = "$env:ANDROID_HOME\platform-tools\adb.exe"
& $adb devices
$serial = 'emulator-5554'
& $adb -s $serial install -r .\app\build\outputs\apk\debug\app-debug.apk
if ($LASTEXITCODE) { throw 'Debug install failed' }
& $adb -s $serial shell am start -n com.nadim.bikepart.debug/com.nadim.bikepart.demo.DemoLauncherActivity
```

With networking off and no Firebase emulators running, leave **Staff** selected
and tap **Open demo shop**.
Expect Home with **Offline demo · Staff**. Search Stock for `brake`, open the
pads and go back to the search. In Sales open the pending customer draft,
choose Checkout, Exact amount and Complete cash sale. Check the receipt.
**Exit demo** and reopen to reset the sample stock, draft and receipt.

For catalog review choose **Admin** on the launcher and tap **Open demo shop**.
Expect **Offline demo · Admin** and a list of catalog and stock tools. Add a
category in Categories, then choose New product. Set a title, select that
category, choose Assigned fitment, the sample make and Road 125. Try buying
price 80, selling price 120, opening stock 3 and Use sample image. Save and
open Edit details. Return to the saved product, receive 2 pieces and record
a physical count of 4 with a sample reason. Expect stock to go from 3 to 5
to 4. Exit and reopen to discard changes or switch workspaces.

Admin is a temporary local workspace with no account privileges. The image
is a bundled icon held in memory. The phone picker, camera, scanning,
shop sync and account-only administration are unavailable. Use
manual product search and never enter real customer information.

### Debug Firebase emulator mode

Choose **Open emulator mode** to enter the usual sign-in and phone setup flow.
Demo data and permissions do not carry over.

For a disposable Android emulator, run `adb devices` and confirm the serial.
Before forwarding ports, test startup with Firebase stopped and a fresh Debug
install. Connect only the test emulator for this Gradle command.

```sh
./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.DemoLauncherTest,com.nadim.bikepart.DebugFirebaseTest \
  -Pandroid.testInstrumentationRunnerArguments.offlineDebug=true
```

To connect Debug clients, forward Auth, Firestore and Functions ports and start the local suite with synthetic data. The final primary runtime requires the explicit `-PprimaryCheckoutEmulator=true` build option. Default Debug identity remains emulator-only. The [integration tests](tools/firestore/README.md)
also create named clients with their own explicit demo project and port arguments.

```sh
adb -s emulator-5554 reverse tcp:9099 tcp:9099
adb -s emulator-5554 reverse tcp:8080 tcp:8080
adb -s emulator-5554 reverse tcp:5001 tcp:5001
firebase emulators:start --config firebase.primary-checkout-dev.json --project demo-bikepart-ci
# For primary checkout and fresh shared setup, build explicitly:
./gradlew -PprimaryCheckoutEmulator=true :app:assembleDebug
```

[Pull request checks](.github/workflows/pr-checks.yml) run on PRs to `develop` and
`main`, including docs-only changes so a required check cannot remain pending
due to path filtering. No signing key or live Firebase configuration is used.
After the new workflow passes on a test PR, a maintainer can consider requiring
**Android debug checks** and **Firebase Functions unit tests** on both branches.

With the suite running, repeat the instrumentation command above with
`onlineDebug=true` in place of `offlineDebug=true`. The online check uses
anonymous Auth and expects the local rules to deny a read outside the shop.
After testing, remove all three forwards with `adb -s emulator-5554 reverse
--remove tcp:9099`, `adb -s emulator-5554 reverse --remove tcp:8080` and `adb -s emulator-5554 reverse --remove tcp:5001`.

## PR test APKs on a phone

Same-repository pull requests to `develop` retain the checked Debug APK and
exact build identity. In Debug, choose Staff or Admin → Open demo shop →
More → PR Test Builds. Enter the PR number and tap Check build. Opening
the demo works offline. Checking metadata and downloading require a network.
The gated app also offers More → Developer Option → PR Test Builds.
GitHub artifact downloads require a signed-in browser. Read the
[phone-only PR test-build runbook](docs/reviews/pr-test-builds.md) for download,
test-only installation and the current signing limitations.

## Connected Staging APK

Use the [connected Staging runbook](docs/sync/connected-staging.md) for the
opt-in `-PconnectedStaging=true` build. It requires the registered Staging
key and configuration. Plain `assembleStaging` still builds the offline APK.
Approval Hub/IAM require the additional explicit `-PprimaryCheckoutStaging=true`
and `-PapprovalHubStaging=true` flags and matching separately approved hosted gates;
see the same runbook. Existing Connected Staging shortcuts remain unchanged.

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

## Functions unit checks on Windows

Open [Git Bash](https://gitforwindows.org/) at the BikePart checkout root (not a PowerShell command). Check `node --version` matches the pinned [Node version](functions/.node-version), then run the same local unit check as PR CI:

```bash
node --version
bash tools/ci/test-functions.sh
```

The script checks Unicode runtime parity, downloads and verifies the pinned reference artifact, installs dependencies and runs unit tests. If using WSL instead, use a separate Linux checkout and Linux Node; don't mix Windows and WSL `node_modules`. No Firebase credentials, Android Studio or emulator are needed. A green summary does not deploy or verify hosted sync. See the [local emulator guide](tools/firestore/README.md) and [connected Staging runbook](docs/sync/connected-staging.md).
