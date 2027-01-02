# Daily sales for populated ranges

For [#158](https://github.com/nadimakhtar97/bikepart/issues/158), a populated year still asked Room for money and units separately on every date. In the sample below that meant 730 daily queries. The existing sparse shortcut and keyed daily rows already handle empty dates and lazy rendering.

The new read handles 31 or more days when the sparse shortcut does not select dates. It walks receipt IDs in order, takes 256 receipts at a time and uses the next ID to start the following page. The sample year needs three daily-data queries. These counts follow from the code and fixture. They exclude the unchanged whole-range reads. A page bounds returned rows, not the number of records SQLite may inspect.

Each receipt contributes its stored amount exactly once, regardless of how many lines it has. A separate indexed line lookup supplies its units, including zero for no lines. Kotlin adds amounts with BigInteger. Each date starts at zero and receives sales up to, but excluding, the next reporting-zone midnight. A count mismatch falls back to the previous daily reads. This does not create a transaction snapshot or detect a simultaneous replacement that keeps the count unchanged.

## Measurement

Base d7f6d4ce62464ac50fbd2f0db025b1cc0271d8cd. Same disposable API 33 x86_64 AVD, software emulation, same boot, synthetic Debug fixture, same test APK, base then candidate. Run ReportsQueryTest.denseYearKeepsEveryDayAndMidnightAcrossReceiptPages on each build. It seeds in-memory Room with 728 receipts, one ₹100 line each, at midnight and the final millisecond of each New York date in 2026 except April 11. January contains 62 receipts. The test checks every day, including both DST transitions. Times cover ReportsQuery.readSales() only, in milliseconds.

| Range | Base runs | Candidate runs | Median before → after |
| --- | --- | --- | --- |
| January | 2360, 1848, 1753 | 432, 148, 173 | 1848 → 173 |
| Full year | 21918, 21873, 20073 | 999, 836, 808 | 21873 → 836 |

An earlier baseline on a different boot gave medians of 1136 and 10976 ms. The host stopped that emulator under memory pressure during compilation. Timing varies widely. These are three successive reads per build in a fixed order. They do not predict phone latency or measure first usable screen, scrolling or receipt taps. The existing day action still passes the same date as both Sales filter bounds. Verify Today and year reconciliation with Sales history and a late-year receipt tap on a representative device before closing #158.

The candidate also passed the multi-line and oversized amount test and the existing sparse year test (eight tracked statements each run, 724/323/495 ms). No schema, permissions, sync, stock, receipt writes or UI changed. The existing report failure and cancellation paths remain in place.

## Why check the plan and the device

On host SQLite 3.53.1 with the exported schema, the previous queries scanned sales and sale_lines respectively. A prototype using an ID cursor searched the sales primary key and the line key by saleId. [SQLite's query plan guide](https://sqlite.org/eqp.html) explains how to distinguish a scan from an indexed lookup. The host plan may differ on Android. [Android's Room testing guide](https://developer.android.com/training/data-storage/room/testing-db) recommends device tests using an in-memory database. No shop data or live service is needed.

## Independent verification on API 37

A second disposable API 37 emulator used the same fixture and candidate test APK, with base, candidate, candidate, then base runs on the same boot. Each run took three month and three year measurements; all four passed.

| Range | Base (six reads, ms) | Candidate (six reads, ms) | Median before → after |
| --- | --- | --- | --- |
| January | 24, 22, 21, 25, 21, 20 | 5, 2, 2, 6, 2, 2 | 21.5 → 2 ms |
| Full year | 217, 213, 204, 204, 195, 192 | 12, 10, 9, 12, 10, 10 | 204 → 10 ms |

All 18 actual Android ReportsQueryTest tests and 208 JVM tests passed. Debug app and test APKs built; lint reported zero errors (293 warnings, one hint). These are in-memory database reads, not physical-phone or screen-rendering measurements. A late-year history tap with real-world storage remains a separate acceptance check.
