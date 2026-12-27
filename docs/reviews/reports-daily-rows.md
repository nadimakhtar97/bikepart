# Load daily report rows as you scroll

A report with a sale in its date range used to put all its daily totals into one big row group. Android had to lay out the whole group even when only a few days were on screen. Now each date is its own row in the scrolling list, like the Stock rows below. The order, amounts, zero-sale days, and tap-to-open receipts stay the same.

This is only the screen part of [#158](https://github.com/nadimakhtar97/bikepart/issues/158). The database still calculates totals for each day. No speed improvement is claimed until a before/after device measurement.

## Try it with sample data

1. In a sample shop, record two sales on different days. Open More → Reports and select a custom range with at least one zero-sale day.
2. Scroll from the Daily totals heading to the end of the dates. Verify zero-sale days still appear and tapping a date opens only that day's receipts.
3. Repeat with a full-year range and large phone text. Record initial load and scrolling separately, since this change only affects how the list is drawn.

## Verification

Source and diff reviewed. The Reports device test checks that today's row has its own scroll key. PR checks compile the test APK, but this test and visual/device checks have not been run as part of this change.

Reference: [Android's Compose lazy list guide](https://developer.android.com/develop/ui/compose/lists), including the guidance on not emitting multiple items in one item slot.
