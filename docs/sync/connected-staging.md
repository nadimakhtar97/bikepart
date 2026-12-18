# Connected Staging

The Android app `com.nadim.bikepart.staging` is registered in
`bikepart-staging-97` for [#223](https://github.com/nadimakhtar97/bikepart/issues/223).
Its dedicated test certificate SHA-1 is
`1C:1D:5E:47:82:4A:84:2B:82:F3:55:B0:AD:E9:4E:EC:89:39:21:74`.
The [offline baseline](../../SETUP.md#offline-staging-apk) remains the default.
Both modes use the same package and APK output path. Copy the APK before
switching modes. The dedicated test key differs from the offline debug key.

## 1. Build on the authorized signing machine

Confirm the active account and project with `firebase login:list` and
`firebase projects:list`. Leave the repository default unchanged.
Use only synthetic test accounts and data. In PowerShell at the checkout root,
with the JDK and SDK from [SETUP.md](../../SETUP.md), run

```powershell
firebase apps:android:sha:list 1:202691708342:android:a3c876068a92a59cafad17 --project bikepart-staging-97
firebase apps:sdkconfig ANDROID 1:202691708342:android:a3c876068a92a59cafad17 --project bikepart-staging-97 --out app/src/connectedStaging/google-services.json
if ($LASTEXITCODE) { throw 'Staging config download failed' }
$dir = "$HOME/.android/bikepart-staging"
$env:BIKEPART_STAGING_STORE = "$dir/staging.p12"
$env:BIKEPART_STAGING_PASSWORD = [Net.NetworkCredential]::new('', (Import-Clixml "$dir/password.xml")).Password
try {
    .\gradlew.bat --no-configuration-cache -PconnectedStaging=true :app:assembleStaging
    if ($LASTEXITCODE) { throw 'Connected Staging build failed' }
} finally {
    Remove-Item Env:BIKEPART_STAGING_PASSWORD, Env:BIKEPART_STAGING_STORE
}
```

The password file is encrypted for the Windows user on that machine. Keep the
keystore, password and downloaded config out of Git. Never substitute Release
credentials. Gradle checks the project, package, app ID, API key digest and
signing certificate. A rotated key requires review of the pinned digest.
The connected manifest disables Firebase auto-init. Only Release includes
the Firebase Messaging dependency. AndroidX
Startup validates installed identity before Firebase initialization. Look for
`step=staging_firebase outcome=verified` in Logcat after a cold start.
This proves the guard ran, not that sign-in or sync succeeded.

The initial SDK config has no web OAuth client. Until Google sign-in is
configured in Staging, the sign-in screen explains that it is unavailable.
After provider setup, refresh the SDK config and rebuild. Verify the OAuth
client belongs to the Staging project. Never reuse a Production client.

### Install directly from Windows

After setting up the Staging JSON and signing files above, use
**Install Connected Staging** in Android Studio on the authorized Windows machine,
or run the [same helper](../../tools/install-connected-staging.ps1) from the
checkout root in PowerShell:

```powershell
adb devices
.\tools\install-connected-staging.ps1
```

Before running either route, leave only the intended, authorized test phone or
emulator connected. This runs `:app:installStaging` with
`-PconnectedStaging=true`; it builds and installs the app. Use the
`assembleStaging` command above if you only need an APK. Do not choose
**Install Production** for this workflow.

The helper uses both existing Staging signing variables if already set, or
loads both from the local Windows signing files. It restores the previous
environment when it exits. Do not save the password in the run configuration.
To check task selection without building or installing, run
`.\tools\install-connected-staging.ps1 -DryRun`. The Staging config and signing
setup are still required. A dry run doesn't verify signing, device install,
Google Sign-In, or sync.

### Install an APK manually

On a disposable emulator, confirm the serial with `adb devices`. Only if the
old Staging signature prevents an update, save any needed test data first and
run `adb -s emulator-5554 uninstall com.nadim.bikepart.staging`. This erases
that Staging install. Then install
`app/build/outputs/apk/staging/app-staging.apk`. Never uninstall the base app.
Verify the test certificate with `apksigner verify --print-certs` before sharing.
To check mode switching, leave the offline fixture in place and build each
mode consecutively. Inspect the packaged project after each build with
`aapt dump --values resources app/build/outputs/apk/staging/app-staging.apk |
Select-String 'bikepart-staging-97|demo-bikepart-staging'`. Expect only
`bikepart-staging-97` for connected and `demo-bikepart-staging` for offline.
The connected APK remains debuggable and uses the existing Timber tree.
Drive backup and private photo access, the production updater and production
notifications are disabled. Offline Staging still has no internet permission.

## 2. Verify the backend before any cloud deployment

Confirm separate approvals for region, deployment access and billing before
provisioning the backend. [Cloud Functions requires Blaze](https://firebase.google.com/docs/functions/get-started).
Use the [Firebase emulators](../../tools/firestore/README.md) while waiting.

1. Run `bash tools/ci/test-functions.sh` and the relevant cases in the
   [isolated emulator guide](../../tools/firestore/README.md).
2. For a real staging deployment, confirm the active credentials and
   independently verify the project ID in the Firebase console. Give every
   deploy command the explicit `--project bikepart-staging-97`; never use the repo default.
   Deploy only the [repository's rules, indexes and Functions](../../firebase.json).
3. Follow the [one-time Staging bootstrap](staging-bootstrap.md) under
   separate approval for an empty shop and its designated test admin.
   Approve test staff separately. Keep the migration planner read-only.
   Existing shops follow the [activation checkpoints](live-rollout.md).

## 3. Verify the connected Android build

Install normal and staging APKs side by side on a test device. Sign in with a
staging account. Check that staging test data is not accessible from the normal
build and that the connected staging build rejects a wrong project
configuration. Do not inspect or copy credentials into Git or test evidence.

## 4. Exercise the sample deletion

Follow the [demo steps in issue #136](https://github.com/nadimakhtar97/bikepart/issues/136#issue-body).
Use a zero-stock sample product with no cart lines. Delete only its editable
staging `publicRecords` document in the active generation, then check for an
accepted commit and verify the result in **Stock** and **Archived products**.
Confirm the deleted part stays out of Stock after a restart. Do not delete any
sale, stock, or internal sync document. Log the build, project (without account
secrets), date and actual test outcome. Use a new sample shop for a clean rerun
rather than resetting an unrelated shop.
