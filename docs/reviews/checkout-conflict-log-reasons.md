# Review: checkout debug reasons

**Before:** The Android debug log said stock changed for every checkout conflict, even if the saved receipt failed validation.

**After:** The checkout warning distinguishes known checkout reasons. For example, it now says `invalid_receipt` for a rejected receipt, `insufficient_unallocated_stock` when stock cannot cover the sale, and `unknown` when there is no matching reason. It never prints the raw detail.

**How to check:** Run `./gradlew :app:testDebugUnitTest --tests '*CheckoutConflictTraceTest'` in an isolated checkout using [the synthetic Firebase fixture](../../SETUP.md#clean-checkout-and-pull-request-checks). The test captures warnings for a fake receipt rejection, two stock cases, and an unrecognized detail. To filter these lines on a debug device, use `adb logcat -v brief | grep -F 'step=submit outcome=conflict'`. Timber supplies the caller tag; there is no `at=` field. Release does not plant the debug tree.

**Scope and verification:** Checkout decisions and messages, receipt recovery, stock updates, and permissions are unchanged. GitHub PR checks include Android JVM tests. No emulator or live shop test was run when opening this PR.

[Android's guidance on log disclosure](https://developer.android.com/privacy-and-security/risks/log-info-disclosure) supports restricting logs to safe, fixed categories.
