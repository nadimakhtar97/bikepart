# Review the restore preview guide

The old guide pointed to an outdated menu and said backups were prepared using
schema 14. The [updated guide](../restore-preview.md) shows where to find Restore
preview, explains why validation leaves the current shop untouched, and gives
a short checklist for testing a backup from the current build.

Older pre-release backups may be rejected. Supporting them is not a release
requirement. That is separate from verifying that a backup made by the current
build restores the correct stock, receipts, carts and photos.

To review the guide, use a spare phone and a sample shop in a test Drive folder.
Find a fresh capture and validate it without confirming replacement. Check that
the phone's current stock, receipts and carts are unchanged.

The menu labels, the backup reader and the schema notes were checked against
the current source. Links and whitespace were checked. No backup, phone or
Drive account was used. This PR changes documentation only.
