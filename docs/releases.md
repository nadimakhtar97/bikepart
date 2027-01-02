# App releases

The `App release` GitHub Actions workflow runs the configured unit tests and lints
the release variant, then builds a signed APK and Android App Bundle using Java 25
and Android SDK 37.1 (Build Tools 37.0.0).
Pushing a version tag publishes both files, SHA-256 checksums and APK-derived update metadata to GitHub Releases.
Running the workflow manually builds downloadable artifacts without publishing.
This workflow does not upload to Google Play or run device instrumentation tests.

## One-time signing and Firebase setup

In repository Settings → Secrets and variables → Actions, add these repository secrets:

| Secret | Value |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | Base64 encoding of the release keystore file |
| `ANDROID_KEYSTORE_PASSWORD` | Keystore password |
| `ANDROID_KEY_ALIAS` | Signing key alias |
| `ANDROID_KEY_PASSWORD` | Signing key password |
| `FIREBASE_RELEASE_CONFIG` | Raw JSON from Production `bikepart-e0528` Firebase Android app’s `google-services.json` for `com.nadim.bikepart`; not Base64 |

The release job writes the Firebase configuration only to the release source set.
Gradle verifies the declared Production project, package, consistent Android app
and Google sign-in client; it refuses module-root fallback. This is a local
identity check, not proof of a live registration or valid credentials.
Its debug tests use the synthetic CI fixture, not the release Firebase project.
Verify the setup first with a manual, artifact-only workflow run. Do not include
configuration contents in logs or review evidence.

Use the existing app signing key if the app has already been distributed so updates
can be installed over it. Keep a secure backup of the keystore and passwords.
For a new app, create a key locally with the JDK `keytool`:

```powershell
keytool -genkeypair -v -keystore release.jks -alias bikepart -keyalg RSA -keysize 3072 -validity 10000
```

