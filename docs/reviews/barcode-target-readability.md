# Make barcode reassignment choices readable

## Problem

Two motorcycle parts can have almost identical names with different fitments or
positions at the end. On a narrow screen, the barcode linking list used the
shared two-line title limit. The user could see identical-looking names and
select the wrong item before the existing confirmation step.

In the synthetic regression, the names ended in **Front right** and
**Rear left**. The original Android layout truncated the first name even at
normal font size on a 320dp-wide viewport.

## Change

Let the existing Material 3 barcode target rows expand to show the full name
and category. They remain scrollable and retain the same stock/price summary,
selection, and explicit conflict confirmation. The barcode, revision check,
target ID, role checks, and saving rules are unchanged. Raw product identifiers
remain hidden as before. No stock, receipt, schema, or sync contract changes.

[Actual Android screenshot, dark at 200% text](barcode-target-readability/barcode-target-dark-large.png).
This is a scroll position showing the distinguishing suffix of the second
synthetic part, not a generated mockup. At large font sizes the rows naturally
take more vertical space; scroll rather than squeezing or hiding text.

## Try it

1. On a sample shop with two long, similar product names, scan an external
   barcode and choose **Link barcode**.
2. Search for their common name and inspect the whole name of each result.
3. Select the intended product. If another product already owns that barcode,
   compare the current and selected targets and choose **Confirm reassignment**
   only if the intended change is correct. Cancel when unsure.
4. Repeat at 200% text size. Product identity must remain readable when scrolling.

Shopify POS [search guidance](https://help.shopify.com/en/manual/sell-in-person/shopify-pos/inventory-management/searching-for-products)
uses explicit item selection when a scanned code has multiple matches. BikePart
keeps its own one-target reassignment/confirmation protocol but makes the
choice readable. See [Android scalable content guidance](https://developer.android.com/develop/ui/compose/accessibility/scalable-content)
for testing large text.

## Verification

- RED: the new native test failed on unchanged develop at 320dp, light/100%
  because the first barcode target's distinguishing name did not fit.
- GREEN: the same test now verifies every character is laid out without
  ellipsis or clipping at 320dp in light/dark and 100%/200% text. Selecting
  the second target does not save immediately; explicit confirmation delivers
  the selected ID and the existing expected barcode revision exactly once.
- API37 Android: 4/4 scanner and new regression checks, plus all 44/44
  ProductMetadataVisibilityTest variants. The latter include the barcode SKU
  and internal-ID visibility policy and surrounding counter screens.
- 165 JVM, Debug APK, test APK and lint checks pass.
- Synthetic isolated UI checks only: no physical scanner, shared Firebase
  shop writes, Staging or Production testing.
