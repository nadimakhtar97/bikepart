# Keep report dates out of regular Sales history

Opening a day from Reports is meant to show that day's receipts. Previously,
opening Sales history later from More or Home could silently reuse that date.
Now the date belongs to the specific screen opened by Reports. A regular Sales
history visit opens without that date filter; Back from a receipt opened from
a report returns to its date-scoped history.

**Try it with sample data:** Create receipts on two different dates. In Reports,
open the day with the newer receipt and check that it lists only that day's
receipt. Open the receipt and press Back; check that the same day is still
selected. Then open **Sales history** from **More** and check that both dates
appear. Repeat from Home, and rotate the phone while on the report's day to
check that the intended date survives recreation.

This changes screen navigation only. It does not change saved receipts, stock,
report calculations, or who has permission to read sales. It uses a separate
[Navigation 3 screen key](https://developer.android.com/guide/navigation/navigation-3/basics)
for the visit that has a date, so the back stack can keep it with that visit.

The JVM test covers distinct routes, serialization of the date, and unchanged
sales permissions. Android CI is the build gate. The end-to-end steps above
have not been run on a device.
