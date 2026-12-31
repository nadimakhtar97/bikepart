# Draft and cash checkout warnings

## Why this matters

- An item can drop from three available pieces to one while a draft is waiting.
  BikePart already saves the lower quantity and records the reason, but the
  draft stopped displaying that reason. A cashier could miss the quantity
  change, especially when the item is removed entirely.
- Checkout already calculates whether cash is sufficient. The warning was
  attached to the accessibility field but not drawn below it. A cashier could
  see a red border without knowing what to correct. At 200% text the duplicate
  snackbar also covered the Exact amount button.

## What changed

- A **Stock changed** card above the draft items shows the saved reductions,
  including zero-quantity removals. The card appears only when there is a
  saved notice. It reports past adjustments, not a separate stock balance.
- Existing material form fields show the current cash validation message below
  the input. The same error is available to accessibility services. The
  duplicate snackbar is suppressed only when the cash field is on screen;
  other failures still get their normal message.
- Checkout tests follow the actual Back action and wait for enabled controls.
  The tests still check the original receipt, single deduction and exact cash.
  The simulated out-of-band Room write requires reopening the app to load the
  latest draft before testing the interrupted commit; Back alone did not
  refresh that fixture. Real connected-phone refresh remains separate.
- No stock, price, receipt, permissions, sync, or Room schema rules changed.
  The card is read-only and does not clear or rewrite the stored notice.

This uses the existing shared Material 3 group and field components. Android's
[Compose accessibility guidance](https://developer.android.com/develop/ui/compose/accessibility/semantics#alerts-and-pop-ups)
recommends a polite live region for meaningful status updates; the
[OutlinedTextField API](https://developer.android.com/reference/kotlin/androidx/compose/material3/OutlinedTextField.composable)
provides supporting text under a field. No additional dependency was needed.

## Try it with sample data

1. Create a draft with three pieces of an ₹80 product and one piece of another
   product. Correct the first product's stock to one and the second's to zero.
2. Open the draft. The **Stock changed** card lists both changes, even though
   the second product no longer has a draft line. The saved total is ₹80.
3. Reopen the draft, then choose Checkout. Type ₹79; the cash field explains
   that cash must cover the whole draft total. Tap Exact amount to see ₹80
   and ₹0 change. No sale is saved until completion is confirmed.

## Actual Android screenshots

These are API 37 emulator captures using deliberately extreme, synthetic test
amounts and 200% system text, not real customer transactions.
[Duplicate snackbar (intermediate build)](draft-stock-reduction-notice/checkout-duplicate-snackbar.png)
covered the action; [final inline warning](draft-stock-reduction-notice/checkout-inline-warning.png)
leaves both buttons visible; [Exact amount](draft-stock-reduction-notice/checkout-exact-amount.png)
then fills the entire amount with zero change.

## Verification

- Before the fix, the focused real Android test found one remaining piece and
  ₹80 saved total, but timed out waiting for the saved reduction notice.
- After the fix, API 37 Android + isolated Firebase passed all 13 tests in
  CheckoutWorkflowTest and CartEditorStockUiTest, including cash errors,
  exact cash, large text in both themes, stale-version rejection, durable
  receipt recovery, explicit line removal and stock cap. The stock notice
  test also passed separately in dark mode at 200% text.
- 165 JVM tests passed; Debug app and Android test APK build passed; lint
  passed with no errors. A combined incremental build initially hit a lint/KSP
  generated-file race; separate APK build and lint commands succeeded.
- No physical phone, hosted Firebase, or actual TalkBack listening test ran.
  The cash/stock/receipt business rules were not modified.
