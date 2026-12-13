# Check linked barcodes after a restore

The [barcode guide](../barcode-aliases.md#after-restoring-a-shop) said backup and
restore were not implemented. It now explains that a current capture includes
the links saved at that time and their reassignment history. It also gives
staff one check to run before trusting scans on a replacement phone.

**Try it with sample data:** Link a sample supplier barcode to a product and
create a BikePart Drive restore point. Restore it in an isolated test shop, then
scan the same label. It should find the saved product without adding anything
to stock or a cart. A link saved after the capture shouldn't be expected in
that copy. Don't test on a live shop.

**What was checked:** The portable backup includes both barcode tables. The
restore validator checks that the saved link agrees with its assignment history,
and the repository has a round-trip test for exact codes and reassignment.
Source and relative links were reviewed. No restore, camera or device test ran.

For comparison, [Android Auto Backup](https://developer.android.com/identity/data/autobackup)
describes operating-system backup and transfer. This guide uses BikePart's own
restore point and checks a specific shop record, so staff don't have to infer
whether a phone transfer kept the link.
