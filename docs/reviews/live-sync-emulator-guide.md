# Review: use the current stock sync tests

**Before:** The sync explainer linked to a removed test class and told staff to look for a separate setup button on a clean phone.

**After:** The [emulator section](../sync/live-sync-explainer.md#7-trying-it-safely-on-emulators) points to the maintained walkthrough. The [phone setup section](../sync/live-sync-explainer.md#fresh-or-reset-phone) explains automatic download and when to retry.

**How to try it:** Use the walkthrough with sample data. The history test checks that sales and stock changes show up on the second local store copy. The checkout test checks that a repeat submission does not duplicate the sale. For a clean phone, the separate [setup guide](../sync/fresh-phone-setup.md) explains what is downloaded and what is not.

**Verification:** Checked the referenced tests, required port arguments, build instructions, and current screen text in source. Markdown only. No APK or emulator run was performed. See [Firebase's Firestore emulator guide](https://firebase.google.com/docs/emulator-suite/connect_firestore) for isolated test projects.
