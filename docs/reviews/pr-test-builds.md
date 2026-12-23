# Download a PR test build from your phone

## What changed

The normal PR checks already build a synthetic Debug APK, but did not retain it.
For an open same-repository PR targeting `develop`, the checked APK and its
build metadata are now uploaded in a GitHub Actions artifact for seven days.
Fork PRs and PRs targeting main do not publish this artifact. No new workflow
credentials, release publication, production signing, Firebase configuration,
deployments or Android permissions are involved.

The Debug-only section in More > Developer Option > PR Test Builds accepts a PR
number and looks up the current PR head and base, matching PR checks and artifact.
It offers **Open APK download in GitHub** only for a completed successful run
with a matching unexpired artifact from that run attempt. If no matching result
is visible, the PR checks link is available as a manual fallback. It is not
safe to assume a stale green run is the current PR build.

The existing stable Application updates flow is unchanged. Neither type of
Staging nor Release contains the PR discovery client or the screen.

## Test directly on your phone using an existing GitHub login

1. Open a PR's checks, for example
   [PR #251](https://github.com/nadimakhtar97/bikepart/pull/251/checks).
2. Open the matching **Pull request checks** Actions run and ensure all checks
   passed for the head and base you intend to test. Find the artifact named
   `bikepart-pr-<number>-<head SHA>-<run attempt>`.
3. Tap the artifact in the signed-in browser. GitHub requires a signed-in
   user with repository access for this download. Extract the ZIP on the phone.
4. Read `pr-build.json`. Confirm the PR number, head SHA, base SHA, tested merge
   SHA, run ID/attempt, package `com.nadim.bikepart.debug`, APK filename,
   size and SHA-256. The merge SHA is the actual checked-out code built by CI
   (which includes the base branch).
5. Only on a dedicated test phone/emulator, install `app-debug.apk` through
   Android's standard package installer. Review Android's confirmation.
   Do not replace the normal shop application.

If a trusted Debug build containing this section is already installed, start from
**More > Developer Option > PR Test Builds** instead. The browser is deliberately
used for authentication; no GitHub token is asked for, embedded or transmitted
by BikePart. Public metadata requests use only the repository's GitHub API and
do not follow redirects. The installer is not launched automatically.

[GitHub artifact download documentation](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/download-workflow-artifacts)

## Important limit: not yet an install-over-existing-app updater

CI uses the normal temporary Debug signing key. Android rejects an update signed
with a different key; switching PRs may also conflict with the version code or
database compatibility. This PR **does not promise a seamless reinstall or
in-app installation**. If Android refuses the APK, stop. Preserve test data
and consult the owner before replacing any existing installation; never
uninstall the actual shop app. An artifact's checksum is not a signing identity.

The next phase needs explicit setup and approval for a persistent **test-only**
signing certificate, first installation using that certificate, monotonic
Debug-only build versions (including re-builds when switching to an older PR),
and an authenticated distribution/download channel. Never give signing keys or a
GitHub access token to arbitrary PR code, never use a privileged PR-triggered
workflow to run untrusted code, and never commit them or package them in the APK.
Use a trusted signing job after successful checks with an approval boundary. Provision the dedicated PKCS12 outside the repository with alias `bikepart-pr-debug`; configure a protected GitHub environment named `bikepart-pr-test` with environment secrets `BIKEPART_PR_KEYSTORE_BASE64` and `BIKEPART_PR_KEYSTORE_PASSWORD` (same store/key password for PKCS12). Pin the public signing certificate SHA-256 separately. This PR intentionally neither provisions these secrets nor uses them in PR checks. The next workflow must be dispatched only from a trusted develop/default ref and must never execute downloaded PR code in the signing job. An approved signed artifact can then be served via a distinct test-only distribution channel; do not put it in stable release discovery.
Before showing Install in the Debug app, verify artifact size/hash, actual APK
identity and version, exact signer set against the installed Debug app, and
minimum Android API; then ask the system installer for confirmation. Keep
test artifacts and stable production update discovery completely separate.

[Android app signing and updates](https://developer.android.com/studio/publish/app-signing)
· [GitHub secure use](https://docs.github.com/en/actions/reference/security/secure-use)

## Verification

- The metadata contract's Python fixtures cover same-repository and target
  eligibility, tested merge SHA vs PR head, APK identity, exact checksum and
  signer format.
- Debug discovery JVM fixtures cover successful/current/expired, fork, failed
  and stale-base cases. The Debug UI test covers the manual PR entry.
- PR checks run Android JVM tests, lint, Debug and test APK assembly, and
  Firebase Functions unit tests. A successful APK assembly is not device
  testing. Device install/signature and UI tests must still be run on a
  dedicated test device. The optional install-over-existing-app signing flow
  described above is not implemented or configured.
