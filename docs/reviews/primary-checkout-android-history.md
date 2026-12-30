# Primary checkout: permission-scoped Android history

Stock on a follower is an absolute, verified snapshot followed by a bounded
incremental feed. Receipt and movement history is separate: importing an old
receipt must not modify the current stock, re-price a product, create a contact,
or submit another checkout.

The history cursor is scoped to the shop, dataset, live epoch, checkout fence,
authority epoch, and hash of the verified user's ID, role and granted permissions.
A changed effective audience starts at zero. Unknown permission names grant
nothing and do not disturb its cursor. A full page is committed in a Room transaction;
missing catalog metadata, a gap, changed membership or conflicting immutable
history rolls back the page. A frozen local checkout must settle through its
request/receipt evidence first, not through an unrelated historical receipt.

Only the original cashier (with checkout access) or a user with sales-history
access can import a sale. An arrival's redacted buying cost is distinguished from
an actual verified zero; a later authorized Admin read can fill the historical
private cost without altering today's buying price. The authority epoch and
sequence are retained on the portable business event, so restore validation uses
the actual stock-event order instead of the order in which the follower imported
receipts. The cursor itself is device-only, not portable authority.

The new client and history projection are not wired to app runtime yet. Runtime
must settle outgoing requests before history, keep role-sensitive local read access
gated, distinguish unavailable historical costs in the UI, and prevent backups
from a follower until its permitted full history and stock/catalog are verified
complete. Replacement epochs require a separate verified recovery workflow.

Verification: the local API37 + Firebase test exercises the original cashier's
receipt, a ReadSales grant, rejection of the old cursor, replay/restart and
unchanged current stock. The focused Android suite passed 53 tests; JVM 159;
Firebase Functions 219. APK build, lint, exact Room v1 schema and packaged
schema checks passed. No hosted deployment or data reset is part of this change.
