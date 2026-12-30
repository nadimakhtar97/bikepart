# Primary-authorized new products from another phone

The admin or an Edit Products member can submit a new product form while online. The secondary phone stores a durable request, not a product or a stock balance. The selected primary claims the exact public catalog bundle, creates the product, its custom fields/options and initial balance in one Room transaction, and signs one catalog-stock ledger operation. The backend confirms the exact linked request and publishes the opening stock, public catalog and permitted private costs atomically.

A repeated submission uses its original operation ID, form fingerprint and canonical payload. Changed form values cannot silently reuse the previous request. A disconnected secondary can recover an already captured request, but cannot create a new request or stock locally. Only the designated primary can create a product with stock offline.

## User experience

- Pending or claimed: the form is not treated as a completed product.
- Confirmed: wait until the accepted product reaches catalog sync, then open the product.
- Cancelled or rejected: explicitly review the saved form and start a new request.
- Photo attachments are intentionally separate for a secondary opening: create the product first and attach photos after accepted catalog sync, or create the product with photos directly on the primary. No photo is silently discarded.
- Sync status lists new-product requests with the same permission and identity fences as other stock requests.

The request origin's optional Admin buying price remains private; a checkout-only primary executes public opening stock without receiving that price. Firebase publishes the permitted private evidence from the original authenticated request, not a price invented by the primary.

No hosted Firebase rules or functions are activated by this change.
