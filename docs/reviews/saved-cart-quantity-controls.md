# Review: saved cart controls

**Before:** The guide told staff to tap **Remove line** and look for stock and other carts’ quantities in the cart editor. Those instructions no longer match the editor.

**After:** The guide shows how to add a product, change its quantity with **+** and **−**, remove an available product at zero, and distinguish a saved product total from an unsaved quantity. Removing one product is separate from discarding the cart. This doesn't address unavailable-product removal (#172).

**How to check:** On a test phone, create a cart with two available sample products. Add two pieces of one product, then tap **−** twice and wait for the save. That product should disappear; the other product should still be in the cart and stock should be unchanged. Reopen the [saved-cart guide](../quoted-carts.md) to compare the steps. This scenario was not run on a device for this PR.

**Verification:** Compared labels, interactions, and save states with the cart editor, product picker, and ViewModel on `develop`. Markdown and links only; no app behavior changed.

[Square’s open tickets guide](https://squareup.com/help/us/en/article/5337-use-open-tickets-with-square) is a comparable save-and-resume workflow. The controls and stock rules described here are BikePart’s.
