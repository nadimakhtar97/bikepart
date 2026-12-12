# Review the restore preview guide

The old guide sent readers to an outdated menu location and said the importer
staged everything at schema 14. The [updated guide](../restore-preview.md) shows
where to find the screen, what validation leaves untouched, and why a schema 23
backup can be rejected on a schema 24 build. The schema notes now separate
device-only sync state from stock history that belongs in a backup.

To review the guide on a spare phone, use a sample shop and test Drive folder.
Find a capture and validate it without confirming replacement. Check that the
phone's current stock, receipts and carts are unchanged. To verify backward
compatibility separately, use an original backup from the previous app build.
[Android's migration guide](https://developer.android.com/training/data-storage/room/migrating-db-versions)
explains why checking old versions matters; importing a BikePart backup also
requires testing the actual backup reader.

The menu labels, version check, and older-backup table mismatch were checked
against source and schema exports. Links and whitespace were checked. No
backup, phone, or Drive account was used; this PR does not fix restore behavior.
