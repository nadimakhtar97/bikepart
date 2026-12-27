# Review the offline Staging APK download

This change gives testers a way to download the same offline APK checked by
CI. The manual build runs only for the develop branch, uses the synthetic
fixture, and does not publish a GitHub release or deploy Firebase.

After the workflow is present on the default branch, run **Pull request checks**
on **develop**, wait for green, download the APK, and install it beside the
normal app on a test device. The [setup guide](../../SETUP.md#download-the-checked-offline-apk)
explains signing and install limits. The [connected staging runbook](../sync/connected-staging.md)
lists the approvals and checks before a Firestore test can happen.

Workflow configuration and documentation checked locally. No manual Actions run,
device install, staging Firebase deployment, or delete-sync test was performed.
