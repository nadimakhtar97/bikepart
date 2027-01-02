# Review the supplier quote preview with a screen reader

## Why this matters

The quote PDF preview used to announce only its page number. Someone using a screen reader could select products and enter quantities, but could not check the exact requested items on the final page before sharing.

## What changed

The preview now describes the date, quote instructions, line number, printed part name, fitment when present and requested quantity, using the same text boundaries that the PDF renderer drew. For a line that continues on another page, the same line number is used and the quantity is only announced on the page where it is printed. The exact visible layout, exported PDF, permissions, selection, file expiry and share button checks are unchanged. No buying price, stock count, internal ID or new data is added to the description.

## Try it

In the sample shop, use Reports, select a date range with sales, turn on the sold-only filter and prepare a supplier PDF for Front brake pads with quantity 6. The image should announce "Line 1. Front brake pads. 6 pieces" and should not announce the excluded Clutch cable. With multiple pages, move to Next and Previous and review that page. The request does not place an order or send a message; the Android chooser still lets you choose whether to share.

## Verification and limits

- The new real Reports navigation/filtered export assertion failed on the unchanged develop APK because it could not find the line description; the updated APK passed it together with the four supplier PDF tests (5/5 actual API 37 emulator tests). Pagination, a long continuing row, selection, refresh, revocation and chooser gating were checked. An earlier combined run timed out waiting for Share PDF in the report test; the unmodified test passed alone and on the combined rerun. The final suite with the added assertion also passed. No test timeout was increased.
- Debug APK and instrumentation APK built, 208 JVM tests passed (zero failures/skips), lint: 0 errors, 293 warnings and 1 hint. Core documentation links checked.
- The preview still has one description per page, not separate row focus stops. Long descriptions may be interrupted; manual TalkBack speech and focus on a physical phone were not checked. The shared PDF itself is not made accessible/tagged by this change.

Reference: [Android Compose accessibility defaults](https://developer.android.com/develop/ui/compose/accessibility/api-defaults) and [accessibility testing](https://developer.android.com/develop/ui/compose/accessibility/testing).
