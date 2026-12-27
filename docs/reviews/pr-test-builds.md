# Download a PR test build from your phone

## What changed

The normal PR checks already build a synthetic Debug APK, but did not retain it.
For an open same-repository PR targeting `develop`, the checked APK and its
build metadata are now uploaded in a GitHub Actions artifact for seven days.
Fork PRs and PRs targeting main do not publish this artifact. No new workflow
credentials, release publication, production signing, Firebase configuration,
deployments or Android permissions are involved.

In Debug, open either demo workspace and select More > PR Test Builds without
signing in to BikePart. The account-gated app retains More > Developer Option >
PR Test Builds. Both entry points use the same component. It accepts a PR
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
**More > PR Test Builds** in the demo instead. The browser is deliberately
used for authentication; no GitHub token is asked for, embedded or transmitted
by BikePart. Public metadata requests use only the repository's GitHub API and
do not follow redirects. The installer is not launched automatically.

[GitHub artifact download documentation](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/download-workflow-artifacts)

## Dedicated signed channel (setup required; disabled by default)

The checked artifact uses temporary CI signing. The Debug-only screen can also
offer **Download signed test build** and **Install test build** after an approved
signed prerelease exists for the current successful PR check run. It compares its
metadata against the current PR/head/base/run, its checksum/size, and the
installed signing certificate, package, version and minimum API. The APK is
then separately verified by the existing downloader and Android installer flow;
the current PR is checked again before handoff. No download can install itself.

Provision the dedicated PKCS12 outside the repository with alias
`bikepart-pr-debug`. Configure the protected GitHub environment
`bikepart-pr-test`, require manual reviewers, and restrict deployments to trusted
`develop`. Add environment secrets `BIKEPART_PR_KEYSTORE_BASE64` and
`BIKEPART_PR_KEYSTORE_PASSWORD` (same store/key password for PKCS12), and
environment variable `BIKEPART_PR_CERT_SHA256` with the public lowercase
certificate fingerprint. Never commit or share the private key or password.

GitHub only permits manual dispatch when the workflow file exists on the default
branch (verified repository default: `main`). First promote this reviewed
workflow through the normal approved path to both main and protected develop.
This PR targets develop only; it does not change main. After both branches
contain the reviewed definition and setup is approved, dispatch
**Approve signed PR test APK** on develop with the PR number and successful
current run ID. The workflow validates PR provenance and the APK independently,
then signs in the protected job without executing PR code. The default
`publish=false` retains only the signed Actions artifact; use explicit
`publish=true` only when approved to publish a public, non-latest prerelease.
The stable updater rejects prereleases and the test tag uses a different channel.
The workflow has not been dispatched and no key/configuration is provisioned here.

The first install must be the manually downloaded APK signed with the dedicated
test certificate. Existing temporary-signed installs are not upgradable to the
dedicated key; preserve any needed test data and ask before replacing existing
installation. Never uninstall a normal shop app. PR Debug version names contain PR number and first twelve characters of the actual tested merge SHA, not the raw head. Staging and Release retain their ordinary versions. Debug CI version sequence is
`run_number * 100 + run_attempt`; an older PR needs a new check run with a newer
sequence (not a rerun of an old check) before switching. Add the repository label
`pr-test-rebuild` to the desired open PR; remove it first if already present.
That label activity starts fresh ordinary PR checks without changing its code or
head SHA. The repository label must be created by the owner if not available.
Other label activity does not build or cancel current checks. The version is
explicitly bounded to Android’s maximum 2,100,000,000. A rerun of an earlier
workflow number does not create a newer sequence after a later PR was installed. Android will reject a
downgrade or different signer, and the app does not work around this check.
The same test package is used across PRs, so use synthetic disposable data and
consider schema compatibility before switching. Do not treat an APK checksum
as a signing identity.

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
  dedicated test device. The approved signing workflow and in-app signed path are not live until separately configured and approved; signed installation and protected workflow execution are not yet device/workflow verified.
