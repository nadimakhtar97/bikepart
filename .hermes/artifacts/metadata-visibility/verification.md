# Metadata visibility implementation — verification

## Result

Implemented presentation-only removal of SKU/internal product IDs from ordinary product, stock,
archive/manual-picker rows, cart, receiving, scanner-result, barcode-link, receipt-line, shared
catalog and cutover/status views. Missing product/template references now use localized unavailable
labels. Permanent identities, SKU matching/search, QR payloads, stored receipt snapshots, label
artwork/preview, explicit catalog conflict identity review, financial receipt references and
backup/device workflows were preserved.

All changes remain uncommitted on `tmp/ai-studio-changes`. The user's pre-existing
AGENTS.md/cart-list/cart-editor/string changes and staged deletion of `firestore-debug.log` were
preserved. No branches, commits, pushes, production configuration changes or deployments were made.

**The feature-specific checks are green; the wider UI regression gate is not green.** See failures
below. No claim is made that all broader failures predate this patch: their root causes were not
baseline-reproduced, and they were not repaired as part of this scoped feature.

## Verified checks

| Check                                                                                                      | Real result                                                                                                                                            |
|------------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------|
| `./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug :app:assembleDebugAndroidTest --quiet` | Exit 0 on final source/test state                                                                                                                      |
| JVM XML results                                                                                            | 36 tests; 0 failures/errors/skips                                                                                                                      |
| Lint XML                                                                                                   | 0 Error/Fatal issues; 155 warnings and 2 hints in the earlier full report (not a warning-free build)                                                   |
| `ProductMetadataVisibilityTest` direct instrumentation, final parameterized version                        | `OK (52 tests)`; thirteen checks × Light/Dark × 100%/200% local font scale                                                                             |
| `ScanWorkflowTest#scannedProductHidesIdentifiersWithoutChangingStock`                                      | Observed RED with visible real product SKU, then GREEN after removal; real Room and QR resolution, substituted camera transport                        |
| `RoomCatalogEmulatorTest` with local Auth 9099 / Firestore 8080                                            | `OK (9 tests)`; real execution, not assumption skips; isolated `demo-bikepart-permissions` fixtures                                                    |
| Wider ten-class local UI run                                                                               | `Tests run: 54, Failures: 19`; not a passing regression gate                                                                                           |
| `git diff --check`                                                                                         | Exit 0, no output                                                                                                                                      |
| Read-only independent review                                                                               | No actionable correctness/regression findings; no missed ordinary product-identifier rendering found                                                   |
| Synthetic component screenshots                                                                            | Twelve captures pulled and visually inspected via contact sheet; name/stock/price/quantity readable, no SKU rows; large-font details require scrolling |

The first unparameterized metadata tests were added one slice at a time and observed failing on
actual rendered SKU/raw-ID values before each minimal production edit, then passing. The final
theme/font expansion changed only test coverage and screenshot capture. Scanner RED/GREEN used an
added local app workflow test instead of requiring Firebase for this presentation-only change;
updated catalog integration assertions were subsequently exercised successfully against the isolated
emulators.

The shell's Java default is 24, but the Gradle wrapper reports the project's pinned Java 25 daemon
requirement and builds succeeded. No Java/SDK/project configuration was changed.

## Reproduction commands

