# Review: find stock and set low-stock alerts

## What changed

The [counter guide](../search-stock-health.md) now uses the labels and controls
that are already in BikePart. The old guide said Filters and described clearing
the low-stock alert with zero. That could mislead a cashier: the current minimum
is one piece, and zero or blank resets to one. Product Details now keeps the
alert compact until an authorized editor taps its row. The guide also explains
sorting all matches before loading the next 40 and keeping the active search
when returning from details. The older measurement and migration evidence is
explicitly historical, not a statement about the current build.

## Try it with sample data

1. Open Stock, type a part name, then choose **Sort: Catalog order** and
   **Fewest pieces first**. Tap **More filters**, set a category and location,
   and tap **Show results**. The active filter summary shows both.
2. Open a matching part with 2 pieces. If authorized, expand **Low-stock alert**
   and save a threshold of 3. The part is Low stock.
3. Clear that field and save again. The threshold is 1 piece; the part is In
   stock again. Stock quantity is still 2. Return to Stock: your search, sort
   and filters remain. See the separate [stock correction guide](../stock-corrections-validation.md)
   if the actual physical quantity needs changing.

## Verification and limits

Compared the instructions with current `StockSearch.kt`, `StockThreshold.kt`,
Android string resources, `SearchWorkflowTest` and the current
[Room lifecycle policy](../../app/schemas/README.md). The already merged
[Product Details verification](product-details-mock-parity.md) records the
actual authenticated API 37 search/filter/threshold workflow across themes and
font sizes; this docs-only change does not rerun it or alter application code.
Checked relative document links and whitespace. No device or Firebase deployment
was needed for this documentation update.

The [Odoo 19 stock report](https://www.odoo.com/documentation/19.0/applications/inventory_and_mrp/inventory/warehouses_storage/reporting/stock.html)
provides a useful comparison for narrowing stock lists. BikePart retains its
existing local-catalog filters, sort, and stock-health behavior; no external
code, assets, or forecasting features were imported.
