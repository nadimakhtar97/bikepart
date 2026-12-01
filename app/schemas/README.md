# Shop schema

Room schema 1 is the pre-release baseline. It includes the current shop records,
local carts and sales, plus the phone's offline stock allocations and queued sales.

Schema 2 adds the device-local catalog sync outbox. The 1 → 2 migration creates
an empty outbox and preserves existing shop records and identity. Catalog
operations store the before and after values at the committed local revision.

Schema 3 adds the actor and settlement state for queued selling-price edits
and the latest confirmed price revision for each matching local product. Existing
outbox rows retain their content. They lack an authenticated actor and are
excluded from automatic price upload. Both tables are device-local.

Portable format 1 restores backups from the trusted baseline and current schema.
Backups include sale and stock history. Restored databases start with empty
offline allocation and sync queue tables so a replacement cannot reuse another
phone's allowance or queue.

For schema changes after this baseline ships, increment the Room version,
export its schema, and add an explicit migration. Verify preservation of
business records, SQLite integrity, foreign keys, and backup and restore.

Schema 4 adds a device-local catalog receive checkpoint, the last confirmed
barcode targets, and portable confirmed stock baselines. A baseline records the shop's confirmed on-hand quantity at a
local revision. It preserves the opening stock and movements before that revision
and provides a starting balance for subsequent movements. Restore retains the
baselines and clears the receive checkpoint.

Schema 5 records offline catalog mutations by operation ID and author, with
the before and proposed public records. It adds the latest applied live
revision to the receive checkpoint. Existing catalog data and the previous
queue are preserved. Restore clears the live catalog queue and receive
checkpoint with the other device-local sync state.

Schema 6 adds a device-local table for Admin
photo edits, Drive upload checkpoints and the last applied photo version.
It preserves the ordered product photo references and excludes the sync table
from backup exports and restores.

Schema 7 adds a device-local stock operation outbox and per-product Firestore
revision cursors. Each arrival, correction or sale is queued in the same Room
transaction as its local stock change. The outbox retains operation identity
and review state across restarts; cursors prevent late remote responses from
rolling the local balance backward. Both tables are excluded from backup
exports and restores. Before release, opening an older pre-release database
recreates it from the current schema; Firebase's confirmed catalog is the
recovery source for shared products and stock.
