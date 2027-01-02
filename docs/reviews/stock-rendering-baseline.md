# Measure Stock screen rendering before changing the list

Refs [#153](https://github.com/nadimakhtar97/bikepart/issues/153). This is a test-only baseline, not a performance fix. The existing search index and sorting remain unchanged.

## Why this matters

The current Stock route uses a vertically scrolling [ShopRouteColumn](../../app/src/main/java/com/nadim/bikepart/ui/components/ShopRouteColumn.kt). [StockSearch](../../app/src/main/java/com/nadim/bikepart/ui/stock/StockSearch.kt) creates the first 40 product rows together and adds 40 more with **Show more products**. Each row owns a [photo preview](../../app/src/main/java/com/nadim/bikepart/ui/components/ProductPhotos.kt), even if that row is below the viewport. The existing large catalog CPU measurement does not measure this screen work.

## Actual baseline

Ran [StockRenderingMeasurementTest](../../app/src/androidTest/java/com/nadim/bikepart/StockRenderingMeasurementTest.kt) three times on the same disposable x86_64 API 37 Debug emulator at develop `be833569ddaaabe4b299e2464d8d54f1dddc878e` on 2 January 2027. The fixtures contain 5,000 and 50,000 synthetic products; every row has a unique synthetic photo reference and the injected loader counts a cache attempt then returns no image. This measures lookup requests, not real photo decode, cloud requests, disk latency or physical-phone rendering.

| Products | Open screen to first admitted result (median, range) | Show more to new page admitted (median, range) | Unique lookups: initial → expanded |
| ---: | ---: | ---: | ---: |
| 5,000 | 2,069 ms (2,042–2,113) | 1,783 ms (1,729–1,815) | 40 → 80 |
| 50,000 | 4,033 ms (4,015–4,039) | 1,713 ms (1,697–1,840) | 40 → 80 |

All six runs of the two test cases passed. On every measurement the last admitted row was not displayed in the viewport, yet its lookup was included. Timings include actual search preparation, rendering and Compose test synchronization up to the expected result becoming available. The 300 ms loader-settle observation is outside recorded time. There is no claim of production latency, a specific frame time or speedup.

The test checks full match count, bounds the number of unique lookups to the admitted page, and opens the right item after expansion. The 40/80 observation is recorded, not asserted as required behavior; a lazy list should do less work.

## Next improvement

Use the existing Compose components with one `LazyColumn` and individual stable product keys, retaining the same 40-item paging policy and controls. [Android's lazy list guidance](https://developer.android.com/develop/ui/compose/lists) distinguishes an eager scrollable column from viewport-based item composition. Do not nest an unconstrained lazy list inside the current vertical scroll. Keep sorting/filtering results, stable item identity, header scroll behavior, accessibility, 320 dp and 200% font behavior, scan and add-product actions unchanged. Preserve offline cache placeholders and the existing photo permission boundary; don't introduce per-row network fetches.

Before claiming improvement, repeat this workload in the exact same emulator, with the equivalent lazy scroll-to-item interaction in the benchmark where necessary. Compare open-page and expansion time as well as unique lookup counts; verify exact matched product and scroll restoration after search, filter, sort, navigation and process recreation. Separately measure actual decoded photos, frame/main-loop stalls and physical counter phones. The baseline does not cover those.

## Reproduce

Build the synthetic Debug and Android test APKs per [SETUP](../../SETUP.md), then on a disposable installed emulator:

```sh
adb -s emulator-5560 logcat -c
adb -s emulator-5560 shell am instrument -w -e class com.nadim.bikepart.StockRenderingMeasurementTest com.nadim.bikepart.debug.test/com.nadim.bikepart.ShopTestRunner
adb -s emulator-5560 logcat -d -s StockRenderingMeasurement:I AndroidRuntime:E
```

Read the instrumentation result rather than shell exit code. Debug/test APK builds succeeded, six real API 37 benchmark cases passed, no AndroidRuntime fatal output in the captured logs, 201 JVM tests passed, lint reported 0 errors (316 warnings, 1 hint), and 121 core plus 5 baseline document links/diff check passed. No app source, schema, permissions, sync, actual data or hosted configuration changed.
