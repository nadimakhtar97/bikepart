# Remove an unavailable product from a cart

If a saved cart had three pieces of a product that was later archived or
deleted, tapping minus tried to save two pieces. BikePart correctly rejects
quantity changes on unavailable products, so the cashier could see a save
error before reaching zero.

An unavailable product now shows its saved quantity and a direct Remove action.
That action sends zero for that product through the existing cart save. The
cart, other products and stock are unchanged. Available products still use
the regular plus/minus control.

To check on a test shop, put three pieces in a saved cart, make the product
unavailable, then reopen the cart and tap Remove once. The product should
disappear after saving; the cart should still exist.

The UI test covers choosing Remove for a three-piece archived or deleted
product. Device execution is still pending. This is a UI-only change; it
doesn't alter checkout, stock, receipt or sync rules.

[Shopify POS cart guidance](https://help.shopify.com/en/manual/sell-in-person/shopify-pos/order-management/edit-remove-item)
likewise distinguishes removing an item from changing its quantity.
