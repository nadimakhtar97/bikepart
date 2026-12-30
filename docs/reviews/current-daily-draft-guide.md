# Clarify daily draft numbers and receipt recovery

The previous guide said **New draft**, contradicted itself about backup format
2 versus 3, and suggested two offline phones could complete sales. The
current app starts a draft with **New sale**, shows daily numbers on drafts and
receipts, and uses the strict primary checkout architecture.

The [updated guide](../daily-drafts.md) explains previews, first meaningful
save (including address), daily reset, duplicate display labels, how to find
the right receipt, primary/secondary checkout, backup format 3 and the
current isolated test entry points. A concrete Monday/Tuesday example helps
cashiers understand why two Draft 1 labels can exist without duplicate sales.
As comparison, the [official Shopify POS receipt guide](https://help.shopify.com/en/manual/sell-in-person/shopify-pos/receipt-management/managing-receipts)
also distinguishes human-facing receipt numbers from order numbers; no
Shopify UI, code or numbering scheme is copied.

Review the examples against strings, DraftNumbers, Shop, LocalBackup,
SaleReceipt, SalesHistory, SecondaryCheckoutClient and the current primary
checkout guide. This is docs-only. Link and source checks were performed;
runtime, device and hosted tests were not rerun for this documentation change.
