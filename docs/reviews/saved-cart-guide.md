# Review the saved-cart guide

The [saved-cart steps](../quoted-carts.md#pause-and-reopen-a-sale) explain where
to park and reopen an unfinished sale, what to do when an edit is not saved,
and why a cart does not hold stock. This PR does not change the app.

In a sample shop, add one of the last pieces of a part to a cart. Use
**Save and return to carts**, then put the same piece in a second cart.
Open the first cart again and check its quantity and total. Remove its line
and confirm the stock balance is unchanged. Expect stock to change only when
a sale completes.

Checked the menu labels, save and removal callbacks, stock behavior, relative
links, and whitespace against the targeted source. No device or checkout test
was run for this documentation-only change.
