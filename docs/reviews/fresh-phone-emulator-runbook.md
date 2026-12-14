# Fresh-phone emulator runbook

Before, the setup map linked to a general Firestore guide. The exact Android suite and both port options had to be found in the test or a PR discussion.

Now the [fresh-phone emulator runbook](../../tools/firestore/README.md#run-the-fresh-phone-setup-suite) gives the command, uses a disposable emulator and the same demo project as the fixture, and explains how to report what really ran. It makes no changes to setup or permissions.

To review, follow the new link from the [setup map](../agents/flows/fresh-phone-setup.md#regression-checks). The class, port argument names and local Firebase configuration were checked against source. This docs-only change did not rerun the suite or any device tests.

[Firebase's Local Emulator Suite guide](https://firebase.google.com/docs/emulator-suite/connect_auth) describes why a demo project is preferable when testing without live resources.
