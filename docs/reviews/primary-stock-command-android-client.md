# Android sends exact signed inventory requests

The Android client now serializes an arrival or physical count as immutable
request bytes. Its separate signing domain cannot be confused with a cart
request. Receive, list, claim, cancel, reject and confirmation replies are
checked for the original operation ID, authority epoch, kind and payload
hash. A corrupted or mismatched confirmation is not accepted. The response
contains confirmation evidence only, never a historical stock balance to
apply over newer stock.

The real local Firebase test exercises signed submission, exact retry,
primary-only claim, cancellation denial after claim, signed publication and
origin confirmation. Android Room execution is deliberately not connected
in this PR; the next phase will commit claim, movement and journal locally
in one transaction. No hosted activation or merge.

Verified: 64 real API37 Android tests including live synthetic callable
transport, 160 JVM (new signing vector), 229 Functions, build/lint and exact
Room v1 policy passed. The real origin rejected a deliberately corrupted
operation ID in a confirmation reply. No hosted activation.
