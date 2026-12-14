# Source readability audit

This is the review record for [Phase 5](https://github.com/nadimakhtar97/bikepart/issues/179) of [the workflow rollout](https://github.com/nadimakhtar97/bikepart/issues/177) on develop at `564ea4c2`. Test links identify regression coverage. This was a source review.

## Workflow coverage

| Path | Review |
| --- | --- |
| Cash checkout | [Receipt recovery and cart completion](https://github.com/nadimakhtar97/bikepart/pull/187) |
| Stock | [Movements, outbox ordering and confirmed balances](https://github.com/nadimakhtar97/bikepart/pull/188) |
| Restore and setup | [Restore validation and activation](https://github.com/nadimakhtar97/bikepart/pull/189). Revisit the downloader after [the setup PR](https://github.com/nadimakhtar97/bikepart/pull/160) merges into develop. The [setup map](flows/fresh-phone-setup.md) separates the proposal from existing behavior. |
| Catalog | [Stock search](https://github.com/nadimakhtar97/bikepart/pull/190), [product drafts](https://github.com/nadimakhtar97/bikepart/pull/191) and [retired fitment and locations](https://github.com/nadimakhtar97/bikepart/pull/192) |
| Counter navigation | [Cart saves](https://github.com/nadimakhtar97/bikepart/pull/193) and [scanner handoffs](https://github.com/nadimakhtar97/bikepart/pull/194) |

## Gaps found

- [Drive retention](../../app/src/main/java/com/nadim/bikepart/shop/BackupRetention.kt) combines recent captures with calendar-day recovery points. [The retention KDoc](https://github.com/nadimakhtar97/bikepart/pull/196) explains why the sets overlap. [BackupRetentionTest](../../app/src/androidTest/java/com/nadim/bikepart/BackupRetentionTest.kt) covers empty days and reopening.
- [LiveShopSyncEmulatorTest](../../app/src/androidTest/java/com/nadim/bikepart/LiveShopSyncEmulatorTest.kt) seeds membership and a live marker directly. [The fixture KDoc](https://github.com/nadimakhtar97/bikepart/pull/195) identifies the enrollment step this bypasses. A skipped run provides no evidence about verifier behavior. See the [isolated emulator guide](../../tools/firestore/README.md).

## Existing explanations and checks

| Area | What a reader can already verify |
| --- | --- |
| Account access | [ShopAccess](../../app/src/main/java/com/nadim/bikepart/sync/ShopAccess.kt) ignores callbacks from a previous account and clears cached access on denial. Cached snapshots cannot establish a grant. See [permission tests](../../app/src/test/java/com/nadim/bikepart/ShopPermissionsTest.kt). |
| Room and migrations | [Schema history](../../app/schemas/README.md) explains the blank phone default for existing carts and sales in [migration 26 to 27](../../app/src/main/java/com/nadim/bikepart/shop/ShopMigrations.kt). [Restore validation tests](../../app/src/androidTest/java/com/nadim/bikepart/RestoreValidationTest.kt) exercise staged archives. |
| Product archive | [Shop.archiveProduct](../../app/src/main/java/com/nadim/bikepart/shop/Shop.kt) checks stock and open cart references in the archive transaction. See [ProductArchivalTest](../../app/src/androidTest/java/com/nadim/bikepart/ProductArchivalTest.kt). |
| Reports | [Reports](../../app/src/main/java/com/nadim/bikepart/shop/Reports.kt) distinguishes the sales date range from current inventory and documents rounding with no receipts. See [ReportsTest](../../app/src/test/java/com/nadim/bikepart/ReportsTest.kt). |
| Settings and updates | [AppearanceRoute](../../app/src/main/java/com/nadim/bikepart/ui/settings/AppearanceRoute.kt) delegates selection to its caller. [UpdateDownload](../../app/src/main/java/com/nadim/bikepart/updates/UpdateDownload.kt) explains why signer sets must match exactly. See [UpdateDownloadTest](../../app/src/test/java/com/nadim/bikepart/UpdateDownloadTest.kt). |
| Hardware | [USB label printing](../../app/src/main/java/com/nadim/bikepart/printing/UsbLabelPrinter.kt) requires a new send after permission is requested. [LabelPrintingTest](../../app/src/test/java/com/nadim/bikepart/LabelPrintingTest.kt) cannot verify output on a physical printer. |
| Functions | [Request processing](../../functions/src/process-request.mjs) rejects reuse of an operation ID with a different digest and revisits waiting results. [Product creation tests](../../functions/test/create-product.test.mjs) cover identity reuse and missing dependencies. |
| CI | [PR checks](../../.github/workflows/pr-checks.yml) run JVM tests, lint, APK builds and [backend checks](../../tools/ci/test-functions.sh). Building a device-test APK does not run it. |
