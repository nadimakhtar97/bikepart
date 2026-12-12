# Reports counter guide

Reports (More → Reports) is a read-only, offline summary of this phone's local
shop data: sales totals for a chosen date range, the receipts behind them, and a
restock watchlist of products that are currently low or out of stock. It uses the
same `ReadSales` permission as [Sales History](../sales-history.md) — an Owner
without that grant sees no Reports entry, exactly as with Sales History. Nothing
on this screen writes stock, receipts, or sync state.

## What each number means

| Number on screen | Plain meaning | Source |
|---|---|---|
| Sales amount | Sum of completed cash-sale totals in the chosen range | `sales.totalRupees`, charged at checkout |
| Receipts | How many completed sales in the range | Count of `sales` rows in range |
| Units sold | Pieces sold in the range | `sale_lines.quantity` on those receipts |
| Average sale | Sales amount ÷ receipts, in whole rupees, rounded half-up | Derived; shows **Not available** when there are 0 receipts (never ₹0 for "no data") |
| Daily totals | The same three numbers per calendar day | Same sources, per day in device timezone |
| Best-selling products | Top 5 by units or by amount (toggle) | Receipt snapshot lines: amount = pieces × price **at time of sale** |
| Categories | Top 10 by amount | Receipt snapshot category **name at time of sale** |
| Low stock / Out of stock counts | Active products at/below their threshold, or at zero — **right now** | Current stock (`balances`) vs `products.lowStockThreshold`; zero is always out of stock |
| Now: N pieces (restock rows) | Current on-hand count | `balances.quantity`; carts never reserve stock |
| Sold / Arrived / Corrections (restock rows) | Recorded movements **in the chosen range** for that product | Sold: receipt lines. Arrived: `stock_arrivals`. Corrections: net `movement` (a no-change count records 0 net but still counts as a record) |

Rules worth knowing:

- **Dates** are calendar days in this phone's timezone, start-inclusive and
  end-exclusive at midnight. Presets: Today (default), Last 7 days (today plus
  the previous 6), This month (1st to today), or a custom range. Reset returns
  to Today.
- **₹0 means observed zero.** An empty range shows ₹0 with 0 receipts and an
  explicit "No sales in this period" empty state; the average then reads
  "Not available" instead of pretending to divide by zero.
- **Past reports never change when the catalog changes.** Prices, titles, and
  category names on old sales come from the receipt snapshot taken at checkout,
  not from today's product record. Renaming a category therefore creates a
  second bucket in old ranges — that is correct history, not a bug.
- **"Now" never moves with the date range.** Inventory counts are always the
  current projection. Changing Today → Last 7 days changes sales and movement
  numbers only; the restock list itself is identical. Tapping a restock row
  opens the product; tapping a daily row opens that day's receipts in Sales
  History; tapping the low/out summary rows opens Stock pre-filtered.

## Limits (read before reconciling cash)

- Totals cover sales **recorded in this phone's local database** — including
  sales synced in from other phones once applied, and offline sales created on
  this phone. A sale that exists only on another phone/server and has not
  synced here yet is not counted. The caption under the tiles says so, and the
  "Sales history on this phone starts …" line marks the earliest local record.
- Movements are **recorded events inside the range**, shown separately. There
  is no "stock on date X" reconstruction and no margin/profit figure: the app
  does not record the cost of a piece at the moment it was sold, so margin
  would be invention. See the backlog below.
- Best-seller and category rows are snapshots: a product edited mid-range
  appears under its latest snapshot title with amounts from all its snapshot
  prices.

## Verify in a sample shop (synthetic data only)

1. Complete two cash sales today (e.g. ₹250 for Asha, ₹400 for another
   customer). Open More → Reports (Today) and More → Sales history (Today):
   both must show 2 receipts totaling ₹650. In Reports, tap the Today row to
   land on the same two receipts in Sales History.
2. Search Sales History for **Asha**: its filtered total is ₹250. Reports has
   no search by design; its range total remains the unfiltered ₹650 — the two
   screens answer different questions and must not be "reconciled" against a
   searched filter.
3. Set a product's threshold to its exact on-hand count: it must appear under
   Low stock in Reports (at-threshold counts as low). Sell it to zero: it moves
   to Out of stock. Now: counts stay the same whichever date preset you pick.
4. Change a sold product's price and title, then re-open Reports for the sale's
   date: amount, title, and category are unchanged.

## Checks run for this change

- JVM: `:app:testDebugUnitTest` — passed (includes new `ReportsTest` range /
  average / merge math and the `ReadSales` gate test in `ShopPermissionsTest`).
- Lint + debug build: `:app:lintDebug :app:assembleDebug` — passed.
- Instrumented on emulator `bikepart-phone` (API 16 image, synthetic in-memory
  fixtures): `ReportsQueryTest` 12/12 passed (reconciliation with Sales
  History totals, midnight boundaries, catalog-edit invariance, overflow with
  55 × Long.MAX_VALUE receipts, threshold edges, movement signs including a
  no-change correction, and a Compose smoke test rendering the route);
  `SalesHistoryQueryTest` 2/2 passed (no seeding regression).
- Manual on the same emulator: the debug fixture build cannot sign in (no live
  Firebase project), so the authenticated Reports flow could not be tapped
  through by hand. What was verified on-device: dark appearance and 200% font
  scale render without clipping on the sign-in gate. **Still needed before
  relying on it at a counter:** one manual pass with a real test account —
  Today cross-check vs Sales History, day-tap seeding, restock-tap to Detail,
  airplane mode, TalkBack at 200% text. The instrumented tests above cover the
  data and rendering paths; they do not replace that pass.
- Note: `UpdateProgressAccessibilityTest.kt` does not compile on unmodified
  `develop` (`Unresolved reference 'assert'`) — pre-existing, unrelated to this
  change; instrumented runs above excluded that file temporarily and restored it.

## Backlog (deliberately not in this release)

Period comparisons against the previous range; CSV export; slow-moving stock
(last-sold date); reorder quantities (needs lead-time/target fields that are
not recorded today); margin (needs a cost snapshot at checkout — a schema +
sync change); historical stock-at-date reconstruction; charts (lists stay the
accessible source of truth); faster per-day aggregation for multi-year ranges.
