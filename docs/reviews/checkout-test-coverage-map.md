# Review: choose the right checkout regression test

**Before:** The checkout flow listed relevant test files, but did not show which step had already committed when an interruption was simulated.

**After:** The [checkout flow](../agents/flows/cash-checkout.md#which-test-to-rerun) separates cash/UI, pending local checkout, and real Firestore emulator retry coverage. The remaining test for #186 is the window after remote confirmation but before local save.

**How to use it:** When changing cash validation, start with `CheckoutTest` and `CheckoutWorkflowTest`. For interrupted shared checkout, use the listed outbox and Firestore tests and record exactly where the interruption happens. [Android's Room testing guide](https://developer.android.com/training/data-storage/room/testing-db) explains why these database checks run on Android.

**Verification:** Compared the table with the assertions in the five linked test classes. Checked links and Markdown only; none of these tests was run for this change. No checkout, stock, or receipt behavior changed.
