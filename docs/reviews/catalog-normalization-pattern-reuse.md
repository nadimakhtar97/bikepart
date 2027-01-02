# Prepare large catalogs without recompiling the same patterns

Refs #153.

## Problem and change

Every product document is normalized for search. The existing code
compiled the same whitespace-folding regular expression on each
normalization and the same decimal validator on each numeric attribute.
In a 50,000-product catalog that is repeated work even though the
patterns never change.

Compile each pattern once and reuse it. No mutable matcher or cached
product data is shared. The pinned Unicode normalization algorithm,
normalization version, whitespace character list, case folding and exact
decimal grammar (including precision and scale) are unchanged. This
doesn't change stored values, permissions, checkout, backup or sync
protocols. [Android Pattern API guidance](https://developer.android.com/reference/java/util/regex/Pattern)
supports reusing immutable compiled patterns; [Android memory guidance](https://developer.android.com/topic/performance/memory/manage-app-memory)
recommends avoiding unnecessary allocation in frequently called code.

## Measured on Android

The unchanged develop tree and the candidate were built with the same
toolchain and existing LargeCatalogSearchMeasurementTest, then installed
alternately three times each on the same disposable API 37 emulator.
All six runs passed expected counts on the same synthetic catalogs.
Preparation measures creating the prepared search documents, not app
startup or full-screen rendering.

| Catalog | Before median | After median |
| --- | ---: | ---: |
| 5,000 | 467.5 ms | 350.0 ms |
| 50,000 | 3,185.6 ms | 2,220.6 ms |

That is about 30% less preparation time for the 50k sample. The three
individual 50k baseline values were 3163, 3186, 5788 ms; the candidate
values were 2204, 2221, 2380 ms. Initial cold baseline was noisier;
the other two baseline runs are still slower than all three candidate
runs. The same benchmark's actual post-preparation search timing is
reported separately: 50k decimal-choice median 162.8 → 158.7 ms,
exact-SKU 61.6 → 61.1 ms. No general query or whole-phone speedup is
claimed. Physical handset performance, allocation counts and production
traffic have not been measured.

## How to check

Open Stock with a large synthetic catalog, search by model or measurement,
and confirm the same products, numbers and filters are found. This is
independent of #501 viewport rendering and #502 numeric per-query regex
guard; no change to either PR.

Run `./gradlew :app:testDebugUnitTest --tests '*LookupNamesTest'`. The
two added repeated-call cases passed on unchanged develop and the
candidate, covering Unicode/full-width whitespace, stable keys,
exact scale, maximum digits, and invalid input like exponent, grouping
and full-width digits for the plain decimal validator. The full candidate
has 210 passing JVM tests, Debug/test APK builds, lint 0 errors, six
actual Android measurement runs, and documentation link checks.

14 actual Android workflow tests also passed: Stock search with filter
and large-text/theme cases, catalog lookup, finding/locations settings,
and stock health. Only synthetic local demo Auth/Firestore was used.
No BikePart fatal exception was logged during these tests.
