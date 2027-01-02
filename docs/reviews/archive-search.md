# Searching inactive products in a large shop

On develop at `8cfc2e795a9aa8697f8813d06e289792b7a75a95`, every keystroke
made Compose normalize both the title plus SKU and the same query for each
inactive product. Even opening the list with an empty search paid that cost.

The screen now shows the unfiltered list immediately and prepares normalized
names on a background worker once per snapshot. Typing before it finishes shows
the existing searching message. Replacing the snapshot discards the old index
and its rows. The screen keeps its query, original order, full count, 40-row
pages and product IDs. This follows the [Compose guidance on caching expensive
work](https://developer.android.com/develop/ui/compose/performance/bestpractices)
and uses the picker's snapshot identity check. The picker itself excludes
inactive products and has different search rules.

## Synthetic check

A standalone Kotlin/JVM probe used JDK 25, a 512 MiB heap and ICU4J 76.1.
For IDs 0 through 19,999, title was `Rear brake pad <id>`, SKU was `SYN-<id>`.
Remainders 0 and 1 modulo 4 meant archived and deleted respectively, leaving
10,000 inactive rows. Type each prefix of `syn-1999` in order. Warm up four
sequences per variant and time nine more (72 searches). All eight ordered
results matched. The original filter took 39.74 ms median and 66.84 ms at p95.
With prepared keys, ArchiveSearch.find took 0.18 ms median and 1.01 ms at p95.
Building the keys separately took 41.63 ms median over 11 builds.

These are CPU timings for the Kotlin search expressions on a cloud host.
They exclude Compose layout, photos, scheduling and Android frame timing.
The index costs one extra string per inactive product. Filtering still scans
the prepared keys on the UI thread. Show more still composes all requested
rows, including their location and fitment summaries. No row layout changed.

Run `./gradlew :app:testDebugUnitTest --tests '*ArchiveSearchTest'` for matching
parity. On a synthetic device run `LiveProductLifecycleUiTest` for the route,
including a search past the first page, a refresh and opening the replacement.

## Independent Android verification

The transferred source patch was checked against its SHA-256 and reproduced
Codex's exact source tree. The same JVM measurement was rerun on the Ubuntu
build host: 20.95 ms median before, 0.12 ms after; p95 23.67 ms before,
0.40 ms after. Background preparation took 17.90 ms median. All ordered
results matched. These figures are not Android rendering or end-to-end timing.

On a fresh disposable API 37 emulator the full parameterized
`LiveProductLifecycleUiTest` passed 36/36 cases, including searching beyond
page one, replacing a snapshot and opening the correct refreshed product.
All 200 JVM tests passed without failures or skips. Debug APK and test APK
assembly and lint passed (0 errors, 316 existing warnings, 1 hint). No real
shop, physical phone, hosted Firebase or production release was tested.
