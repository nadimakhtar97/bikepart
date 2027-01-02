# Searching for measurements in large catalogs

A search such as `8.000 zinc` used to check number boundaries in every
eligible product description, even when the text did not contain `8.000`.
Search now skips that check when the digits and punctuation are absent.
A measurement stored as `008.00` still matches through the separate decimal
comparison. A search for `8` still excludes text such as `18` and `8.2`.

This affects Stock and product pickers. The catalog, result order and
visibility rules stay the same. A frequent digit such as `0` can occur in
nearly every SKU, so the extra check may cost time for that query.

## How to check

- Run `./gradlew :app:testDebugUnitTest --tests '*NumericCatalogSearchTest'`.
  The tests cover signs, full-width digits, mixed terms, decimal values,
  whole numbers, zero, product order and archived or deleted records.
- On the same synthetic Android test device, run
  `./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.LargeCatalogSearchMeasurementTest`
  on both revisions. Compare the 5,000 and 50,000 product results for
  `decimal-choice` and the other queries separately. Check counts before
  comparing times. This measures search work separately from screen drawing.
