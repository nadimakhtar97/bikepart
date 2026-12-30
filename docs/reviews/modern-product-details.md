# Modern Product Details

> Historical first pass. For the current approved mockup alignment and real screenshots, see [Product Details mockup parity](product-details-mock-parity.md).

## What changed
The old 112dp gallery beside the summary is replaced by a large, swipeable Material 3 carousel. On a multi-photo product the next photo peeks into view, a count and dots identify the current image, and tapping opens the existing read-only fullscreen viewer. Single photos take the full hero width; missing or inaccessible photos use the existing neutral placeholder. The bounded image decoder and access checks are unchanged.

A single rounded details surface groups the product name, category, stock status, prominent price and stock quantity, permitted buying price, fitment, locations, current/historical custom fields, opening quantity and buying cost, description and the existing threshold editor. Raw identifiers remain intentionally hidden as before. Under the card, Receive stock, Correct stock and Preview labels use three equal Material 3 tonal buttons; narrow/large-text windows stack them. Existing stock-correction dialog and actions, overflow and the separate history routes from #388 stay intact. No stored data, stock/checkout, sync, permission or backend changes.

## Actual synthetic test screenshots
- [Light gallery and details](modern-product-details/hero-light.png), [Light action row](modern-product-details/actions-light.png)
- [Dark gallery at 200% text](modern-product-details/hero-dark-large-text.png), [Dark stacked actions](modern-product-details/actions-dark-large-text.png)

The blue/green rectangles are synthetic photo fixtures, not production product images. The actual app uses its shared theme and real permitted photos. See [Android Material 3 carousel](https://developer.android.com/develop/ui/compose/components/carousel).

## Try it
Open an existing product with multiple photos, swipe between photos, tap to view fullscreen, close, scroll through the information and try each permitted action. Compare normal and 200% text, light and dark themes, and a product without photos or a Staff account with limited access. Use the overflow to reach each history list.

## Verification
- Actual API37 regression first failed on the old 112dp gallery height. Final exact source: 6/6 focused tests, including all eight width/theme/font combinations, swipe/fullscreen, row/column equality, permissions, correction choices, stock/history navigation and identifier visibility. Debug APK, test APK, lint and 165 JVM tests pass.
- A wider run before the final minor wording polish passed 40/52 tests; 8 failures were repeated template-unavailable and receipt-reference assertions, 4 older photo workflow tests failed at activity launch before reaching Details. Reproduced the two assertion types and all four launch failures on the unchanged #388 base (6/6 same failures). Those unrelated tests were not weakened and remain unresolved. The final focused UI tests pass; physical-device/Connected Staging acceptance not run.
- Dependency: #388 should land on develop first. This PR only changes Product Details presentation and its tests. No merge or deployment performed.
