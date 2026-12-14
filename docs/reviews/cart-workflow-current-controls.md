# Test the cart controls staff use today

The cart workflow test looked for a Details button and quantity arrows that
aren't on the current screen. It now reads the stock details directly, edits
the **Pieces** field to change quantity, and checks the **Remove line** action.
It still tests that entering zero removes a line separately. The app itself
is unchanged.

On an isolated test phone, add two pieces priced at ₹80 each. Change the count
to 4, then 3; the saved totals should be ₹320, then ₹240. Remove the line and
check that the cart is empty without taking anything out of stock.

Checked the test against the current cart screen and its [Compose semantics](https://developer.android.com/develop/ui/compose/testing/apis).
CI can compile the Android test APK. The device workflow has not been run here.
