# A blocked inventory request must not block unrelated requests

The primary previously read the first 20 inventory requests and then tried to
claim each. If all 20 required a permission the current primary user did not
have, every scan returned the same rows and later eligible requests waited.

The server now stores a small, server-owned routing class on the queue summary
and filters the bounded page to the current executor's eligible classes before
reading any payload. A non-Admin primary cannot receive private-cost payloads;
its ordinary arrivals/corrections still progress. Claim and publication still
recheck the original signed intent and both current permissions. No permission
is granted by the class, no request is silently discarded or released, and no
stock changes on list/submit.

Checkout and inventory submission also reject overlapping request or cart IDs
transactionally, before either queue can reserve the same operation identity.
Exact retries in the correct namespace remain idempotent.

The query is bounded at 20 eligible rows and uses a single-field Firestore index
rather than scanning a catalog or paging indefinitely through blocked requests.
No legacy production data migration, hosted configuration, deployment or merge.

Verification: three failure-first unit regressions reproduced starvation and ID
collision; 233 pinned Node/Unicode/Functions tests now pass. Five actual local
Auth + Firestore tests pass, including the new real eligible-page query and
concurrent checkout/stock reservation race (exactly one transaction succeeds).
No stock or sequence changes on list, submit, claim/reject of this fixture.
The broader legacy Firestore permission suite passed 21/22; the 24-line legacy
checkout finish test fails at the same assertion on the unchanged #360 parent.
The full HTTP Functions emulator wrapper could not start in this cloud runtime
because its local UNIX socket is forbidden; its extended callable test remains
for the next suitable local emulator run. Android code is unchanged; no Android
suite was rerun for this backend-only PR.
