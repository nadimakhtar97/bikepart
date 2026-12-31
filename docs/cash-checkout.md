# Cash checkout and durable receipts

Open a nonempty cart and choose Checkout. Entry uses the existing draft save
barrier, then retains the reviewed edit version through activity recreation.
Whole-rupee cash is required; Exact amount fills the cart total and Change is
calculated with checked integer arithmetic. Cash below the total, invalid input
and overflow leave the saved cart intact. Zero-priced lines remain valid.

In a shared shop, the designated primary checks every line against its verified stock in one Room transaction. Other online phones send a request to it and wait for the confirmed receipt. Only the primary can sell while actually offline; pending access verification is not offline permission.
Any shortage lists requested and available quantities and saves no sale or
deduction. Edit cart explicitly reloads the saved cart for correction. A stale
cart version is rejected, including edits made while checkout is displayed.
Edits and repeated completion taps are disabled during the pending save.

One transaction saves the receipt and line snapshots, cash/change, signed stock
movements and before/after balances, completes the cart and advances the business
revision. The cart identity uniquely identifies its sale: a retry first returns
the original receipt, even with an old edit version, changed stock or malformed
retry tender. Catalog changes cannot rewrite receipt title, SKU, description,
category, fitment or quoted prices. Required catalog-field improvements do not
block sales of existing stock.

Before commit, an interruption leaves the entire unfinished cart recoverable.
After commit, reopening by cart identity returns the same receipt. A saved cart
or checkout route automatically shows its receipt if that cart has completed.
After a fresh app launch, a cashier with history access can use
More → Sales history to open the durable local receipt.
See [the sales history guide](sales-history.md) for receipt search and date totals.
Product details also show sale stock history with quantities and balances.
Sale confirmation describes local persistence independently of future backup
and printing capabilities. The receipt is a cash-sale record; physical receipt
printing and backup integration are separate tickets.

## If stock changes while a draft is waiting

An unfinished draft does not reserve stock. If the available pieces decrease,
BikePart may already have reduced the saved quantity or removed an item that
reached zero. Reopen the draft and check the **Stock changed** card above the
items. It lists the recorded quantity reductions, including items that are no
longer in the draft. Review the current items and total before accepting cash.
The notice is informational; it does not deduct stock, complete a sale, or
change the primary-phone rules.

## Take cash at the counter

1. Open the saved cart and tap **Checkout**. Review the products, quantities
   and cart total before accepting cash.
2. Enter what the customer handed you in **Cash received (₹)**, using whole
   rupees. If they paid exactly, tap **Exact amount** to fill the total.
   For an ₹80 sale, entering ₹100 shows **Change: ₹20**. Entering ₹79 shows a
   warning next to the cash field before you finish. Correct the amount or ask
   for the rest.
3. Tap **Complete cash sale** once. Entering a number or seeing the change
   does not complete the sale. On the primary, wait for **Receipt saved on
   this phone**. On an online secondary, this same button submits a request
   to the primary; wait for the confirmed receipt. See the messages below.

### On a secondary phone: did the sale actually finish?

For example, there is one brake pad left. Two authorized secondary phones
request it. Only the primary can commit the stock deduction. One request may
succeed and the other be rejected; the second cashier must not treat a
waiting request or a cash amount as a receipt. If cash has already changed hands,
keep track of it until the original request is resolved; do not take payment or
hand over the same goods again just because the screen is waiting.

