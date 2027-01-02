# Stock: load product rows as they become visible

Refs #153. Baseline measurement: [PR #500](https://github.com/nadimakhtar97/bikepart/pull/500).

## Why this matters

A large catalog already limits the first Stock page to 40 matching products.
The old scroll container still rendered all 40 rows at once, even when most
were below the screen. Each product with an image could request a local
thumbnail before the cashier had scrolled to it.

## What changes

The same Stock controls and segmented product rows sit in one Compose lazy
list. The first page remains 40 matches and **Show more products** admits
another 40. Only visible and nearby prefetched rows compose; product IDs
are stable keys. The search, complete match count, sorting, filters, scan
button, row permissions, product actions and stock quantities are unchanged.
The title still hides and returns when scrolling, and the Add product button
keeps its existing clearance. There is no database or Firebase change.
Official reference: [Compose lazy lists](https://developer.android.com/develop/ui/compose/lists).

## Measured on the same synthetic API 37 emulator

A unique synthetic photo reference per product counts local thumbnail lookup
attempts. The loader returns a cache miss without touching actual files,
decoding photos or requesting network data. The test-first cases failed on
unchanged develop because all 40 photo reads were requested, then passed
on the candidate. Three repeated candidate runs each gave the following:

| Catalog size | Previously requested at opening | Candidate at opening |
| --- | ---: | ---: |
| 5,000 | 40 | 4 |
| 50,000 | 40 | 4 |

This is 90% fewer initial thumbnail lookup attempts in this fixture, not a
promise of 90% faster app startup. After jumping to Show more and the last
newly admitted row, the same candidate requested 13 distinct photos in total
and opened the correct product ID in all six runs. A normal manual scroll
can request additional photos as they enter view. Old and candidate timings
also include background search, Compose test synchronization and rendering;
the initial 50k candidate median was 3,593 ms versus the separate #500
baseline's 4,033 ms, but a concurrent build produced a slower result. No
general latency, frame-rate or physical device speedup is claimed.

## How to check

In the offline sample shop, open Stock, search by name, change health and
sorting, open and return from a product, scroll past the first page, then
check **Show more products**. Confirm photos and actions correspond to the
right product. At enlarged text, use the scroll list to reach off-screen
results; the keyboard and title should still respond as before.

## Verification

- Debug/test APK builds, 201 JVM tests (no failures or skips), and lint
  (0 errors) passed.
- Six repeated viewport measurement cases passed before the final focus
  fix. On the final build, all ten focused Android cases passed (two
  viewport measurements, five Stock route tests, equal-snapshot refresh,
  and two predictive-navigation cases). The 5k and 50k measurements again
  requested four initial photos each.
- The four baseline/candidate screenshot captures were byte-identical
  (light, dark 200% text, row and bottom navigation).
- The larger search/filter workflow had a test selector expecting an
  off-screen row to already exist with the keyboard open. The fixture now
  scrolls the lazy container to the row. A subsequent test run hit an
  Espresso window-focus timeout in the filter sheet. A further retry exposed
  another off-screen selector, then a second window-focus timeout. The
  unchanged baseline long workflow passed (132 seconds). The filter modal
  now composes after the list, preserving the original overlay focus order.
  The final build passed all four SearchWorkflow, StockDetailsReview and
  CatalogLookupWorkflow Android tests, including the long light/dark and
  200% text filter workflow, against local demo Auth/Firestore (168 seconds).
- Physical handset performance, actual photo decoding and TalkBack are
  not verified.

The baseline PR has an instrumentation test that originally assumed all
off-screen rows were composed. The follow-up adapts that test to scroll the
lazy container, wait for the 80-product page, and verify the last row's
identity. Historical eager-list results in the baseline note remain intact.
The combined local build passed twelve Android instrumentation cases,
including both adapted benchmark cases and both viewport regression cases.
No existing PR has been edited.

## Final replay on merged develop

The follow-up was replayed onto develop
`d7f6d4ce62464ac50fbd2f0db025b1cc0271d8cd` after #496–500 merged.
On that exact candidate, 208 JVM tests, Debug and instrumentation APK
assembly, lint (0 errors), and 18 actual Android cases passed. Both
benchmark cases and both viewport cases again recorded four initial
thumbnail lookups; the benchmark recorded nine after expanding at the
footer and the viewport cases reached the last newly admitted item with
13 total. The local search/filter workflows, photo identity regression
and predictive navigation checks passed. The emulator log contained a
Nexus Launcher crash during startup before BikePart installation, not a
BikePart crash. This does not test physical-device or production timing.
