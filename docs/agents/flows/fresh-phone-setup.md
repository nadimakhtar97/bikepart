# Fresh-phone setup

[Setup on a new or reset phone](../../sync/fresh-phone-setup.md) downloads the configured shop into an untouched installation. [Drive restore](../../restore-preview.md) replaces a shop from a selected backup. Live sync handles subsequent changes.

1. [ShopViewModel.refreshPhoneSetup](../../../app/src/main/java/com/nadim/bikepart/ShopViewModel.kt) checks the phone after sign-in. [VerifiedShopReader](../../../app/src/main/java/com/nadim/bikepart/sync/VerifiedShopReader.kt) reads the live marker and membership together. A matching dataset can open. A different dataset with local work blocks replacement. With cached membership, [classification](../../../app/src/main/java/com/nadim/bikepart/sync/PhoneSetup.kt) requires evidence of prior setup to reopen offline.
2. [PhoneSetupDownloader.setup](../../../app/src/main/java/com/nadim/bikepart/sync/PhoneSetupDownloader.kt) builds a separate Room shop. It includes migrated records that never received edits, replays live changes and checks stock against readable history. Unfinished carts stay out of setup. Retry a failed download after reconnecting. If Staff cannot verify a movement with their access, ask an Admin for help.
3. `ShopViewModel.runPhoneSetup` validates a capture of the staged shop and rechecks membership, dataset and epoch. [RestoreActivation](../../../app/src/main/java/com/nadim/bikepart/shop/RestoreActivation.kt) checks the target is still an untouched seed and the staged dataset matches under the activation lock. Until the journal switches, the previous shop remains active. After the switch, reopen through the repository.

## Regression checks

- [PhoneSetupEmulatorTest](../../../app/src/androidTest/java/com/nadim/bikepart/PhoneSetupEmulatorTest.kt) covers edited and untouched products, missing evidence, interruption and retry, revoked access, epoch changes and offline reopening. Use the [fresh-phone emulator runbook](../../../tools/firestore/README.md#run-the-fresh-phone-setup-suite).
- [PhoneSetupActivationTest](../../../app/src/androidTest/java/com/nadim/bikepart/PhoneSetupActivationTest.kt) checks changed targets and incorrect datasets. [RestoreActivationTest](../../../app/src/androidTest/java/com/nadim/bikepart/RestoreActivationTest.kt) covers the shared journal and restore safety copy.
