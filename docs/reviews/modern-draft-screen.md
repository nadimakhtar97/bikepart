# A cleaner Draft screen

The existing Draft screen used a tall card for every item, placed item totals
below the quantity controls, and repeated “optional” in each customer field.
At the counter this left less room to review the bill before Checkout.

The approved dark-theme mockup becomes a compact Material 3 layout:

- The draft's real saved/saving/unsaved/error state is visible near the top.
- Items and the committed item/piece count share a row when space allows.
- Each product's name and price sit together; quantity and saved line total
  sit side by side when they fit. At large text or narrow widths they stack.
- Customer label, phone and address share one Optional section, with icons;
  their accessible descriptions explicitly retain “optional”. Suggestions
  and the phone keyboard are unchanged.
- Add items stays a separate extended FAB above Checkout. The pinned footer
  shows the committed amount more prominently; its layout stacks when needed.

The saved line total still reflects the committed cart, not a buffered change.
The status still says “Saved on this phone” only after a successful local save.
The checkout, stock limit, permission, auto-save, retry, reload, phone ownership,
customer suggestion and navigation callbacks are unchanged. No database or
Firebase changes are included. The existing accessibility labels, 48dp targets,
and keyboard-open fallback are retained.

## Review using sample data

Open a draft with one product, then add several more and scroll. Change quantity
and customer details; confirm the committed amount and saved status update only
after the save. Try a stock cap, product overflow removal, and a phone suggestion.
Check light/dark at regular and 200% font size and confirm the Add items and
Checkout controls remain reachable with the keyboard open.

## Verification

`CartDraftPresentationTest` runs the actual CartRoute with synthetic data; the
new test failed on develop because Customer details was absent. It checks the
compact layout, readable grouped fields, save-state accuracy, callbacks and
large-text action accessibility. Existing cart stock, FAB and workflow tests
cover the unchanged actions. See the PR for actual build/device results.

Actual emulator captures from the final UI test: [dark](modern-draft-screen/actual-dark.png),
[light](modern-draft-screen/actual-light.png), and [320dp at 200% text, scrolled to address](modern-draft-screen/actual-dark-200-percent.png).
These are rendered Compose screens with synthetic data, not generated mockups.

The full targeted workflow run initially reported four failures. A comparison
run of the preceding app (develop UI/checkout code and tests byte-identical to
base; #405 only changes separate Product Details tests) reproduced all four:

- `CartWorkflowTest.cartScreensRemainUsableAcrossThemesAndTwoHundredPercentText`
  expected an invalid increment to show a rejection; the current stock cap
  disables Plus instead. The test now asserts the 48dp disabled control, that
  a tap leaves the draft unchanged, and that the committed long amount remains
  readable. This is a test correction, not a runtime behavior change.
- `CheckoutWorkflowTest.cashierFlushesPendingEditsShowsStockReductionAndReopensTheSameReceipt`
  waits for the old stock-change notice.
- `CheckoutWorkflowTest.lostResponseAfterCommitRecoversReceiptBeforeCheckoutAcknowledgement`
  waits for the old Edit draft action.
- `CheckoutWorkflowTest.checkoutAndReceiptsRemainUsableAcrossThemesAndLargeText`
  waits for the old exact-change text.

The three CheckoutWorkflowTest failures are tracked here as baseline failures,
not claimed as passing. Checkout code is untouched. They need an independent
review rather than silently changing checkout behavior to make this UI PR pass.

Final verification: 14/14 focused Compose tests passed, including 320dp and
200% text, stock cap/removal, pinned actions and keyboard. 12/15 actual Activity
workflow cases passed (including the repaired large-text case on rerun); the
three checkout baseline failures above remain. 165 JVM tests, Debug APK,
test APK, and lint passed. All tests used synthetic local data and the API 37
emulator. No hosted Staging or Production data was used.
