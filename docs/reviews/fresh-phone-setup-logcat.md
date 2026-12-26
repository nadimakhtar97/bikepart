# Review: collect one safe setup failure line

**Before:** The setup guide explained how to retry but not how to collect the reason a test download stopped.

**After:** The [fresh-phone setup guide](../sync/fresh-phone-setup.md#if-you-are-testing-a-setup-fix) shows which build to use, how to filter for catalog failures on macOS/Linux or Windows, and how to distinguish denial, temporary failure, and an invalid record.

**How to try it:** On local Firebase emulators with a sample shop, reproduce a known denied catalog read, using the isolated [phone setup test](../../app/src/androidTest/java/com/nadim/bikepart/PhoneSetupEmulatorTest.kt) as a reference. Look for `step=public_heads outcome=failed reason=read_denied`. Share just those fields. See the official [Android Logcat guide](https://developer.android.com/tools/logcat) and [logging privacy guidance](https://developer.android.com/privacy-and-security/risks/log-info-disclosure).

**Verification:** Compared the example against the build guide, [setup trace source](../../app/src/main/java/com/nadim/bikepart/sync/SetupStage.kt), and [JVM log assertions](../../app/src/test/java/com/nadim/bikepart/sync/SetupTraceTest.kt). This changes Markdown only. No APK or device test was run for this change.
