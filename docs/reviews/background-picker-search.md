# Keep the cart and manual catalog pickers responsive

## Problem

Preparing text and numeric search fields for 50,000 items took seconds. Both
the Add items picker and manual scanner/catalog picker used `remember` to do
the preparation and every search directly on the UI thread. A cashier could
not type or navigate during that time.

## Change

Both real picker composables now use one shared background preparation/search
helper. Existing search terms, exact SKU and numeric matching, availability,
30-item page size, one-tap draft add, stock/contact permissions and scanner
callbacks are unchanged. While work is in progress, the field remains usable
and the UI says **Searching products…**, not “No matching products”.
Only results for the exact current snapshot and query are selectable. A new
snapshot (even equal data in another instance) and new text invalidate older
results immediately. A busy picker still blocks selection.

## Same-workload before and after

Actual API37 `bikepart-phone` disposable emulator, Debug APK, real
`CartProductPicker` and `ScanManualPicker` composables, same synthetic
50,000-product fixture used in the [catalog measurement](large-catalog-search-measurement.md).
The instrumentation opens the picker, waits for the initial result, enters the
exact last SKU, verifies selected product ID, changes the snapshot and
verifies the replacement label and ID. A 16 ms Handler pulse samples the
longest main-looper gap during each run. This measures main-looper
responsiveness, not frame-rendering percentiles.

| Metric | Cart before | Cart after | Manual before | Manual after |
| --- | ---: | ---: | ---: | ---: |
| Search field reachable (ms) | 9,806 | 251 | 4,394 | 160 |
| Initial results visible (ms) | 9,873 | 4,709 | 4,440 | 3,828 |
| Exact query result (ms) | 1,264 | 856 | 1,105 | 782 |
| Maximum sampled main-looper gap (ms) | 7,982 | 855 | 8,413 | 627 |

An earlier after run measured 1,035/668 ms max gaps for cart/manual, consistent
with the direction of improvement. These are observed Debug emulator
samples, not a production timing target; initial full results can still take
seconds and CPU work is not made instant by moving it. Real-device
frame/ANR/memory profiling and large Room/catalog-loading measurement remain
separate.

## Try and verify

Run the synthetic Debug setup from SETUP.md and on an authorized disposable
emulator run the two instrumentation classes:

```sh
adb shell am instrument -w -r -e class com.nadim.bikepart.LargePickerResponsivenessTest,com.nadim.bikepart.PickerSearchStateTest com.nadim.bikepart.debug.test/com.nadim.bikepart.ShopTestRunner
adb logcat -d -s LargePickerResponsiveness:I
```

The equal-snapshot regression timed out when the effect key was temporarily
changed to structural equality in the disposable checkout. The corrected
referential key passed, and the full real instrumentation matrix passed
47/47 including ProductMetadataVisibilityTest across light/dark and large
font and the two actual picker flows; app and test APK and JVM checks pass.
No real shop or hosted services used.
