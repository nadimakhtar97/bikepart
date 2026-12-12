# Start stock sync without a new catalog edit

After migration or restore, a phone can have the right shop catalog before it
has seen any new edits. The previous check still waited for one edit. That
could leave stock receipts and pending movements waiting indefinitely.

BikePart now checks the active shop and membership with the server. If the
server confirms a migrated catalog with no edit revisions yet, zero is a
valid starting point. If there are already edits, the phone waits until it
has applied the public edits for this shop's current sync generation. An old
generation or an Admin-only checkpoint cannot satisfy the check. If the
server cannot confirm the baseline, new stock uploads still wait; recovery of
an already-recorded checkout keeps its existing path.

To try this, use the isolated Firestore emulator and test data. Seed an
activated shop without any catalog edits, open a replacement test database
with the same shop data, and sync a stock movement without editing a part
first. Then try again with a public edit the phone has not applied yet: it
should wait until it catches up. There are tests for those readiness cases
and for the stock listener starting at revision zero. See the PR's checks for
what ran. This change does not alter the backup file format or adopt a
different shop's data.
