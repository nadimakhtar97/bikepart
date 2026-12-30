# Save, reopen and remove a draft

## Pause and reopen a sale

1. Tap **New sale** on Home or on the **Sales → Drafts** page. Enter a customer
   label, phone or address in the optional **Customer details** section if needed. Tap **Add items**, search or scan a part,
   and tap an available result to add one piece and return to the draft.
2. Use **+** and **−** on the item to adjust its quantity. The plus button
   stops at the available stock. The minus button at one piece removes that
   line. Use the item’s three-dot menu and **Remove product** to remove all its
   pieces at once; other lines and the draft remain.
3. Go **Back** when the customer needs more time. BikePart saves pending
   valid edits before leaving. There is no separate editor save menu. A
   completely untouched new draft disappears; a saved customer-only draft
   stays. Open the draft from **Sales → Drafts** when the customer returns.
4. Check the items, quantities and current selling prices, then use
   **Checkout** when ready. The draft is not a sale until checkout completes.

To cancel an unfinished bill, return to the Drafts list. Use its row’s three-dot
menu, choose **Delete draft**, and confirm **Delete**. For several drafts,
long-press a row, select the others, and use **Delete selected**. Read the
confirmation before deleting. Deleting a draft or removing an item does not
change stock or create a receipt.

**Saved on this phone** means the latest valid edit is saved locally, not that
checkout has completed or that a backup exists. If you see **Changes not saved**,
correct the highlighted input or use **Retry saving draft** when offered. When
another edit conflicts, review both versions before choosing retry or **Reload
saved draft**. Reload replaces your unsaved edits with the saved version.
Back waits for a successful save when changes are pending.

A draft does not reserve stock. For example, with five brake pads available,
two drafts may each contain five pads; their saved total quantities are not ten
reserved pieces. Checkout checks stock again, and only a confirmed sale deducts
it. In a shared shop, only the designated primary phone can sell offline;
other phones must send an online request to the primary. See
[cash checkout](cash-checkout.md) before taking payment.

