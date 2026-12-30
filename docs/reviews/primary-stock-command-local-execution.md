# Only the primary commits incoming inventory changes

A server claim is persisted with its exact original requester and intent.
The primary then changes stock, records the arrival or correction, signs
the ordered journal entry and marks the request locally committed in a
single Room transaction. Cancellation or an exception rolls the whole
transaction back; a retry never adds or removes the pieces twice.

A count based on an old reviewed balance is rejected instead of restoring
stock sold or received since that review. Missing product or impossible
quantity is a durable rejection without any movement. An omitted private
buying cost stays unknown, not a new zero buying price. On the primary,
server acknowledgement confirms the same request in the journal transaction.
An uncertain publication retains the original signed movement for retry.

The test uses actual Android Room and local Firebase: cancellation during
execution rolls back, then a successful arrival plus lost publication reply
is recovered exactly once; a stale secondary count is refused. Automatic
worker and UI routing follow. Runtime remains disabled; no deployment.

Verified: 64 real API37 tests including Room rollback after a session change,
exact journal retry after the actual Firebase publication response is lost,
original requester attribution, no secondary quantity mutation, and stale
physical count rejection. 160 JVM, 229 Functions, build/lint and Room v1
policy passed. No hosted activation.
