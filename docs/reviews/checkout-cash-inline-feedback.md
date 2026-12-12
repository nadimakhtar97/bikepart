# Show when cash is short before saving the sale

On a ₹80 cart, entering ₹79 used to leave a generic change prompt until the
cashier tapped **Complete cash sale**. Now the cash field explains the issue
right away. When the cashier enters enough cash, the error clears and BikePart
shows the change. The sale button and its existing checks are unchanged.

## Try it

On a test phone, add an ₹80 item to a cart and enter ₹79 in **Cash received**.
Before tapping Complete cash sale, check for the message beneath the field.
Tap **Exact amount** and check that the error clears and change shows ₹0.
Then enter ₹100 and check that change shows ₹20. Try with large text and
TalkBack. The sale should not exist until you deliberately complete it.

The existing checkout device test now checks the early message and confirms
no receipt is created for short cash. Source and diff whitespace were checked.
The PR workflow covers build, lint and JVM tests. The checkout device test,
TalkBack and the rendered layout were not checked locally.

Reference: [Android's Material 3 text field guidance](https://developer.android.com/reference/kotlin/androidx/compose/material3/TextField.composable).
