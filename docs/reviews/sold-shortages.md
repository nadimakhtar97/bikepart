# Find shortages with recent sales

Open More → Reports and scroll to Inventory. The list starts with all current
shortages. Select **Sold in this period** to see only products that sold at
least one piece during the report dates. For example, if a cable sold yesterday
and has no stock left, it appears with **Last 7 days** selected even if it
didn't sell today.

The count below the filter shows how many products match. The two Stock
shortcuts always show the full current counts and open the same Stock lists.
Turn the filter off to see every shortage again. If nothing matches, **Show all
shortages** also clears the filter without changing the dates. When there are
no current shortages, Inventory still says **Nothing to restock**.

The threshold flags products for review. It doesn't specify a purchase quantity.
The filter uses sales already loaded in the report and works offline. It sends
no orders and changes no products, stock, receipts or access rights.

## Review checks

- With one unsold shortage and one sold yesterday, switch from Today to Last 7
  days while filtered. Expect zero matches, then one, with both Stock totals unchanged.
- Clear the filter and check the original order, with out-of-stock products first.
- Check readable labels and row details with large text, in light and dark themes.
- Run ReportsTest and ReportsQueryTest with synthetic data.

## Independent verification

The exact Codex source tree was replayed on Ubuntu. Debug and test APKs built,
200 JVM tests passed, and 18 actual Android API 37 Reports/Sales History tests
passed, including the new date/filter check. Lint reported zero errors
(316 warnings and one hint); 121 core documentation links passed. Synthetic
APKSim screenshots cover filter off/on, zero matches, and dark 150% text.
Physical-device and TalkBack testing were not performed.

The [Odoo 20.0 manual replenishment guidance](https://www.odoo.com/documentation/20.0/applications/inventory_and_mrp/inventory/warehouses_storage/replenishment/reordering_rules.html)
separates shortage discovery from ordering quantities. BikePart keeps this
smaller, offline-first step: filter shortages by recorded sales without
creating a purchase or guessing the quantity.
