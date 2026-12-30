# Read the complete saved receipt item

## Why this matters

A customer may come back with a similar-looking motorcycle part. The saved
receipt needs to show the original part name, fitment and description so the
cashier can identify what was sold. On a narrow phone, the old two-line limit
hid part of the description behind an ellipsis, even at normal text size.

## What changed

The existing Material 3 receipt item row now grows with its text. The name,
category, fitment, description and quantity × unit price = line total can all
wrap instead of being shortened. This is a display-only change; the saved
receipt is still immutable and neither checkout, stock, permissions, sync nor
sharing behavior changes. Longer descriptions take more vertical space.

This follows Android's [scalable content guidance](https://developer.android.com/develop/ui/compose/accessibility/scalable-content)
and the [Material 3 Text API](https://developer.android.com/reference/kotlin/androidx/compose/material3/package-summary):
let text reflow without shrinking the user's chosen font.

## Try it

1. In a synthetic shop, create a product with a long title, a description and
   assigned fitment. Sell two at ₹1,250 each, then open the receipt.
2. Confirm the name and description are complete and the line shows
   2 pieces × ₹1,250 = ₹2,500.
3. In More → Sales history, reopen the receipt. Repeat in Dark mode and with
   a large system font; scroll to see all details and amounts.

Actual API 37 emulator screenshots of the production receipt component in a
320 × 650dp synthetic test viewport:
[Light, 100% text](receipt-line-readability/receipt-light.png) ·
[Dark, 200% text, scrolled to the item](receipt-line-readability/receipt-dark-large.png).

## Verification

The regression checks full rendered line ends, no ellipsis and no clipping
at 320dp in both themes at 100% and 200% fonts. The original screen failed on
the description; the wrapped screen passed. The screenshot test also checks
that the amount can be scrolled into view. Existing receipt consent, private
image and sharing checks run alongside it.

- Debug app and Android test APK compile; 165 JVM tests.
- Nine focused Android emulator tests.
- Android lint.
- No physical-phone, live Firebase or real WhatsApp delivery test.
