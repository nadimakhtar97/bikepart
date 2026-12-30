# Install the correct Connected Staging checkout build

The regular Android Studio Connected Staging shortcut did not turn on the
strict primary checkout runtime. A newly set up phone could reach the shop
setup gate but couldn't use the primary setup downloader, even with a
working network. Manually adding a Gradle flag was easy to forget.

There is now a separate **Install Primary Connected Staging** shortcut.
Use it for the approved strict checkout test; the original **Install
Connected Staging** keeps its existing flags. Both sign and install the
same Staging package. Production, offline Staging and Debug are unchanged.
This installer does not deploy Firebase, initialize shop data, select a
primary or reset the phone. The matching backend and a compatible baseline
are still required.

## How to review

- Inspect the two entries in Android Studio; the new one calls the primary
  installer. The layout follows JetBrains' [Shell Script run configuration](https://www.jetbrains.com/help/idea/run-debug-configuration-shell-script.html).
- Run the synthetic test from the [Connected Staging guide](../sync/connected-staging.md#windows-shortcuts).
  It uses a fake Gradle wrapper and checks both shortcuts with and without
  DryRun. No signing credentials or device are used.
- After separate approval, try the new shortcut on an authorized Staging
  phone; verify the connected and primary runtime flags and perform the
  [strict checkout drills](../sync/primary-connected-staging-drills.md).

## Checks

The synthetic Windows test failed on the old checkout because the primary
installer was missing. The updated test passes all four argument sets, both configuration paths, and both failure-exit checks. The actual
Android Studio shortcut launch and live install are not part of this PR's
test; no hosted service was contacted.
