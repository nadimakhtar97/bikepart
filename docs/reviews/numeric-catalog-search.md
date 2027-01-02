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

## Measured results

Cloud Codex's original host JVM experiment used identical 5,000 and 50,000
product fixtures, four warmups and nine alternating timed samples in each
variant; all 26 size/query combinations returned identical ordered products.
At 50,000 products, `8.000 zinc` changed from 126.99 to 6.23 ms, `18`
from 132.35 to 17.00 ms, and `0` from 115.96 to 121.17 ms.

The parent independently built both revisions with the **same** expanded
instrumentation benchmark and ran baseline/candidate alternately three
times each on one disposable API 37 Android emulator, after both builds
had finished. Every run passed at both catalog sizes. Each run warms up
the search and takes ten samples per query; the table gives the median
of the three run medians. Ordered IDs were stable across all samples
within each revision and counts agreed across revisions.

| Query | 5,000 before → after (ms) | 50,000 before → after (ms) |
| --- | ---: | ---: |
| `8.000 zinc` | 16.31 → 9.34 | 169.31 → 87.77 |
| `18` | 14.00 → 8.17 | 155.11 → 78.45 |
| `8` | 13.88 → 9.98 | 144.17 → 104.20 |
| `8.00` | 13.23 → 6.73 | 140.06 → 65.71 |
| `-8` | 13.36 → 6.46 | 140.76 → 63.84 |
| `+8` | 14.13 → 6.75 | 145.21 → 70.40 |
| `８` | 17.77 → 9.06 | 145.28 → 105.98 |
| `0` | 15.44 → 18.11 | 164.22 → 165.78 |
| `workshop bolt` | 2.23 → 2.28 | 23.38 → 23.00 |
| Exact SKU | 6.24 → 6.19 | 60.49 → 60.88 |
| Absent part | 6.19 → 6.23 | 62.40 → 61.85 |
| Combined category + health | 5.28 → 5.26 | 40.72 → 39.81 |
| All products | 0.46 → 0.43 | 6.31 → 5.93 |

The 50,000-product Android result for `18` is roughly 49% lower search
CPU latency, not the more dramatic host JVM result. A common digit
`0` takes about 2.7 ms more at 5k and 1.6 ms more at 50k. That small
tradeoff is visible rather than hidden. Exact SKU/non-numeric search
remains broadly comparable. No device-independent timing thresholds or
whole-screen speedup are assumed. This measures prepared search CPU
work, not network, database load, images, or actual physical phone
performance. See [Android Microbenchmark guidance](https://developer.android.com/topic/performance/benchmarking/microbenchmark-overview).

Both Debug and test APKs assembled; independently reran 211 JVM tests
(no failures or skips), lint (0 errors), six actual Android benchmark
runs and core documentation link checks. Physical phone timing and
connected production behavior are not verified. No hosted changes.

The candidate also passed eleven actual Android workflow cases: Stock
search and health filters (including enlarged text and both themes), picker
search state, snapshot identity refresh and large picker responsiveness.
The workflows used only local synthetic demo Auth/Firestore. No BikePart
fatal exception was logged.
