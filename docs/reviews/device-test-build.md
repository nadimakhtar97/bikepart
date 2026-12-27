# Catch broken device tests before merge

The update-progress accessibility test used a Compose assertion without importing it. The normal Android check built the app, but not the Android device-test APK, so a broken test could still leave the check green.

The test now imports the assertion it already uses. The same Android check also builds the device-test APK. This does not change the app, loosen the accessibility assertions, install an APK, or contact a live shop.

## How to check

1. In a clean checkout, use the synthetic debug config from [Build setup](../../SETUP.md) for the build only.
2. Run `./gradlew :app:assembleDebugAndroidTest`, or open the Android debug check on this PR and look for that task. Expect the device-test APK to build without excluding any files.
3. To verify the actual accessibility behavior, separately run `UpdateProgressAccessibilityTest` on an isolated test emulator or device. The test checks that download counters stay readable without repeatedly announcing, while verification is announced.

Checked the missing import against the [Android Compose testing API](https://developer.android.com/reference/kotlin/androidx/compose/ui/test/package-summary#(androidx.compose.ui.test.SemanticsNodeInteraction).assert(androidx.compose.ui.test.SemanticsMatcher,kotlin.Function0)) and confirmed the old CI command did not build the device-test APK. CI build results are on the PR. No device test was run for this change.