Copy the Base64 value to the GitHub secret without printing it in logs:

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes((Resolve-Path release.jks))) | Set-Clipboard
```

Keystores and local environment files are ignored by Git. The workflow restores
the key into runner temporary storage and removes it even when the build fails.
Gradle configuration caching is disabled for release builds to avoid caching
signing credentials. Missing secrets stop the workflow before building.

## Check the exact candidate before tagging

First resolve the [Production capability and abuse-protection gates](reviews/production-capability-gates.md).
In particular, a signed APK is not proof of primary checkout, managed photo,
portable backup or attestation readiness. Record the owner decision on the
first-release capabilities and corresponding physical/hosted evidence.
If distributing through Google Play, also resolve the
[data safety and account-deletion preflight](reviews/play-data-safety-preflight.md)
and [Play installation and signing continuity](reviews/play-install-continuity.md).
The GitHub release procedure below is not a Play rollout or an approval to use
the GitHub updater in a Play-distributed build.

A green pull request only tells you about the commit that it tested. A fix merged
into `develop` after the update to `main` is not automatically in the release.

1. Fetch the current branches and look for changes that have not reached `main`:

   ```sh
   git fetch origin main develop
   git log --oneline origin/main..origin/develop
   ```

2. For each must-have fix, open its merged pull request and copy its commit SHA.
   Replace `FIX_SHA` below with that SHA:

   ```sh
   git merge-base --is-ancestor FIX_SHA origin/main
   ```

   Exit code 0 means the commit is in the history of `main`. If it was
   squash-merged or cherry-picked, the SHA may have changed. Check the actual
   file change on `main` instead of relying on the old SHA. A reverted fix
   also needs a source check. If a required fix is missing, update `main`
   through a pull request and run the checks on the new candidate.
3. Run **Actions → App release → Run workflow** on `main`, without pushing a
   tag. Record the run's commit SHA, download its signed artifact, and use that
   build for the [sample-shop pilot checks](reviews/single-phone-pilot-check.md).
   If `main` moves, confirm or retest the exact commit you intend to tag.

A manual run creates artifacts but does not publish a GitHub release.
The [Git ancestry check](https://git-scm.com/docs/git-merge-base) and the
[workflow definition](../.github/workflows/release.yml) explain the two checks.

## Publish a version

**Primary checkout is a release gate.** The current Release variant deliberately
keeps the new runtime off while the matching hosted backend and physical
acceptance remain unverified. The tagged release workflow rejects a generated
Release build with the primary runtime disabled or the wrong variant identity
before publication. A manual artifact-only build is still a rehearsal, not
an approved release candidate. Follow the
[production-readiness audit](reviews/production-readiness.md) and
[physical Staging drills](sync/primary-connected-staging-drills.md) first.

**IAM and Approval Hub are a separate release gate.** Source merge and local synthetic tests do not enable either hosted runtime. Follow the [IAM Rules-first cutover, revision preparation and rollout guide](reviews/iam-final-cutover.md), then the physical two-phone Staging acceptance drills before an approved production release. Do not reopen legacy direct membership writes to bypass a disabled or unverified callable.

1. Increase `versionCode` and set `versionName` in `app/build.gradle.kts`.
   Every distributed update must use a larger version code.
2. Commit and push the version change to `main`.
3. Complete the [candidate checks](#check-the-exact-candidate-before-tagging),
   then tag the tested commit using the app version and push the tag:

```powershell
git tag v1.0 TESTED_COMMIT_SHA
git push origin v1.0
```

Replace `TESTED_COMMIT_SHA` with the SHA from the signed rehearsal run.
For later releases, replace `v1.0` with the new version. The tag labels the release;
the APK's version comes from the Gradle configuration and is not changed by the tag.
Successful tag builds publish `bikepart.apk`, `bikepart.aab`, `SHA256SUMS.txt` and `update.json`.
An existing release is never overwritten. Use a new version tag for changed binaries.

To verify signing before publishing, open Actions → App release → Run workflow,
select `main`, and download the `bikepart-release` artifact after the run succeeds.


## Freeze Room v1 after the first Production release

Until the **first real public Production release** of the signed app originating
from main, keep app/schemas/room-policy.json at mode pre-release, Room version 1,
one KSP export, and no migrations. Test phones deliberately clear app data or
reinstall whenever that schema changes. Debug PR prereleases, unpublished drafts,
manual signed artifacts, and a tag without published Production assets do **not**
count. No automatic database wipe, backup version change or wire protocol change
is part of this policy.

Immediately after the first verified successful publication (before another
schema change or release), open a dedicated reviewed PR to freeze the baseline;
do not let an agent flip the policy based solely on a tag or on locally produced
artifacts. Verify in GitHub that the release is published, not draft/prerelease,
and carries bikepart.apk, bikepart.aab, SHA256SUMS.txt and update.json. Check the
successful tag build's exact commit SHA, APK signature and hashes, and confirm
that commit belongs to main. Record that immutable commit and GitHub numeric
release ID (not the tag alone). The GitHub REST release record is available with:

    gh api repos/OWNER/bikepart/releases/tags/TAG --jq '{id, tag_name, draft, prerelease, published_at, assets: [.assets[].name]}'

Compute the SHA-256 of the exact committed schema 1 JSON using Git's blob bytes,
not a newly regenerated or edited export. For example on a shell with Python 3:

    python3 -c "import hashlib,subprocess; print(hashlib.sha256(subprocess.check_output(['git','show','TESTED_COMMIT_SHA:app/schemas/com.nadim.bikepart.shop.ShopDatabase/1.json'])).hexdigest())"

Replace placeholders with the verified release values. Start the freeze PR from
the exact released v1 layout; if pre-release development has diverged, resolve
that explicitly before freezing. The only policy transition is:

    {
      "mode": "released",
      "firstRelease": {
        "tag": "VERIFIED_TAG",
        "commit": "VERIFIED_40_HEX_COMMIT",
        "githubReleaseId": 123,
        "schemaSha256": "VERIFIED_64_HEX_SHA256"
      }
    }

Require owner review of that change, merge into develop and promote to main
through the usual reviewed process. The validator checks the first published
Production release record, its tag's commit, main ancestry and the exact schema
blob during this transition. Afterwards it relies on the committed immutable
record and frozen exports, not transient tag existence. CI queries published
Production release metadata while pre-release so the freeze cannot be skipped
accidentally. If release metadata cannot be verified, fail closed. Keep Android
debug checks required and review modifications to the policy, validator, CI or
release workflow as safety-sensitive.

Once released, neither reset Room to 1 nor edit an already published schema
export. Increase the Room version when its schema changes, export the new JSON,
register explicit adjacent migrations, and test upgrades from supported
installed databases. Room's version remains independent from backup and
Firestore wire versions.

## Update discovery contract

`tools/release/metadata.py` reads the actual built APK with Android `aapt dump
badging`, hashes its bytes and writes the version 1 `update.json` contract:

| Field | Source |
| --- | --- |
| `formatVersion` | `1` |
| `packageId` | APK package name (`com.nadim.bikepart`) |
| `versionCode`, `versionName` | APK manifest values; tags do not order Android updates |
| `minSdk` | APK minimum Android API |
| `apkAssetName` | `bikepart.apk` |
| `sizeBytes` | Exact APK file size |
| `sha256` | Lowercase SHA-256 of the APK bytes |

The existing keystore/signing configuration remains unchanged. Preparation verifies
the APK signature with `apksigner`, generates metadata, tests that contract against
the APK and retains the existing APK/App Bundle checksums. A checksum detects byte
changes; it does not establish signing identity. Continue verifying the signing
certificate against the version already distributed to staff before rollout.

Publication creates a **draft** release and uploads all four files. The publisher
then downloads the staged assets, compares every byte by SHA-256 and validates the
metadata/checksum contract again before clearing the draft flag. Failed preparation
creates no release; failed upload/validation leaves an undiscoverable draft. A rerun
never replaces assets in an existing draft or published release. Investigate a
failed draft and use a new version tag for a new publication attempt. Manual builds
remain artifact-only.

More > Application updates shows the installed version and a manual check. The
app anonymously pages public stable releases from `nadimakhtar97/bikepart`, skips
drafts/prereleases and incomplete or inconsistent assets, and selects the highest
compatible Android version code above the installed version. All four named assets
must be uploaded in the same release path; metadata must agree with APK size,
checksums and any GitHub-provided asset digest. Release notes become a short
plain-text summary. GitHub's latest label and version tag text do not decide
eligibility.

After the check offers a release, Download update starts a foreground-only APK
transfer over the available Wi-Fi or mobile connection. The UI shows download
size before transfer, determinate progress, Cancel, and a specific retryable
failure. Duplicate taps coalesce, in-app navigation and rotation retain the
transfer, and true process backgrounding cancels it. Downloads are written to
private temporary storage and promoted only after exact size, SHA-256, package
ID, minimum API, actual APK version code, metadata agreement and signing
compatibility all pass. Completed APKs and their identity live in
`filesDir/app-updates`, are revalidated when the app reopens, and are explicitly
excluded from cloud backup and device transfer. A completed download never installs automatically. Staff can choose Install now or Install later in More > Application updates. Installing may close or restart the app. On first use, Android may ask the user to allow Bikepart as an installation source; return to the app and tap Install now again. Android then asks for confirmation. Denial or cancellation leaves the existing app and retained download available for retry. If the download is missing or invalid, download it again. Do not uninstall the existing app to work around a signing mismatch.

Network responses are limited to 1 MiB for discovery, connect/read timeouts to
10 seconds and a check to 30 seconds, with a separate 256 MiB cap for APK
bodies. Discovery stops safely rather than guessing if more than 20 pages are
required. Concurrent checks coalesce. Leaving the foreground cancels the manual
check and any active download; automatic checks happen at most once per local day on launch or foreground return. Reminders wait for idle Home and can be postponed until the next day; there are no background transfers or system notifications. Failures appear only in update controls and never modify
stock, sales, saved carts, shop schema or shop backups.

Local contract checks (substitute your APK and build-tools paths):

```powershell
python tools/release/test_metadata.py app/build/outputs/apk/release/app-release.apk C:/Android/Sdk/build-tools/36.0.0/aapt.exe
python tools/release/test_publish.py
```

Instrumentation `UpdateDiscoveryTest` uses the production HTTP implementation with
a loopback server for pagination, network failures, timeouts and rate limits.
`UpdateWorkflowTest` exercises Settings with real Room storage, verifies unchanged
shop snapshots, foreground cancellation, and captures light/dark screens at normal
and 200% font scale. Only debug builds allow cleartext loopback traffic for these
tests; release networking remains HTTPS.

## Bootstrap and signing continuity

For the first installation, obtain the verified release APK from the official GitHub release and use Android's installer. For every later update, compare the signing certificate of the new APK with the APK already distributed before rollout (for example, run `apksigner verify --print-certs` on both APKs). Stop rollout if they differ; restoring the original signing key is required. Never ask staff to uninstall, because doing so can remove shop data. Check the downloaded APK's SHA-256 against `SHA256SUMS.txt` and confirm its package, version code, size and hash agree with `update.json`.

Before rollout, exercise a real upgrade on an isolated device using two APKs signed by the same key and increasing version codes. Seed products and stock, a completed sale and a saved cart in the older app; use Android's permission and installer screens to install the newer APK, reopen it, and verify the records and any applicable migration. Record device, versions, signing certificate and results. A simulated installer does not establish upgrade compatibility.
