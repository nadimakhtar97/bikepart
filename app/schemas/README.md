# Shop schema

Room schema 1 is the pre-release baseline. It includes the current shop records,
local carts and sales, plus the phone's offline stock allocations and queued sales.

Schema 2 adds the device-local catalog sync outbox. The 1 → 2 migration creates
an empty outbox and preserves existing shop records and identity. Catalog
operations store the before and after values at the committed local revision.

Portable format 1 restores backups from the trusted baseline and current schema.
Backups include sale and stock history. Restored databases start with empty
offline allocation and sync queue tables so a replacement cannot reuse another
phone's allowance or queue.

For schema changes after this baseline ships, increment the Room version,
export its schema, and add an explicit migration. Verify preservation of
business records, SQLite integrity, foreign keys, and backup and restore.
