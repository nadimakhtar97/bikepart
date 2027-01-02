# Faster long-range reports when there are few sales

## Why

[Issue #158](https://github.com/nadimakhtar97/bikepart/issues/158) found
that a full-year Reports range asks SQLite for totals and sold pieces even
on dates without any receipt. The [earlier lazy-row fix](reports-daily-rows.md)
made the screen scroll properly, but did not remove those repeated reads.

## What changed

For a range of at least 31 days with relatively few receipts (no more than
one third of the number of days, and at most 512 receipts), read a bounded
list of receipt times once. Translate those times into dates in the
report's selected time zone. Only dates containing receipts need their
existing exact money and piece totals queried. All empty days still appear
with zero receipts, zero amount and zero pieces; tapping a date and the
existing report summaries work as before. If the bounded lookup fills
its extra detection slot, fall back to the original calculation. Shorter
or busy date ranges use the original path without the extra probe.

This is a read-only DAO query; Room schema v1, receipts, sales permissions,
snapshot prices, stock and sync are unchanged. The existing query path
uses BigInteger for receipt totals, so this does not replace it with
potentially overflowing SQL money multiplication. Normal report
invalidation still refreshes on sale changes. This is not a new snapshot
transaction or a guarantee of a fixed load time for every catalog.

## Try it with sample data

Create receipts on three separated dates. In More → Reports, select a full
year that includes them. Verify every day remains present, the three days
have their original totals, and other days show zero. Tap a day to see its
receipts; try a shorter/busy range too. No changes to report layout.

## Measured before and after

Same disposable API 37 Android emulator, in-memory Room database, Debug
APK, identical 365-day synthetic fixture: four receipts on three dates,
plus two receipts outside the requested range. The fixture uses
America/New_York to test both daylight-saving boundaries; those dates and
the final-day boundary remain correct. The exact report has four receipts,
eleven pieces and ₹1,250, with 362 zero-sale dates.

| Sales daily/receipt aggregate work | Before | After |
| --- | ---: | ---: |
| Counted SQL calls (three reads) | 731, 731, 731 | 8, 8, 8 |
| Whole sales-query elapsed (ms, three reads) | 569, 293, 239 | 9, 9, 6 |

The count includes the range total, per-day amount and quantity queries,
and new timestamp probe; it excludes other unchanged ranking/category
queries. Measured sales query, not whole-screen rendering or physical
phone timings. The long sparse case made 98.9% fewer counted SQL calls.
The test was RED on the previous implementation (all value assertions
passed but query count failed), then GREEN. Room's
[query callback](https://developer.android.com/reference/androidx/room/RoomDatabase.QueryCallback)
supports counting actual statements on the synthetic database; no
production query logging was added. Limiting repeated scans without
altering schema follows [SQLite's query-planning guidance](https://www.sqlite.org/queryplanner.html).

Full actual ReportsQueryTest 14/14 on API 37 (20.377 s) includes date
boundaries, historical snapshot prices, huge amounts, permission denial,
current inventory, lazy rows and large text. 199/199 Debug JVM tests,
Debug/test APK assembly, lint and unchanged schema export passed.
No real phone, hosted Firebase, dense-range timing or production
verification. A dense multi-year report remains an independent
optimization opportunity, not a claimed result.
