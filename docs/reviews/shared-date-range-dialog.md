# Keep the Reports and Sales history date picker consistent

## What changed and why

Reports and Sales history each had a separate copy of the same full-screen
date-range dialog, including the date conversion, Apply button and Cancel
behavior. A future fix to one copy could leave the other screen behaving
differently.

Both screens now use one shared `ShopDateRangeDialog` built out of the
existing Material 3 date-range picker and BikePart predictive Back dialog.
The screens still own their own filter and the dates still use UTC when
entering or leaving the picker, as described in
[Android's DateRangePickerState reference](https://developer.android.com/reference/kotlin/androidx/compose/material3/DateRangePickerState).
The receipt and report queries still use the device's local calendar days.

The layout, wording, keyboard insets, calendar/text mode switch, and
Apply/Cancel actions are unchanged. No database, permission, stock, amount,
receipt, sync, or report performance change is intended.

## How to try it

1. Open **Reports** with sample data, tap **Date range**, enter 1 January 2026
   and 2 February 2026, and choose **Apply dates**. The range should be shown
   exactly as selected. Apply is unavailable until both dates are valid.
2. Reopen the picker, clear or change a date, and choose **Cancel**. The
   previously applied range must stay unchanged.
3. Open **Sales history** and choose a custom date range. Reopening and
   applying it without edits must retain both endpoints, including when the
   screen was opened from a report day.

## Verification

- Base: `8cfc2e795a9aa8697f8813d06e289792b7a75a95`.
- New [real-screen date range tests](../../app/src/androidTest/java/com/nadim/bikepart/DateRangePresentationTest.kt)
  passed **2/2** on the unchanged UI. The same tests passed after the
  extraction on the disposable API 37 emulator.
- The final combined run passed **19/19** actual emulator tests across
  DateRangePresentationTest, SalesHistoryQueryTest and ReportsQueryTest
  (38.118 seconds), including existing local-day and receipt/report query
  behavior. All **199/199** JVM tests passed; Debug and test APKs built.
  Android lint completed with zero errors (316 warnings, one hint).
- The change does not redesign the screens. No new screenshots, physical
  device, TalkBack, real accounts or hosted deployment were checked.
