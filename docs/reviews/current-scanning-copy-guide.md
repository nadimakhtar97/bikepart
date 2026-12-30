# Scan, copy and link the right product

The old counter guides pointed to Add products, Add to cart, a scanner inside
New product, and the now-disabled Product templates menu. Those instructions
no longer match the app. They also treated a saved stock arrival as though it
were always immediately confirmed on every phone.

The revised guides now explain [scanning](../contextual-offline-scanning.md),
[copying catalog details](../templates-and-copying-validation.md) and [supplier
barcode links](../barcode-aliases.md), with the actual labels and permission
boundaries. The New product form's own save steps link to the approved current
design. Old validation remains explicitly historical, not evidence for the
current app.

Try it with synthetic goods: open Stock, scan one active product, and choose
Open existing. Copy its catalog details using the three-dot menu. Enter a
different opening quantity; verify the original product stays unchanged after
confirmation. Scan its supplier barcode in a draft and confirm the quantity
without deducting stock. An old template code should display a disabled message,
not create a part. On a secondary phone, an arrival waiting for primary
confirmation is not a second stock movement.

Compare [Shopify POS's documented product scanning flow](https://help.shopify.com/en/manual/sell-in-person/shopify-pos/inventory-management/searching-for-products):
scanning in checkout versus product search can have different results. BikePart
keeps explicit quantity confirmation for its shared product labels and routes
stock changes through the selected primary. No other app's code or design copied.

Checked source, current UI labels, template flag, existing tests and relative
links against develop. This is documentation only; no runtime changes, new
fixture/device test, barcode printing or hosted operation was performed.
