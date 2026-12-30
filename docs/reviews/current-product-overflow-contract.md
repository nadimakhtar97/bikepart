# Restore the real Product Details overflow regression checks

**Problem:** Two older native tests still expected an archived product to have
no three-dot menu at all and expected correction history inside Product Details.
The approved history redesign changed both expectations: permitted read-only
history remains accessible even after archival, and opens a dedicated screen.
The old tests failed on unchanged develop before this repair.

**Change:** Update the two tests, not the app. Both now seed a real saved physical
count. After archive, the test verifies that Edit, Archive and Delete are absent
from the menu while the recorded correction is still readable. Back returns to
the inactive product and no records change merely from viewing history. The
large-font test opens the dedicated list, verifies the saved reason and stock
balance, checks that stock actions are absent, captures the screen and tests Back.
Existing archive confirmation/cancellation, deletion dialog, role and revocation
checks remain. This follows the official [Compose navigation testing approach](https://developer.android.com/codelabs/jetpack-compose-navigation#7):
exercise the actual UI and check the destination, rather than merely removing a
failed assertion.

**Try it:** With sample data on an isolated Debug phone, count a part with zero
stock, archive it, and open its correction history through More product actions.
Verify the reason and unchanged count; go Back. Confirm that the archived part
cannot be edited, archived again or deleted from that menu. On an active part,
try the menu and history in Dark mode with 200% system font size.

[Actual emulator history screen, Dark and 200% system text](current-product-overflow-contract/actual-history-dark-200-percent.png).

**Verification:** Before repair, the two assertions failed on the exact prior
develop tree; the 20:30 review reproduced this separately from the correction
wrapping fix. After repair on the new merged develop base, isolated local
Auth/Firestore and API 37 emulator: all seven tests passed (the two repaired
workflows, staff menu and revocation, three Product Details presentation tests,
and correction history readability). 165 JVM tests, Debug APK, test APK and lint
passed. No production code, schema, permissions or backend changed. No physical
phone or hosted Firebase test ran.
