# A primary Owner can process an Admin's inventory request without reading its cost

Buying price is private to Admins. The old inventory queue could not process an
Admin's arrival request while a non-Admin owner was signed into the primary.
The owner may now receive the exact public quantity command if authorized to
receive stock; the original signed Admin request stays on the server. Every
primary login (including an Admin) receives the same redacted execution bytes
and a separate hash, while the original request hash remains immutable.

The primary's signed public movement binds both hashes. The server validates the
original requester and executor, checks the exact product and quantity, and
publishes the movement with separate immutable private-cost evidence in the same
transaction. The signed public payload and stock sequence do not contain the
cost. Admin history reconstructs the exact original cost only from verified
private evidence; non-Admin history never loads it. Direct reads/writes of the
private collection are denied even to Admin clients. Retry and confirmation
verify the same immutable evidence, including a legitimate zero cost.

This backend phase does not yet enable the new runtime. Android must persist and
verify the separate execution hash and apply unknown cost without overwriting
current buying price; authorized current-price metadata mediation follows. No
hosted deployment or merge.

Verification: three failure-first backend tests now pass; complete pinned
Functions suite 235/235, exact authority processor suite 58/58, actual local
Auth/Firestore tests 6/6 including redacted signed zero-cost arrival, duplicate
publication, Admin-only history and private document denial for both roles.
The legacy rules suite remains 21/22 with the same pre-existing 24-line
checkout finish failure reproduced on #360. The HTTP callable test is extended
but needs the local Functions emulator (cloud socket restriction); Android
changes/verification follow on the next branch.
