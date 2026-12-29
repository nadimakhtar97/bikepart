# Connect primary checkout to Android synchronization

The app listens to the one server-owned checkout wake document. It treats
server-confirmed changes (and reconnects, even with the same token) as a
request to reconcile. Cached signals cannot start an authorized drain.
A phone can subscribe before the first primary is selected.

The foreground listener and WorkManager share the existing outbox mutex
and current Room handle. The worker publishes pending catalog/cart metadata
before the primary processor; the primary processor publishes its ordered
stock journal and automatic checkout requests; customer-contact publication
waits for the exact signed sale to be acknowledged. Local journal/request
changes schedule work without loading the entire catalog. WorkManager and
reconnect recover missed hints. Bounded progress can catch up in foreground,
but a request waiting for an unavailable primary does not cause a hot poll.

The new shared runtime is still explicitly inactive during the remaining
cutover work. In the new mode, the legacy stock outbox and listener are not
run. Debug transport is restricted to the local demo project and configured
loopback port; staging/release transport requires the exact configured
project. No hosted Firebase deployment or activation is performed.

Verification: 62 actual API37 tests, including a real local Firebase absent
wake document followed by a different Admin login selecting the primary, and
the outbox worker regression suite. 159 JVM, 222 Functions, debug/test APK,
lint and exact Room v1 schema checks passed.
