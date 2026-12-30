# See checkout and inventory request status in Sync Status

The owner should not have to approve each sale manually or guess whether a
request reached the primary phone. The existing per-form status was only
visible if the cashier returned to that form.

Sync Status now shows exact counts of waiting, processing, confirmed, cancelled
and needs-review requests from this phone, plus received requests on the
selected primary. There are bounded recent lists (20 per type and direction,
5 initially shown), not a catalog-sized or transaction-sized payload download.
The read checks the exact device-local verified member and dataset/epoch; an
incoming list additionally requires the current unblocked primary grant.
Nothing includes signed payloads, customer details, buying cost or another
cashier's outgoing request. A local primary commit waiting for server sync, or
an outgoing confirmed checkout still retrieving its receipt, remains processing.

Cancel only unsent or server-known pending outgoing requests, after confirmation;
a claimed or uncertain request cannot be cancelled. The action re-reads the
exact durable row, actor and state and uses the existing signed cancellation
path. Remote cancellation waits for server access proof.

No hosted data or deployment changed.

Verification: 25 own checkout requests produce an exact count of 25 despite the 20-row recent limit; other actors, installations, epochs and unauthorized stock kinds are excluded. Current unblocked primary scope sees only its received public status; blocking it removes that view. Actual Owner activity reads a persisted pending request, retains count during delayed access recheck, and hides Admin controls. Compose cancellation waits for proof and disappears when claimed. 75 focused API37 + 4 MainActivity/Firebase, 161 JVM, 229 Functions, APK/test APK, lint and exact Room v1 passed.
