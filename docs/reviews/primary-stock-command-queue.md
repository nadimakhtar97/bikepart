# Secondary stock commands are requests, not independent writers

Stock arrivals and corrections from another phone are frozen as signed
requests. Submitting them does not change stock, reserve units or advance
the primary ledger. Only the selected installation can claim them, and only
a still-authorized original requester and a primary user authorized for the
operation may process one. A request containing Admin-only buying cost is
never revealed to a non-Admin executor. The physical-count request includes
the balance the requester reviewed; subsequent primary execution must reject
it if that balance changed in the meantime.

A cancel is only possible before claim. Claimed work is durable; no timeout
can release it. A lost response retries the exact same ID and payload. A
separate signature domain prevents a checkout request from authorizing a
stock command. Server-owned queues cannot be accessed by direct Firestore
client reads or writes. The wake signal contains no payload.

This PR is intentionally the queue foundation only. The next phase must
atomically match the signed primary publication to the exact claimed request
and preserve the original actor. Android request persistence, automatic
execution, catalog lifecycle and UI routing follow on top. Nothing is live.

Verified: three new tests failed before the queue was implemented and all
225 Functions unit tests now pass. Real local callable authentication and
claim/cancel, and 104 local Firebase regression/rules tests also pass.
No Android changes or hosted deployment in this PR.