Build and check:

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug :app:assembleDebugAndroidTest --quiet
git diff --check
```

The attempted comma-separated Gradle connected-test command returned success, but its XML contained
only thirteen metadata tests. That was not treated as full-suite evidence. For reliable observed
class coverage, install both APKs and invoke the runner directly on an approved sample-data
emulator:

```sh
adb devices
android install app/build/outputs/apk/debug/app-debug.apk --device=emulator-5554
android install app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk --device=emulator-5554
adb -s emulator-5554 shell pm list instrumentation
adb -s emulator-5554 shell am instrument -w -r -e class com.nadim.bikepart.ProductMetadataVisibilityTest com.nadim.bikepart.test/com.nadim.bikepart.ShopTestRunner
```

Expected final metadata output: `OK (52 tests)`. Read instrumentation output, not just adb's exit
code: adb exited 0 even for the failed broader test run.

Broader run command (run before the metadata matrix was expanded, hence 54 cases):

```sh
adb -s emulator-5554 shell am instrument -w -r -e class com.nadim.bikepart.ProductMetadataVisibilityTest,com.nadim.bikepart.ShopWorkflowTest,com.nadim.bikepart.ArchivalWorkflowTest,com.nadim.bikepart.CartWorkflowTest,com.nadim.bikepart.CheckoutWorkflowTest,com.nadim.bikepart.ScanWorkflowTest,com.nadim.bikepart.SearchWorkflowTest,com.nadim.bikepart.LabelWorkflowTest,com.nadim.bikepart.LabelPreviewTest,com.nadim.bikepart.UiRefinementWorkflowTest com.nadim.bikepart.test/com.nadim.bikepart.ShopTestRunner
```

Catalog verification (requires local emulator services running; read `tools/firestore/README.md`):

```sh
npx --yes firebase-tools emulators:start --only auth,firestore --project demo-bikepart-permissions --log-verbosity INFO
# In another terminal:
adb -s emulator-5554 reverse tcp:9099 tcp:9099
adb -s emulator-5554 reverse tcp:8080 tcp:8080
adb -s emulator-5554 shell am instrument -w -r -e class com.nadim.bikepart.RoomCatalogEmulatorTest -e catalogAuthPort 9099 -e catalogFirestorePort 8080 com.nadim.bikepart.test/com.nadim.bikepart.ShopTestRunner
```

Observed catalog output: `OK (9 tests)`. Tests create their own Firebase demo apps and unique
shops/Room files. The existing debug network-security resource permits loopback traffic only; no
production network settings were weakened. The temporary Firebase services and adb reverse mappings
were stopped/removed after verification. Listener ports 8080, 9099 and 4000 were checked closed.
Generated root Firebase/Firestore logs were removed, preserving the user's staged log deletion.

## Wider UI failures (19)

These failures occurred in existing workflow tests, not the thirteen metadata assertions. Do not
delete/weaken these tests or assume they are all baseline defects without separate reproduction.

| Class / test                                                                                         | Failure evidence                                                                                   |
|------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------|
| `ShopWorkflowTest.fitmentAndLocationsSurviveDraftCancellationAndDurableReopen`                       | Missing `Search or add make`; line 205/212                                                         |
| `ShopWorkflowTest.staffCanPromoteCustomFieldsResolveCollisionsAndCompleteRequiredEdits`              | 10s Compose timeout; line 338                                                                      |
| `ShopWorkflowTest.requiredDecimalSurvivesCancellingItsProductDraft`                                  | 10s Compose timeout; line 517                                                                      |
| `ShopWorkflowTest.typedControlsAndExistingOptionsPersistThroughEditing`                              | 10s Compose timeout; line 488                                                                      |
| `ShopWorkflowTest.labelledControlsAndValidationRemainUsableInBothThemesAtDoubleTextSize`             | Two `Carts` nodes match; line 408                                                                  |
| `ShopWorkflowTest.evolutionScreensRemainReadableInBothThemesAtNormalAndDoubleFontScale`              | Missing `Original diameter: 008.00 mm`; line 281                                                   |
| `CartWorkflowTest.cartScreensRemainUsableAcrossThemesAndTwoHundredPercentText`                       | 15s click timeout; line 185                                                                        |
| `CartWorkflowTest.cashierSwitchesAutosavedCartsRepricesLinesAndRecoversStaleEdits`                   | 15s click timeout; line 80                                                                         |
| `CheckoutWorkflowTest.cashierFlushesPendingEditsShowsStockReductionAndReopensTheSameReceipt`         | Two actionable `Carts` nodes match; line 92                                                        |
| `CheckoutWorkflowTest.lostResponseAfterCommitRecoversReceiptBeforeCheckoutAcknowledgement`           | Two actionable `Carts` nodes match; line 43                                                        |
| `CheckoutWorkflowTest.checkoutAndReceiptsRemainUsableAcrossThemesAndLargeText`                       | Two actionable `Carts` nodes match; line 146                                                       |
| `ScanWorkflowTest.creationOffersExplicitExistingCopyAndTemplateChoicesWithManualFallbacks`           | Missing actionable `Scan catalog details`; catalogScan helper line 377                             |
| `ScanWorkflowTest.externalAliasesRouteCatalogCopiesAndRejectTemplateArrivals`                        | Missing actionable `Scan catalog details`; catalogScan helper line 377                             |
| `ScanWorkflowTest.scannerAndReceivingRemainUsableAcrossThemesAndLargeText`                           | Missing actionable `Scan catalog details`; line 433                                                |
| `ScanWorkflowTest.realCameraPermissionDenialKeepsManualSearchAvailable`                              | Missing actionable `Scan catalog details`; line 199                                                |
| `ScanWorkflowTest.manualFallbackCanReachTemplatesBeyondTheFirstPage`                                 | Missing actionable `Scan catalog details`; line 220                                                |
| `SearchWorkflowTest.staffSearchFilterSetAndClearThresholdsAcrossThemesAndLargeText`                  | Espresso RootViewWithoutFocusException while closing keyboard; choose helper line 113 / caller 140 |
| `LabelWorkflowTest.permissionCallbacksNeverSendAndUiTransportFailureRequiresExplicitRemainingCopies` | 15s Compose timeout; line 75                                                                       |
| `UiRefinementWorkflowTest.stockMenusScanAndDateLogRemainUsableAcrossAppearancesAndLargeText`         | Text matcher cannot find `Back`; line 70                                                           |

Failure line references reflect the final test edits where applicable. The broader run is preserved
in session process `proc_437d854e15d0`; catalog run in `proc_ef1c522d635f`. No production behavior
was changed to work around these selector/time-out failures.

## Artifacts and limitations

- APK: `app/build/outputs/apk/debug/app-debug.apk`.
- Component captures:
  `.hermes/artifacts/metadata-visibility/metadata-{stock,cart,details}-{Light,Dark}-{1.0,2.0}.png`.
- Visually inspected overview: `.hermes/artifacts/metadata-visibility/contact-sheet.jpg`.
- These are post-change synthetic component screenshots, not fabricated full-app before/after
  captures. No pre-change screenshot was captured.
- Light/Dark and 100%/200% font-scale metadata coverage passed; the broader application
  theme/navigation/accessibility flows did not all pass.
- TalkBack reading order, physical scanner/camera hardware, and USB printing were not manually
  verified. Existing QR/artwork tests remain intact; no printer transport or label renderer changes
  were made.
- No model/schema/sync-wire/search/QR identity edits were introduced. Remaining ordinary UI `.sku`
  references are search predicates; visible SKU remains in label and explicit catalog conflict
  workflows by design.
