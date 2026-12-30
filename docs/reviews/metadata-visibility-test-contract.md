# Keep metadata checks aligned with current shop screens

## Why this matters

Two older device-test assertions expected labels that were deliberately changed:

- Disabled product templates now say **Product template (disabled)**, rather
  than **Template unavailable**, in the normal build (#308).
- Receipts now display a human-friendly sale number instead of the internal
  receipt ID (commit `3c93f39`). A sample sale can show **Cash sale · Sale 42**
  even though its original draft and database identifiers are different.

These test failures reproduced on the unchanged #388 build before the Product
Details redesign. They do not indicate a change to checkout or stock balances.

## What changed

The tests now check the intended labels, also checking that internal product,
cart, receipt and missing-target IDs do not appear in text or content
descriptions. The receipt test uses a distinct display number to catch a
regression to the underlying cart number. The template test checks the correct
label for either build-flag setting. Existing snapshot and customer assertions
remain. The sales-history guide now explains which number to search for.

No production Kotlin, database, Firebase, permissions or checkout behavior
changed. No identifiers were removed from the stored receipt.

## How to review

1. Open a sample receipt with display number 42. Expect **Cash sale · Sale 42**,
   original recorded item details and no internal ID.
2. Search sales history by `Sale 42` or `Draft 42`; the stored receipt remains
   searchable. See [the sales history guide](../sales-history.md).
3. In the metadata regression suite, a barcode pointing at a missing product or
   a disabled template should show the corresponding status, never its raw ID.
4. Run `ProductMetadataVisibilityTest` on the synthetic Debug emulator across
   Light/Dark and 100%/200% font sizes. See [build setup](../../SETUP.md).

The assertions follow [Android's Compose testing APIs](https://developer.android.com/develop/ui/compose/testing/apis), checking visible text and unmerged accessibility semantics.

## Verification

- Actual API 37 emulator, synthetic Debug app: all 44 metadata UI checks
  passed (Light/Dark, 100%/200% text), including the 8 previously failing
  parameterized cases. The previous baseline run reproduced both assertion
  failures. The normal build has templates disabled; the optional enabled
  test flag was not run in this pass.
- 165 JVM tests passed; Debug APK, instrumented test APK, and lint passed.
- No hosted Firebase, real shop data or physical-device test. The previously
  reproduced unrelated ProductPhotoWorkflowTest activity-launch failures are
  not addressed or claimed fixed here.
