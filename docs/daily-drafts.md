# Daily draft and sale numbers

## What the cashier sees

Tap **New sale** on Home or Sales to start a draft. In Debug, Staging and Release,
the editor previews the next **Draft** number for this app installation.

- Back on an untouched draft discards the preview. Saving a customer name,
  phone, address or product line for the first time commits the number together
  with the saved draft.
- Two empty editors can preview the same number. The first meaningful save gets
  it; the second receives the next number. Clearing items, discarding a saved
  draft or completing checkout does not reuse its committed number.
- The opening day is determined by the phone clock in India time (Asia/Kolkata),
  not the selected system time zone. Midnight starts a new series. A draft
  opened before midnight stays in its opening day's series even if saved later.
  An incorrect phone clock can affect this label. Returning to an earlier day
  resumes that day's count.

For example, on Monday the first saved draft is **Draft 1**, even if an empty
draft was opened and abandoned first. A fresh draft saved on Tuesday can also
be **Draft 1**. The draft list shows the opening date when available and needed
to distinguish repeated numbers. A completed Draft 1 becomes **Sale 1**.

## Find the right sale

The visible number counts drafts on one installation and one day. It is not a
shop-wide receipt ID. For example, the primary and a secondary phone may each
start a Draft 1 on the same day. Only the primary can complete checkout offline;
a secondary sends a request while online. The primary preserves the originating
draft's number and cashier in the resulting receipt.

1. Open **Sales history** from More.
2. In **Search receipts or customer**, enter **Sale 1** or the earlier **Draft 1**.
   Both can find the same completed receipt.
3. Use the date filter to narrow results, and check the customer, time, items
   and total before selecting a receipt. If no result appears, clear the filters
   or check whether the original phone's pending sale has synced.

Two matching display numbers do not imply duplicate checkout. Similarly, a
pending draft is not a completed sale. If the result of checkout is unclear,
resume the existing request/draft or look for the confirmed receipt; do not
create a second sale just to obtain a different number. See
[Sales history](sales-history.md) and [Cash checkout](cash-checkout.md).

Other POS systems also separate a human-facing receipt reference from a
transaction identity: [Shopify's receipt management guide](https://help.shopify.com/en/manual/sell-in-person/shopify-pos/receipt-management/managing-receipts)
describes receipt numbers with register prefixes. BikePart uses its existing
per-installation daily label instead; it does not add a register prefix or
change its receipt format in order to follow that example.

## How the data is kept

- Room schema 1 has a `draft_numbers` table keyed by cart UUID.
  The combination of installation origin, opening day and committed ordinal
  is unique. A null ordinal is a local preview; absent metadata falls back to
  the lifetime cart number. Committed rows outlive draft deletion so the count
  cannot be accidentally reused.
- Current portable backups use **export format 3** with Room 1 and include
  these durable numbers. Earlier format 1 and 2 test archives are unsupported.
  See [Local backup](local-backup.md#format-3-separate-from-the-room-schema-version).
  Restore checks dates, origins and ordinals. A new installation has its own
  number series; a stale backup cannot recover unsynced changes.
- Optional version-1 `draftDisplay` (for example
  `{"version":1,"day":"2028-02-29","ordinal":"2"}`) accompanies original cart
  identity in the receipt payload. The signed secondary checkout also carries
  this original label. The primary commits using cart identity and stock
  authority, not the daily number. A receipt retry does not create a new sale.
  Readers can fall back to the lifetime cart number when optional historical
  display metadata is missing or not recognized.
- An empty draft preview has no completed receipt or stock deduction. Fresh
  phone setup does not import unfinished carts from other phones. For the
  actual modern checkout and permissions contract, follow
  [Primary checkout](sync/primary-checkout.md) and
  [Fresh phone setup](sync/fresh-phone-setup.md).

## Verify with synthetic data

1. On a sample phone, open an empty draft and go Back; create a draft with a
   customer or item, save, reopen and discard it. Confirm the next committed
   number has not been reused. Test restart and the India-time day boundary.
2. With authorized primary and secondary phones using sample data, start one
   draft on each. Their numbers may match. Disconnect the secondary and
   verify checkout cannot complete; disconnect the primary and verify only
   the primary can perform a permitted offline sale. Reconnect and settle
   pending work. Complete a secondary request while the primary is reachable.
   Confirm the original label, one receipt and one stock deduction. Follow the
   [primary checkout drills](sync/primary-connected-staging-drills.md) before
   any approved hosted test.
3. Start with [DailyDraftTest](../app/src/androidTest/java/com/nadim/bikepart/DailyDraftTest.kt)
   for numbering, rollover and receipt labels, and
   [PrimaryCheckoutLedgerTest](../app/src/androidTest/java/com/nadim/bikepart/PrimaryCheckoutLedgerTest.kt)
   and [PrimaryCheckoutCallableEmulatorTest](../app/src/androidTest/java/com/nadim/bikepart/sync/PrimaryCheckoutCallableEmulatorTest.kt)
   for the primary and secondary request/receipt boundary. Use isolated
   [local emulators](../tools/firestore/README.md) rather than live data.
4. Rehearse a current format 3 backup on a disposable installation. Old
   pre-release archives must be rejected without replacing current data.
   Any test dataset reset, hosted deployment or release requires its own
   separately approved procedure.

This guide documents the current implementation. It does not change the
numbering, backup, checkout, stock or sync code.
