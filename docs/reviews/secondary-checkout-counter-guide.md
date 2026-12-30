# Understand a pending cash sale on another phone

The checkout guide described local receipts but did not explain the secondary
phone's exact waiting, processing, receipt recovery, cancellation and unknown
outcome messages. It also implied the automatic WhatsApp option was available
on all phones.

The [updated counter guide](../cash-checkout.md#on-a-secondary-phone-did-the-sale-actually-finish)
explains which messages mean wait, which show a real receipt, and how to reopen
the same request without selling twice. It clarifies the primary-only automatic
WhatsApp option and marks the November test report historical. No app behavior,
stock, payment, request or permission changes.

**Try it with sample data:** request the last item from two secondary test
phones. Reconnect the primary and check the original request status; do not
complete a second sale if a result is uncertain. Once an authorized receipt is
available, verify it before sharing. This is a procedure to rehearse, not a new
physical-device test result.

**Review:** cross-check CheckoutRoute, CashCheckout, ShopApp receipt-share gate,
ShopViewModel authority errors, string resources and current sync design.
The guide links Shopify's cash-payment workflow and Square's pending-status
guidance as comparisons; neither changes BikePart's own checkout protocol.
Docs-only verification passed: 21 exact UI labels, 9 relative links/anchors,
checkout status mapping, receipt-share/cancel gates and diff whitespace. No APK,
physical device or hosted Firebase changes.
