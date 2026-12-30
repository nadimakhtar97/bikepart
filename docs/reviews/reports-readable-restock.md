# Readable restock reports

## Problem
The restock list includes current quantity, threshold, shelf, fitment and sales/arrival/correction counts. The shared list row defaults to two supporting lines, hiding the rest behind an ellipsis, particularly with large system text.

## Change
Use the existing Material 3 row's wrap-text option for the restock row only. This keeps all the information readable and the existing product link, stock chip, report values and lazy list behavior unchanged. Android explains the two-line truncation behavior in its [Compose text layout guide](https://developer.android.com/develop/ui/compose/text/configure-layout).

## Verify
Open Reports with a synthetic low-stock item, scroll to restock, and increase text size. All quantities and movement details must remain readable. The new actual API37 test failed on the old row's text overflow and passed after wrapping; all 13 ReportsQueryTest tests passed. Debug APK, test APK, lint, and 164 JVM tests passed. No physical device or connected Staging test was performed.
