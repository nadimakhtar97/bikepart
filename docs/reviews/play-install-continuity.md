# Keep the same shop when moving to Google Play

**Decision and acceptance checks pending.** This is a review note for
[Play release readiness #495](https://github.com/nadimakhtar97/bikepart/issues/495);
it does not choose the distribution channel, change the release contract,
or authorize a Play upload. Source reviewed at develop
`d7f6d4ce62464ac50fbd2f0db025b1cc0271d8cd`, 2 January 2027.

## Why decide before the first real installation?

BikePart stores inventory, drafts, receipts, and a verified primary-phone
identity locally. Android expects a compatible signing identity, the same
package and an appropriate version when installing an update. Play signs
distributed APKs with its app signing key; the upload key only authenticates
the submitted bundle. A GitHub APK and a Play APK are not automatically
compatible just because both came from the same commit.

| If the shop plans to... | Before doing it |
| --- | --- |
| Start real use through Play | Keep Debug and Staging on their separate package IDs and synthetic data; do not create a real sideloaded Production shop just to test distribution. Verify the first Play test installation and a later Play-to-Play upgrade. |
| Pilot a real Production APK outside Play first | Before that pilot or Play signing enrollment, establish that the signing identity of the planned Play-served package can update the installed pilot. Follow the official Play App Signing procedure for the existing signing key rather than assuming a newly generated key is compatible. Rehearse the handoff below before real shop use. |

The current package IDs are in [app/build.gradle.kts](../../app/build.gradle.kts).
A different distribution decision, any signing-key handling or changes to
Firebase registration need separate owner approval. The [Play data safety
review](play-data-safety-preflight.md) and issue #495 still track the legacy
self-updater restriction.

## Handoff test (isolated, synthetic shop only)

- Record exact candidate commits, versions, package and the verified SHA-256
  certificate fingerprints of the installed pilot APK and the APK actually
  served by Play (not merely the uploaded bundle). Confirm the newer
  `versionCode` and compatible signing identity before installation.
- Confirm the appropriate Play app-signing certificate SHA-1 is registered
  for Google Sign-In in the intended Firebase Android app. Verify sign-in
  using the actual Play-installed build, not just a locally signed bundle.
- On an authorized disposable device with equivalent signing and package
  identity, seed a product, known stock, saved draft and confirmed sale.
  Include an activated primary and a synthetic pending receipt if the
  approved isolated backend supports that setup.
- Use the intended update channel to install the newer package in place.
  Do not uninstall, clear app data, or restore a portable backup to get around
  an incompatibility. Stop if Android rejects the update.
- Verify the same stock, draft, receipt and local identity remain, with no
  new primary activation or duplicate stock deduction. Reconnect and verify
  the pending receipt reconciles once; confirm the authorized account still
  signs in. If the Play-serving environment cannot safely exercise the
  primary scenario, retain that acceptance gate as unverified.

Record PASS/FAIL, artifact identifiers and test environment, not customer
records or private keys. A fresh install and a local same-key APK update
alone do not prove an actual sideload-to-Play handoff.

## One more gate: protect Room when real use starts

The existing [Room freeze procedure](../releases.md) and
[CI validator](../../tools/ci/check_room_schema.py) identify the first
Production release using a published GitHub release ID and required assets.
A Play-only publication would not necessarily produce that record. Before
the first real Play distribution, separately review how to recognize and
freeze its exact first shipped schema, including a real pilot if one precedes
public availability. No real-data distribution while the policy could allow
that installed schema to be overwritten as pre-release. Do not fabricate a
GitHub release ID, bypass the guard, or reset Room. This review intentionally
does not change [the current policy](../../app/schemas/room-policy.json).
Any future adaptation requires an approved contract and regression tests.

## Reference and verification

- [Android app signing guide](https://developer.android.com/studio/publish/app-signing):
  explains the app-signing and upload keys, their certificates, and using
  the existing signing key across distribution channels.
- [Firebase Android troubleshooting](https://firebase.google.com/docs/android/troubleshooting-faq):
  explains the Play-distributed SHA-1 requirement for Google sign-in.
- [Primary checkout recovery](../sync/primary-checkout.md):
  local activation and pending receipts cannot be replaced by reinstalling
  the app; use the reviewed recovery path if the old installation is lost.

Checked the release guide, package IDs, Room lifecycle guard and primary
recovery source guidance. Documentation links and diff checked. No signed
artifact, Play Console, Firebase, physical device, key, policy or runtime was
changed or tested; the handoff above remains to be demonstrated.
