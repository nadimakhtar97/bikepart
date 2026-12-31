# Permission change and shared admission effect

Approved concept: active Owner/Staff may request one or more missing known permissions. All five registry permissions appear; inherited and currently granted capabilities cannot be requested again. The private retained intent is bound to the verified actor, shop, dataset, epoch and checkout fence. An exact retry does not create a second ID. Admin review displays current explicit grants, requested additions, and their exact union; role and active state never change. The server validates the immutable subject and grant revision. Authenticated client input contains only request ID, permission IDs and reason, never grant revision, subject, role, scope, or reviewer.

The approval effect and audited IAM grant receipt/event are one Firestore transaction, with separate membership verification after acceptance. The shared preflight performs all reads and validation before buffering writes. Concurrent direct changes invalidate stale requests instead of overwriting edits; unknown receipt or write errors abort. Pending Shop Access admission uses the same audited grant writer and actual verified Firebase Auth applicant identity. It preserves the public existing effect shape. Missing active-member revision is denied absent an explicit trusted transition; explicit stored zero is malformed. Fresh pending signup alone admits from the expected zero-version state without granting it client-side mutation authority.

## Local verification so far

- Focused policy RED: 2 expected failures prior to registered type/command, then GREEN 23/23 including existing primary, Shop Access, callable and staging gate unit regressions.
- Actual local demo Auth + Firestore 39/39 including own delta, exact union and provenance, same-receipt replay, stale direct change, explicit revisionless transition, audited pending admission and all prior primary authority tests. No hosted services accessed. Used unique loopback ports because default Firestore port was occupied; stopped isolated services after completion.
- Android strict decoder/durable retry store and real requester/Admin route tests are prepared; actual build/device results pending.

No hosted runtime enabled or deployed; Production and main untouched. Direct Admin route and member-write Rules cutover are a coordinated IAM integration step, followed by independently verified release gates.
