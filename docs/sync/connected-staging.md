# Connected Staging

The Android app `com.nadim.bikepart.staging` is registered in
`bikepart-staging-97` for [#223](https://github.com/nadimakhtar97/bikepart/issues/223).
Its dedicated test certificate SHA-1 is
`1C:1D:5E:47:82:4A:84:2B:82:F3:55:B0:AD:E9:4E:EC:89:39:21:74`.
The [offline baseline](../../SETUP.md#offline-staging-apk) remains the default.
All Staging modes use the same package and APK output path. Copy the APK before
switching modes. The dedicated test key differs from the offline debug key.

## Choose the Staging build for the check

These modes are not interchangeable. Pick the smallest mode that supports the
test you are about to run.

| Test | Required Gradle properties (all omitted properties are false) | Install route |
| --- | --- | --- |
| Offline UI or sample shop checks | None | [Offline Staging](../../SETUP.md#offline-staging-apk); no Internet permission |
| Real Staging sign-in and ordinary sync | `connectedStaging=true` | **Install Connected Staging** |
| Strict primary checkout and stock authority | `connectedStaging=true`, `primaryCheckoutStaging=true` | **Install Primary Connected Staging** |
| Approval Hub, IAM and opt-in notification client | `connectedStaging=true`, `primaryCheckoutStaging=true`, `approvalHubStaging=true` | [Explicit Approval Hub + IAM opt-in](#explicit-approval-hub--iam-opt-in); neither existing shortcut supplies the third property |

The connected modes use the same Staging package, Firebase project and dedicated
test certificate. They update the same installed app instead of installing three
side-by-side copies. Offline Staging shares the package name but uses the offline
debug key; it cannot update a differently signed installation. Preserve and
label the exact APK before switching modes. Do not uninstall or clear the
Production app to solve an installation issue. An installed APK is not evidence
that checkout, approval or notification delivery has passed physical acceptance.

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
    .\gradlew.bat --no-configuration-cache -PconnectedStaging=true -PprimaryCheckoutStaging=true :app:assembleStaging
    if ($LASTEXITCODE) { throw 'Connected Staging build failed' }
} finally {
    Remove-Item Env:BIKEPART_STAGING_PASSWORD, Env:BIKEPART_STAGING_STORE
}
```

The password file is encrypted for the Windows user on that machine. Keep the
keystore, password and downloaded config out of Git. Never substitute Release
credentials. Gradle checks the project, package, app ID, API key digest and
signing certificate. A rotated key requires review of the pinned digest.
The connected manifest disables Firebase auto-init. Ordinary Connected Staging
and Primary Connected Staging do not package Firebase Messaging. The explicitly
opted-in Approval Hub + IAM Staging mode does; automatic FCM token initialization
remains disabled, and hosted notification delivery is a separate gate. Release's
existing legacy messaging behavior is unchanged. AndroidX Startup validates
installed identity before Firebase initialization. Look for
`step=staging_firebase outcome=verified` in Logcat after a cold start.
This proves the guard ran, not that sign-in or sync succeeded.

The initial SDK config has no web OAuth client. Until Google sign-in is
configured in Staging, the sign-in screen explains that it is unavailable.
After provider setup, refresh the SDK config and rebuild. Verify the OAuth
client belongs to the Staging project. Never reuse a Production client.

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
Drive backup, restore, automatic Drive backup, the production updater and
production notifications are disabled. The opt-in Approval notification client
is a separate Staging-only capability, not Production notification access.
Connected Staging alone can authorize the existing
private product-photo Drive access as described below. The separate managed-photo service is a different
opt-in; see [its rollout guide](managed-photos/staging-runtime.md). Offline Staging
still has no internet permission.

### Windows shortcuts

With authorized Staging signing and config prepared, attach only the intended test device and use **Install Connected Staging** in Android Studio, or in PowerShell:

```powershell
adb devices
.\tools\install-connected-staging.ps1
```

This helper runs `:app:installStaging -PconnectedStaging=true`, preserving the existing signing environment. It does **not** enable primary checkout.

For an explicitly approved strict checkout install, select **Install Primary Connected Staging** in Android Studio, or run:

```powershell
adb devices
.\tools\install-primary-connected-staging.ps1
```

The second helper adds `-PprimaryCheckoutStaging=true` and uses the same signing setup. Neither helper passes `-PapprovalHubStaging=true`; use the [explicit Approval Hub + IAM build](#explicit-approval-hub--iam-opt-in) for that test. Both helpers accept `-DryRun` to preview the Gradle task, not signing or sync. Neither helper deploys a backend, resets data or designates a primary phone. Never choose Install Production for this test.

The installer arguments can be checked without a phone, Firebase, signing key or real Gradle build:

```powershell
powershell.exe -NoProfile -NonInteractive -File tools/ci/test-staging-installers.ps1
```

## 2. Verify the backend before any cloud deployment

Confirm separate approvals for region, deployment access and billing before
provisioning the backend. [Cloud Functions requires Blaze](https://firebase.google.com/docs/functions/get-started).
Use the [Firebase emulators](../../tools/firestore/README.md) while waiting.

1. Run `bash tools/ci/test-functions.sh` and the relevant cases in the
   [isolated emulator guide](../../tools/firestore/README.md).
2. For a real staging deployment, confirm the active credentials and
   independently verify the project ID in the Firebase console. Give every
   deploy command the explicit `--project bikepart-staging-97`; never use the repo default.
   Review the [repository rules, indexes and normal Functions](../../firebase.json) and separately prepared [primary checkout package](live-rollout.md). No deployment until the chosen exact source and both codebases are explicitly approved.
3. Follow the [one-time Staging bootstrap](staging-bootstrap.md) under
   separate approval for an empty shop and its designated test admin.
   Approve test staff separately. The old migration planner is retired; incompatible nonempty shops fail closed. No hosted reset is implicit.

The fixed shop document is `shops/bikepart-shop` in `bikepart-staging-97`; do not change document IDs or create another shop for a workaround. The supported bootstrap uses fresh Staging-only dataset/generation identity.

## 3. Verify the connected Android build

Install normal and staging APKs side by side on a test device. Sign in with a
staging account. Check that staging test data is not accessible from the normal
build and that the connected staging build rejects a wrong project
configuration. Do not inspect or copy credentials into Git or test evidence.

If Google sign-in succeeds but **Shop setup isn't ready** or **Couldn't load shop data** persists, follow the [setup troubleshooting checklist](fresh-phone-setup.md#connected-staging-if-retry-setup-keeps-failing) before changing the server or clearing app data.

Before checkout acceptance, follow the separate [primary checkout drills](primary-connected-staging-drills.md). Source configuration is gated and not deployed by this guide.

### Record two-phone and idle usage evidence

Follow the [strict primary checkout drills](primary-connected-staging-drills.md) rather than legacy allocation checks. Record the APK/Functions/rules commit, device identities without account secrets, one confirmed receipt and one stock deduction in the reconnect case.
After a separately approved deployment, check whether the normal [reconciliation schedule](../../functions/src/index.mjs) is deployed (every five minutes in source). Measure [Firestore reads over a known idle interval](https://firebase.google.com/docs/firestore/monitor-usage) on Staging with both phones closed; record retained synthetic requests and timestamps. Set a project-scoped budget alert before billing-enabled tests; alerts do not cap spending. CI or sign-in is not proof of this measurement.

## 4. Verify private product photos on both connected staging phones

This checklist describes the existing direct, Admin-owned Drive photo path, not
the newer managed-photo service. The managed-photo opt-in needs its own reviewed
Staging backend, account consent and activation; use the
[managed-photo runbook](managed-photos/staging-runtime.md) for that test. Passing
this checklist does not establish managed-photo acceptance.

**Implementation boundary:** the existing Admin-only private photo protocol is enabled
in Connected Staging. The standard staging identity check still validates installed
package, dedicated test signature, project and Firebase app before clients start.
The private transport additionally requires that staging identity and a verified
active dataset, and rejects backup/restore/list/delete operations. It requests
only the existing [`drive.file` scope](https://developers.google.com/workspace/drive/api/guides/api-specific-auth).
Before reserving a folder ID or reading photos, it checks the token's own Google
account via [Drive about.get](https://developers.google.com/workspace/drive/api/reference/rest/v3/about/get)
against the signed-in Admin email; no additional OAuth scope is requested.

Drive settings remain the immutable owner UID and folder ID for the dataset in
the staging Firestore project. New folders are named **BikePart Staging - Private
product photos** with an [app-private metadata marker](https://developers.google.com/workspace/drive/api/guides/properties)
bound to staging dataset and Admin UID. Existing IDs without that exact marker
and name, foreign datasets/accounts, shared folders, and files outside that
folder all fail closed. No name search, Production folder reuse, folder
relabeling, sharing, or Firestore rule/schema changes are part of this feature.
A stale staging setting that points to an unmarked folder requires a reviewed
migration; do not manually delete or replace the setting to troubleshoot.

### Cloud prerequisites (separate approval before changing any hosted settings)

In the Google Cloud project linked to **bikepart-staging-97 only**, verify:
1. Google Drive API is enabled.
2. OAuth consent is configured for the staging app, the existing
   `https://www.googleapis.com/auth/drive.file` scope is declared, and the
   designated test Admin is allowed if the consent screen is in testing mode.
3. A separate Android OAuth client uses `com.nadim.bikepart.staging` and the
   dedicated connected-staging SHA-1 above; the web client used for Firebase
   sign-in also belongs to this staging project. Refresh the staging SDK config
   if needed, never the Production one. Do not widen Drive scope.

### Two-phone acceptance (not performed by this PR)

Install the same signed Connected Staging build on two authorized test phones
with the same dataset and designated Admin Google account. If the receiving phone
is a fresh installation and the existing shop already contains photo records,
setup first verifies the private blobs in its isolated staged shop. If consent is
missing, choose **Allow photo access** on the setup screen for that same verified
Admin; returning from the Google consent screen retries setup, and cancellation
or failure leaves checkout locked. The original private history and revision
checks are still required. No partial shop is activated. On an already-set-up
phone, open **More → Google Account** and approve private photo access when
prompted; the receiver must also authorize even when it has no queued edits.
Check Sync status
after consent. Create a synthetic product with a photo on phone A; confirm the
photo appears on phone B without manually transferring it. Replace and remove
it, restart both phones, verify ordered multi-photo manifests and reconnection.
A Staff/non-owning Admin must not access the private image. The folder must remain
owner-only in My Drive and distinct from any normal app folder. Confirm Drive
backup/restore controls remain unavailable in both Staging modes and that
Offline Staging still has no network access.

Setup replays all historical private photo versions, so referenced historical
blobs must remain available and hash-verifiable; missing or corrupt blobs stop
setup rather than silently advancing the checkpoint.
Local tests use synthetic Auth/Firestore and intercepted or in-memory Drive
transport; they cannot prove real OAuth grants, cloud Drive permissions, or
the signed Connected Staging package on physical phones.

## 5. Verify product deletion and restore through the primary phone

This checklist supersedes the old console-delete demo in
[issue #136](https://github.com/nadimakhtar97/bikepart/issues/136). Do not delete a
`publicRecords` document to remove a product. The current
[product lifecycle contract](product-lifecycle.md) requires a signed primary
transaction. Firebase's [client rules and server IAM distinction](https://firebase.google.com/docs/firestore/security/rules-structure)
means a privileged console change is not evidence that the normal app path is safe.
Consult [allowed console metadata editing](console-editing.md) for the boundary.

After the separately approved strict checkout Staging deployment, use two
synthetic test phones with the same active dataset, an activated primary and an
Admin authorized to delete and restore a product:

1. Create a sample product with zero stock and no unfinished cart lines through
   the app. Verify it appears in **Stock** on both phones.
2. On the secondary Admin phone, open Product Details and choose **Delete product**
   from its overflow menu. Confirm the warning. Keep the secondary online and the primary connected so
   it can automatically process the request. If the primary is unavailable, an
   admitted request must remain pending rather than claim a confirmed deletion.
3. After confirmation, check that the product is hidden from Stock on both phones
   and appears in **More → Inactive products** as **Deleted product**. Restart both phones and
   confirm the same state. There must be no stock deduction or fabricated receipt.
4. From the Admin phone, open the deleted product and choose **Restore product**.
   Verify the primary confirms that request and both phones show the same restored
   product, original SKU and zero quantity.
5. Record the build, backend/rules commit, test devices, date and result. If a
   request is pending or rejected, use **Sync status** and the
   [primary checkout drills](primary-connected-staging-drills.md) to investigate.
   Never edit accepted records, force a cursor, or create a new shop as a workaround.

The physical two-phone result is still pending; this guide does not authorize any
hosted change, reset or credential use.


### Explicit Approval Hub + IAM opt-in

Use a separately approved, signed Connected Staging build on the exact reviewed source:

```sh
./gradlew -PconnectedStaging=true -PprimaryCheckoutStaging=true -PapprovalHubStaging=true :app:assembleStaging
```

On Windows use `gradlew.bat` with the same three properties and optionally `:app:installStaging` after reviewing the exact APK and device. Keep the existing registered Staging signing configuration and its own `google-services.json`; the existing signing and application/resource identity validation still applies. Do not pass or copy signing credentials in chat or logs. Ordinary Connected Staging and Primary Connected Staging remain unchanged without the third opt-in. Offline Staging, ordinary Debug, Release and Production cannot use the hosted Approval/IAM transports.

Before installation, verify hosted Staging activation, exact final deny Rules, fixed `asia-south2` callable set, existing active member positive grant revisions (audited source-only initialization if needed, separately reviewed), and physical rollout approval. The app sends its current Firebase Auth bearer token only to the fixed `bikepart-staging-97` Approval/IAM endpoints; server verifies identity, current role/scope and receipt. No client grant revisionless fallback and no direct grant writer. Pending applicant status remains a fixed server-scoped exception; membership is verified separately. App Check is **not enforced** by this change: real signed Staging provider/attestation validation is a separate test before enforcement.

Only this opted-in Staging variant packages the existing Approval messaging service/SDK, allows an Android notification permission prompt for verified active members, and disables automatic token initialization. A current verified workspace with notification permission may request a token and register it through the signed Approval binding API; no legacy client Firestore token write occurs in Staging. Permission denial or unavailable FCM leaves the authoritative in-app inbox usable; pending applicants can use in-app status without a verified workspace. Existing Release legacy alerts are unchanged, and Release Approval/IAM stay disabled. Real FCM delivery, sign-out/account switch, retry and physical two-phone acceptance remain separate checks; do not enable hosted notification delivery just because a local compile passed.
