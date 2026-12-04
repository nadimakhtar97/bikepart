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
exports and restores. The 6 → 7 migration creates both tables empty and preserves
the existing shop dataset, stock, sales, carts, and offline allocations.
## Version 18 — resume numbering after the pre-release schema

The two-phone sync baseline reset the Room version from 17 to 1. Version 18 has
the same tables as version 7. Databases at versions 1–7 use the existing
migration chain and keep all their rows. Pre-baseline version 17 databases
upgrade directly by adding the offline allocation and sync tables. Existing
products, balances, history, carts and settings stay in place. Backup restore
continues to accept captures from the trusted baseline and current schema.

## Version 19 — exact barcode assignment history

The 18 → 19 migration indexes barcode assignments by namespace, exact code,
and revision. Existing assignment rows and active aliases keep their identities.
The scanner uses the index to read one barcode in revision order. Portable
backups from schema 18 can still be restored through this migration.

## Version 20 — online checkout receipts

The 19 → 20 migration creates an empty device-local receipt ownership table.
A server-confirmed sale can record ownership only when it consumes a matching
checkout attempt. Portable backups preserve the sale and restore with the
ownership table empty. Backups from schema 19 remain restorable.

## Version 8 — optional low-stock thresholds

The additive 7 → 8 migration adds nullable `products.lowStockThreshold`. Existing
products retain no threshold; identities, descriptive values, photos, templates,
balances, correction/opening history, settings and revisions remain unchanged.
File-backed fixtures cover schemas 1–7, including a version-7 correction audit,
and exercise durable threshold settings after upgrade with SQLite integrity and
foreign-key checks.

`Shop.setLowStockThreshold` accepts a blank value to clear or an ASCII nonnegative
64-bit whole-piece count. A changed setting and checked business revision commit
together; an unchanged setting is a no-op. Revision-interruption coverage verifies
rollback and reopen. A positive balance at or below the threshold is Low stock;
zero is always Out of stock, including with no threshold. Status is derived from
the current combined balance, never stored as a second mutable fact. Thresholds
belong to stock management and are not copied into descriptive templates.
Backup/restore has not landed yet.

## Version 9 — persistent quoted carts

The additive 8 → 9 migration adds `carts`, `cart_lines` and `cart_sequence`.
Existing catalog identities, prices, balances, history, settings, thresholds and
revisions are untouched. Cart lines reference products and cascade only when
their owning cart is discarded. New cart numbers follow the highest open cart or
completed receipt, so discarding the highest-numbered open cart lets the next
cart reuse its number. Completed receipt numbers remain reserved. The sequence
retains a high-water mark for validation and backup compatibility. No cart
operation writes stock.

`Shop.saveCart` compares the expected edit version inside the transaction before
changing customer labels or lines. A changed cart advances its edit version and
the business revision together. A stale edit or discard is rejected; it never
recreates a discarded cart. An unchanged save is a no-op. Snapshot reads include
all carts and lines in the same transaction as the catalog and balances.

New lines capture the transaction-current selling price. Existing lines retain
their quote through quantity edits and catalog price changes. Removing a line
commits the end of that quote; re-adding captures the then-current price.
Quantities, line multiplication, cart-total addition, cart numbering, edit
versions and business revisions use checked signed 64-bit arithmetic. Invalid
input or overflow rolls the whole transaction back. Informational demand across
other carts uses an arbitrary-precision sum because independent valid carts may
together exceed a single 64-bit quantity; it never becomes a stock reservation.

Current pricing policy: changing a product's selling price reprices matching
lines in every unfinished cart. Affected cart edit versions advance so buffered
drafts based on an older price are rejected. Completed sale snapshots remain
historical and are not rewritten.

The ViewModel debounces cart field edits and reports saved state only after
commit. Returning to the list flushes pending edits through the same write
boundary. Structural actions and navigation are disabled during the commit;
further text input stays buffered and saves serially against the exact committed
cart version before navigation continues. Raw field text and the input session
survive successful autosaves. A failed or
stale draft remains visible for correction, retry or explicit reload. New lines,
removal and discard appear as committed outcomes. Cash checkout remains ticket
11; its entry must use the same pending-edit barrier. Backup/restore has not
landed yet.

## Version 10 — atomic cash sales

The additive 9 → 10 migration creates `sales` and `sale_lines`, preserving open
carts, quotes, numbering, catalog, balances, history, settings and revisions.
All prior schemas remain supported by the explicit migration chain. The unique
`sales.cartId` retains the identity of each completed cart after its open cart
and draft lines are removed in the checkout transaction.

`Shop.checkout` looks up that receipt before validating retry inputs. A new sale
checks the cart edit version, nonempty lines, checked whole-rupee tender and all
current balances. It inserts immutable receipt text (SKU, title, category,
description and fitment), quantity/quote, cash/change, timestamp and revision.
Each sale line also records its signed stock movement and before/after balance.
These inserts, balance deductions, cart completion and revision advancement
commit together. There are no sale update/delete operations and no network or
printing work inside checkout. Historical receipt queries require `ReadSales`
and display the text saved with the receipt.

Fixtures cover upgrades from versions 1–9 and SQLite integrity/foreign-key checks.
The version 9 fixture retains an existing customer cart, quote, edit version and
sequence, then completes and reopens its receipt after migration. Backup/restore
has not landed; there is no snapshot codec to extend yet.

## Version 12 — stock arrivals for contextual receiving

The additive 11 → 12 migration creates `stock_arrivals` with a product foreign
key and immutable operation identity, quantity, purchase-unit cost, before/after
balance, timestamp and committed revision. Existing identities, archived flags,
catalog, photos, cart quotes, receipts, balances and revisions are preserved.
Historical schema fixtures now exercise receiving and reopen after migration.

`Shop.receiveStock` commits history, combined balance and one business revision
in the same transaction. Quantities must be positive whole pieces and costs
nonnegative whole rupees; checked balance, total-cost and revision arithmetic
reject overflow. Same-operation retries with identical normalized inputs do
nothing, including after reopening. Conflicting reuse and archived targets are
rejected. Interruption checks cover audit, balance and revision writes. Arrival
history stays readable after archival. No backup/restore codec has landed yet.

Scanning requires no stored scan session or identity migration. Product labels
continue to use the existing dataset/product UUIDs; resolving a scan is read-only.