| Checkout message | What to do |
| --- | --- |
| **Sending checkout request** | Keep the original draft/request. A submission may still be in flight or its result being checked. |
| **Waiting for primary phone** | Reconnect or wake the primary if needed. The cashier can leave and reopen the same draft. There is no completed sale here yet. |
| **Primary phone is processing** | The primary claimed the request; wait. Do not attempt to cancel or create another sale for the same customer. |
| **Recovering confirmed receipt** | The primary result is confirmed; this phone is retrieving/applying the original receipt. Wait for it rather than recharging the customer. |
| **Receipt saved on this phone** | The receipt has been saved here. Verify its items, cash and change. A primary's offline receipt may still need to sync to other phones. |
| **Sale not completed** | Read the reason, such as stock shortage or invalid permission. Review the cart before a new attempt. |
| **Request cancelled** | The request did not complete a sale. Review the cart and physical payment before trying again. |
| **Cart already sold** | No additional sale was created here. Check the original receipt with the authorized cashier; do not sell the same cart again. |
| **Review lost-phone outcome** | The old primary may have sold without syncing. The draft stays locked. Review payment and physical goods with the Admin. Follow the [primary recovery guide](sync/primary-checkout.md#phone-replacement-and-loss), not another checkout. |
| **Reviewed and closed without receipt** | The unknown outcome was manually reviewed. This is a closed cart, not a receipt or a stock deduction. |

**Cancel request** is available only if the request is still unsent or known
pending and the required access is verified when remote cancellation is
needed. Wait for the cancellation result. Back from Checkout does not cancel
the request; reopen the same draft to see its current result. You can also
inspect **More → Sync status → Checkout & inventory requests** if authorized.

If a secondary is offline, BikePart displays **Only the selected primary
phone can complete an offline sale. Connect and try again.** Keep the draft.
If it says **Access is being verified. Wait before submitting checkout.**,
wait for verification, even if the internet is working. Neither case grants
another phone the ability to sell offline.

For the full one-writer design, including a primary phone running offline,
see [Checkout: one shop, one stock authority](sync/primary-checkout.md) and
[the Sync status guide](sync/live-sync-explainer.md#using-sync-status-day-to-day).
Do not clear app data or reinstall to resolve a pending sale.

### Optional WhatsApp receipt

- If the customer agreed, select **Open WhatsApp receipt after sale** at checkout
  when the option is available. In the shared primary runtime it is offered
  on the primary only; a secondary receiving a confirmed receipt does not
  automatically open WhatsApp.
  The saved phone must be a valid-format Indian mobile number or explicitly
  international number (starting with +). The checkbox is off by default. After
  a freshly completed sale, BikePart opens the WhatsApp or WhatsApp Business
  text composer addressed to that number. Check the recipient and tap **Send**
  yourself. BikePart does not send messages automatically or claim delivery.
- With access to the saved receipt, you can manually open the text again or select
  **Share receipt image in WhatsApp**. The receiving app lets you choose the
  customer; confirm the recipient yourself and tap Send. If WhatsApp is missing,
  an explicit alternative image-share chooser is available. The image is made
  from the full recorded receipt, not a screenshot. An oversized receipt cannot
  be shared as a partial image.
- A failed, unavailable, recovered or offline share attempt never cancels or
  repeats the cash sale. Keep the saved receipt and use its manual actions if
  needed. Clicking [WhatsApp's official click-to-chat link](https://faq.whatsapp.com/5913398998672934)
  prefills text, not an image attachment.

### If checkout stops

- **Not enough stock:** follow the stock message, return to the cart and fix
  the quantity or item. Review the new total before taking payment. An
  unfinished cart does not hold stock.
- **The screen closed or the result is unclear:** check **More → Sales history**
  and [look up the existing receipt](sales-history.md). If you find it, don't
  ring up the sale again. If you don't find it, reopen the original saved cart
  if available. If you still can't tell whether the sale completed, reconcile
  the payment before starting another cart. In a shared shop, a local receipt
  may not be visible on another phone yet.

[Shopify POS](https://help.shopify.com/en/manual/sell-in-person/shopify-pos/payment-management/cash-payments)
also displays change from the cash entered. [Square's pending payments guide](https://squareup.com/help/us/en/article/8551-view-offline-payments)
likewise distinguishes pending transactions from confirmed history. BikePart is
a cash POS with a primary stock authority, not an offline card payment
processor; these references are workflow comparisons, not equivalent protocols.

## Historical implementation verification (Ticket 11)

The original November validation below predates the strict primary-only runtime.
For current request/recovery integration evidence, see the [pending checkout UI review](reviews/primary-checkout-pending-ui.md)
and [confirmed secondary receipt review](reviews/primary-checkout-secondary-receipt.md).

For a real-phone smoke test with sample data, use the
[single-phone pilot checklist](reviews/single-phone-pilot-check.md).

`CheckoutTest` exercises the public Shop boundary with file-backed Room: retained
quotes, tender/change, invalid and overflowing cash, stale versions, empty carts,
all-line shortages, explicit correction, zero-price goods, maximum tender,
competing carts for the last piece, immutable history and retry after reopening.
SQLite failure triggers interrupt line insertion, balance updates, cart completion
and revision writes; revision overflow is also checked. Each rejected transaction
is reopened and compared with the full pre-checkout state. Lost-response recovery
closes/reopens storage after a successful checkout and retries its original cart
identity. Concurrent same-cart retries return the same sale. Sale movements
reconcile with opening stock, corrections and the resulting balance.

`CheckoutWorkflowTest` uses actual app UI and Room storage for the cashier flow,
save-barrier entry, insufficient tender, exact amount, shortages, explicit cart
editing, change, durable receipt navigation, activity recreation and fresh launch
after catalog changes. A deterministic lost-response check uses the existing
ViewModel write boundary to throw immediately after the real checkout commits,
before state refresh or its success callback. The app recovers the receipt from
observable committed state and does not show a generic save failure on that
receipt. Its visual workflow captures Light/Dark at normal and
200% system text, long titles/customer labels, maximum totals and keyboard-open
validation. Shared Material typography, colors, spacing, grouped surfaces and
buttons follow the existing Now in Android adaptation; inherited design decisions
and theme tokens are unchanged.

Physical-phone and TalkBack listening checks have not been performed.

## Standards

Review against starting commit `d26294a` found one documented issue: the initial
sales-history empty state omitted its bundled icon. It now uses `ShopEmptyState`.
No documented violations remain. Duplicate whole-number parsing and repeated
route strings were nonblocking heuristic observations consistent with existing
patterns; broader parser/navigation refactoring is deferred.

## Spec

Review found one validation gap: reopening after a successful checkout did not
deterministically interrupt the commit-to-acknowledgement window. The new app
write-boundary failure test covers that window. No missing checkout behavior,
unasked scope or incorrect transaction/retry behavior remained in the follow-up
review.

Review totals: Standards — one violation fixed, two nonblocking observations;
Spec — one validation gap fixed. Neither axis has an outstanding material finding.

## Results — 2026-11-11

- Full instrumentation run: 71 tests, zero failures/errors/skips, including all
  nine historical-schema migrations and five checkout persistence tests. This
  run preceded the final review fixes and lost-response UI test.
- Final checkout UI run after review fixes: all three tests passed, including
  deterministic failure after commit/before acknowledgement, stale-cart rejection
  after recreation, retry/reopen recovery and the repeated visual workflow.
- Two unit tests passed. Android lint passed with zero errors and 12 warnings.
  Kotlin app and instrumentation-test compilation passed after review fixes.
- All 94 theme contrast checks passed; minimum normal-text contrast was 4.55:1.
- Actual checkout and receipt screenshots were inspected in Light/Dark at
  normal and 200% system text, including maximum totals, long names and
  keyboard-open validation. Local screenshots are in `.scratch/checkout-visual/`.

The full suite was run once; final review changes were verified by the complete
checkout UI class and Kotlin compilation rather than a second full suite run.
