# Barcode target search responsiveness

Baseline develop `f57e8dd54cd49565bbd265bb24611ba67d61d7f8`. The barcode link/reassignment picker scanned and formatted all 50,000 products on the Compose main thread and repeatedly looked up visible targets by ID. The change searches the current immutable snapshot/query on a background dispatcher, formats only displayed rows, and disables selection/save while a stale result is being replaced. The existing barcode ownership check, template feature gate, target order and exact case-insensitive title/SKU substring matching remain unchanged.

## Synthetic API 37 emulator measurement

Same 50,000-product fixture and actual Compose interaction, milliseconds. These are sampled debug diagnostics, not physical-device frame benchmarks or hard timing assertions.

| Run | Search field reachable | Initial results | Exact query | Largest sampled main-loop gap |
| --- | ---: | ---: | ---: | ---: |
| Before | 2362 | 2395 | 1207 | 2217 |
| After 1 | 511 | 2161 | 1540 | 1498 |
| After 2 | 447 | 2558 | 1383 | 1929 |
| Final after | 507 | 1912 | 1239 | 1191 |

The field consistently became usable earlier; initial/query timing varied, and substantial emulator stalls still exist. No general latency, zero-jank or physical-device guarantee is made.

## Verification

- Final normal Debug APK/test APK and lint passed; 167 JVM tests, 0 failures/errors/skips.
- Seven actual Android tests passed: the 50k interaction, selection with changed/removed targets and Save guard, existing target readability (including large text), pagination/order and barcode alias behavior.
- Separate synthetic template-enabled build: two actual readability/pagination tests passed, including the optional template target. The normal default leaves that feature disabled.
- Existing `ScanWorkflowTest#scannerAndReceivingRemainUsableAcrossThemesAndLargeText` failed before reaching barcode linking with no Compose hierarchy at `await("Add product")` (line 487). The same failure reproduced independently on untouched baseline develop. It is not counted as passing; investigate that fixture separately.
- No checkout, stock, backend, production, release or hosted data change; physical scanner/phone validation remains pending.
