# How search behaves with 50,000 products

## Why measure this?

The shop may eventually have 30,000–50,000 parts. The previous persisted-catalog
search test covers 5,000 products. A fast search over a small shop does not tell
us whether preparing and searching a much larger catalog is affordable.

The Stock screen already prepares and matches search results on a background
dispatcher. Before the follow-up [background picker fix](background-picker-search.md), the draft product picker and manual scanner picker
prepared and matched the same search inside composition. This source observation
makes those pickers worth profiling before optimizing them.

## What this change does

Adds a repeatable Android diagnostic using the real `CatalogSearch` code and
two entirely synthetic in-memory snapshots, with 5,000 and 50,000 parts. Both
have the same categories, decimal and choice fields, fitment and locations.
The test checks all six query shapes against known counts, including the exact
product identity for the SKU lookup. It warms up first and measures ten queries
per shape, separately from preparation. No app behavior or dependencies change.

Run on an isolated test device or emulator with the synthetic Debug fixture
described in [SETUP.md](../../SETUP.md#clean-checkout-and-pull-request-checks):

```sh
./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.LargeCatalogSearchMeasurementTest
adb logcat -d -s LargeCatalogSearch:I
```

Use the same build, device and fixture on later runs. The assertions test
correct results, not a machine-dependent time limit.

## First measurement

One Debug instrumentation run on the same API 37 `bikepart-phone` Android
emulator, December 31, 2026. Times in milliseconds, rounded. Preparation is one
build per size after a separate small warm-up; query times are medians and
maximums of ten measured samples per shape after three warm-up rounds.

| Work | 5,000 median (max) | 50,000 median (max) |
| --- | ---: | ---: |
| Prepare search (single sample) | 454 | 3,218 |
| All active products | 0.4 (1.2) | 5.8 (14.8) |
| Broad text | 2.3 (2.8) | 26.4 (32.6) |
| Decimal and choice | 19.3 (21.2) | 163.9 (167.0) |
| Category, health and text | 5.1 (5.4) | 40.2 (52.1) |
| Exact SKU | 6.3 (6.5) | 62.1 (65.5) |
| No match | 6.5 (6.9) | 63.8 (69.5) |

All expected result counts and the exact SKU identity passed. The 50,000-part
search preparation took about three seconds in this sample. That is a useful
reason to investigate the synchronous picker paths, not a measurement of the
time a cashier waits. No speedup is claimed.

## What remains

This is a focused computation diagnostic, not a release-grade microbenchmark.
It excludes Room reads, images, network, Compose rendering, frame timing and
physical phone behavior. Debug/emulator timings are not customer-device latency.
The five-thousand persisted-catalog baseline remains separate; don't compare
the two tests' numbers as a before/after optimization.

The [follow-up picker diagnostic and fix](background-picker-search.md) measured actual picker entry, query, selection and main-looper gaps on the same 50k fixture, then moved the computation off the UI thread without changing matches or selected-product semantics. Physical phone profiling is still pending. The Stock
scrolling acceptance checklist in [issue #153](https://github.com/nadimakhtar97/bikepart/issues/153)
is still open; this diagnostic covers only the search computation portion.

Reference: [Android's benchmarking overview](https://developer.android.com/topic/performance/views/benchmarking/benchmarking-overview-views)
distinguishes isolated CPU work from end-to-end UI measurements. This test
borrows that distinction and the repeated-sample approach, without introducing
a benchmark dependency or claiming release-grade results.
