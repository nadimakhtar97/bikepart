# Request a quote from a parts supplier

From More → Reports, scroll to Inventory. Choose the report date range and optionally turn on the recent-sales filter, then choose Prepare supplier PDF. The exported selection starts with exactly the visible shortage rows; no action is shown for zero matches. Search by part or fitment and filter by stock status. Select individual rows or all eligible matches, including rows below the screen. If a change would hide selected rows, confirm their removal or keep editing.

Enter how many pieces you want. Each selected line starts blank. The low-stock threshold only controls which products need attention. Preview shows the actual A4 file, including its date, numbered lines, part titles, fitment when available, requested pieces, totals and page numbers. Review catalog text before sharing. The app omits SKUs, private IDs, prices, stock, shelves, notes and customer fields. Ambiguous name and fitment combinations across the current shortages remain unavailable even if the recent-sales filter hides the duplicate.

Share PDF opens Android’s chooser with a temporary read grant. You choose the app and recipient. Cancelling leaves the preview open. A receiving app may keep its own copy. The request never places an order or changes stock. Closing the editor or replacing its session discards the in-memory draft.

## Review with a screen reader

Focus the preview image to read the current page number, request date, quote instructions and numbered lines. Each line includes the part name, fitment when present and the requested quantity. A line that spans pages continues under the same number. Its quantity appears only where the PDF prints it. The totals above the image cover the whole request.

Use Next or Previous, then focus the image again. Each page has one description, so you cannot move between rows as separate controls. Long descriptions may be interrupted. This helps you review the preview in BikePart. It does not add accessibility tags to the shared PDF.

## Integration

- Keep the current Reports read gate. Before preview and share, check the active shop and member and read the same report again. Reject mismatches. A live stock change keeps only unchanged selections, cancels outstanding work and invalidates the preview.
- ReportsScreen passes the active reader, time zone, range, report and permission check to supplierExport and inserts the action after the stock summary. The demand filter uses the same visibleShortages projection and its sold-only criterion as the filterKey. The projection runs on both initial and fresh reads. Do not capture a list of old IDs. Keep date picking and sales aggregation independent.
- Render measured text off the UI thread. Keep normal rows together. Continue very long rows with their line number, printing the quantity only once. Limits are 100 pages and 10 MiB per file. The private folder reserves 10 MiB before writing, stays within 30 MiB, and expires requests after 24 hours. Prune before creating a file and clear on reader changes. Missing or expired files require regeneration.
- The request is local. It uses no network service, new database fields, new sync path or stock writer.

## Design references

[Shopify purchase orders](https://help.shopify.com/en/manual/inventory-and-locations/purchase-orders/creating-purchase-orders) offer a draft PDF for supplier review. BikePart intentionally exports a quote request instead of creating a purchase order or including private pricing. [Android secure file sharing](https://developer.android.com/training/secure-file-sharing) informs the read-only temporary FileProvider grant and native chooser.

## Verification on current develop

The new demand-filter test first reproduced the bug: the unfiltered supplier action was available even when the report showed no matches. After applying the same filter to the initial list and fresh reads, the test verified a seven-day selection consisting only of the sold part, and generated a preview. The complete synthetic API 37 suite passed 22 tests (Reports, Supplier PDF, date-range), along with 208 JVM tests, Debug and test APK builds, lint (0 errors), and 121 core-document links. A second red-to-green test prevents a hidden unsold duplicate from becoming exportable. One initial Android rerun timed out waiting for the PDF preview; the same APK passed the isolated test and the full 22-test rerun. The chooser tests did not send any PDF to a recipient.

## Checks before release

Run SupplierRequestTest, SupplierPdfTest and ReportsQueryTest. Compare synthetic captures against the approved review. Check a narrow phone, large type, light and dark themes, TalkBack, Back, keyboard access and chooser cancellation. Try an empty list, deselection, duplicate names, changed permissions and shop replacement while rendering. Inspect an exported PDF for line wrapping, page totals, repeated headers and accidental private fields. Test disk exhaustion and a device without a PDF receiver.