[Odoo POS 19.0's order workflow](https://www.odoo.com/documentation/19.0/applications/sales/point_of_sale/use.html)
provides a comparable way to return to ongoing orders. BikePart uses its own
same-phone draft workflow and primary checkout authority. Fresh-phone setup
does not restore unfinished drafts from other phones.

## What the draft shows

Each line shows the item, quoted selling price, quantity and line total. When
an edit is not yet saved, the saved total reflects the last committed value.
The draft total uses Indian number grouping and whole rupees. Draft labels are
numbered per day and installation; use the customer and date to tell repeated
labels apart. See [daily draft numbers](daily-drafts.md).

Each new line captures the current selling price in its database transaction.
Changing a product's selling price updates matching lines in unfinished carts.
Quantity edits and additions to an existing line keep its current quote.
Removing a line and adding it again captures the current selling price.
Completed sale snapshots are unchanged by later price edits.

## Persistence and save behavior

The current pre-release Room schema is version 1. See the [schema baseline](../app/schemas/README.md)
for its lifecycle policy and [local backup](local-backup.md) for how to save a
copy of the shop. Earlier schema versions are historical, not supported
migration paths.

Field edits autosave after a 450 ms pause. During a local commit, structural
actions and navigation are disabled. The screen reports unsaved/saving state until commit
and displays saved totals independently of pending input. Returning to the cart
list flushes pending edits first. A rejected draft stays visible; staff can
correct it, retry, or explicitly reload the saved cart. Edits not yet acknowledged
as saved can be lost if the process is terminated before commit.
The input session and raw field text stay in place through successful autosaves,
so the keyboard remains open and a pause after a space does not join words.
The committed customer label is trimmed; reloading or reopening shows that saved
form. Cart autosave deliberately buffers further text input during a commit,
adapting the ordinary explicit-save form pattern so typing is not dropped and
the keyboard session stays alive. Once the captured draft commits, any newer
draft is saved against that exact committed version before navigation proceeds.
An intervening writer's version is rejected rather than silently rebased.

Every changed cart edit, creation, discard and catalog price change advances the
business revision atomically. Repricing a line also advances its cart's edit
version. Cart edits advance a per-cart edit version.
Saving or discarding with an old version fails without overwriting current work.
An unchanged save writes nothing. A discarded cart cannot be recreated by an
old draft. The ViewModel's `flushCart` is the save barrier for navigation and the
checkout entry point.

Quantities accept positive ASCII whole numbers within signed 64-bit bounds.
Line multiplication, cart-total addition, quantity addition, numbering and
version advances are checked. Invalid input and overflow retain the previously
saved cart and stock. Other-cart demand uses an exact arbitrary-precision sum
because independent valid carts can together exceed one 64-bit quantity.

## Historical implementation verification

The original November 2026 checks below describe the earlier cart UI and
pre-release schemas. They are historical evidence, not current acceptance
results. Today, start with [CartEditorMenuRemovalWorkflowTest](../app/src/androidTest/java/com/nadim/bikepart/CartEditorMenuRemovalWorkflowTest.kt),
[CartStockCapStaffWorkflowTest](../app/src/androidTest/java/com/nadim/bikepart/CartStockCapStaffWorkflowTest.kt),
and [CartWorkflowTest](../app/src/androidTest/java/com/nadim/bikepart/CartWorkflowTest.kt).

The tests use the public `Shop` boundary and actual app UI with file-backed Room;
there are no mocked cart repositories. `CartsTest` covers all-cart repricing,
removal/re-add, reopening, competing demand, numbering, stale/concurrent writes,
invalid inputs, quantity/total overflow and transaction interruption. Revision
failures are injected at the SQLite storage boundary, with durable outcomes
checked through `Shop` after reopening.

`CartWorkflowTest` covers customer labels, manual search/selection, editable
quantities, cart-list switching, no reservation, repricing after catalog price
changes, activity recreation and fresh activity launch, stale-edit
rejection/reload, removal/re-add and discard. It also captures actual app
screens in Light/Dark at normal and 200% system text, including long product and
customer names, maximum whole-rupee totals, empty carts and validation with the
keyboard open. Product-specific accessibility descriptions accompany concise
quantity/removal labels to avoid long floating labels at large text sizes.
The cashier workflow holds the actual SQLite writer lock to verify that text
entered during a pending commit is buffered, saved and retained through an
immediate return to the cart list.

Historical fixtures exercise upgrades from schemas 1–8, preserving catalog,
stock, history, settings and business revisions, with SQLite integrity and
foreign-key checks. Schema 2–8 fixtures additionally create and reopen a quoted
cart after migration.

Physical-phone and TalkBack listening checks have not been performed. Theme
tokens are inherited unchanged from the approved Now in Android adaptation;
the cart screens reuse grouped surfaces, stock rows and shared button patterns.

The existing stock-correction workflow's click helper now waits for the target
to be visible after scrolling, before its unchanged visibility assertion and
semantic click. The prior immediate assertion could run while keyboard insets
were still changing after quantity entry. The wait remains bounded at five
seconds; persistently missing or hidden controls still fail.

## Results — 2026-11-11

- Full instrumentation run: 63 tests, 61 passed initially. The existing search
  filter workflow passed an unchanged focused rerun. The stock-correction
  workflow reproduced the keyboard-viewport timing failure and passed after the
  bounded visibility wait described above. No product behavior changed for
  either existing workflow.
- Final focused runs: both cart UI workflows, four cart persistence tests and
  all eight historical-schema migration tests passed. These include buffered
  typing under an actual SQLite writer lock, exact committed-version chaining,
  stale edits, retained quotes, interruption rollback and unchanged stock.
- Two unit tests passed. Android lint completed with zero errors and 12 warnings.
  Theme validation passed all 94 checks, with minimum normal-text contrast 4.55:1.
- Actual Light/Dark app screenshots at normal and 200% text were inspected,
  including long names, maximum totals, empty carts and keyboard-open errors.
  The keyboard remains open and the quantity label/remove button no longer
  overlap or clip at large text.
- External restart: created `RestartBolt` and `Cart 1` through the app UI, saved
  customer `RestartCheck` and two pieces quoted at ₹80, then ran
  `adb shell am force-stop com.nadim.bikepart`. PID 28638 disappeared; launching
  `com.nadim.bikepart/.MainActivity` created PID 29325. Reopening the cart showed
  identical application UI content: customer, permanent SKU, quantity 2,
  quote ₹80, total ₹160 and on-hand stock 0. The cart was then discarded through
  its confirmation dialog and the empty cart list verified. Local before/after
  layout evidence is in `.scratch/carts-visual/`.
- Standards and spec reviews found no remaining material issues after fixes.

The complete instrumentation suite was not rerun after the focused fixes; the
initial full report and the final focused results are recorded separately.
