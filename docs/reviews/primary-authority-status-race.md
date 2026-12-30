# A slow server status must not disable a healthy primary phone

While checkout asks Firebase for the current authority status, the sync worker
can finish publishing another stock movement. The primary phone's stock and
receipt sequence is advanced by that successful publication. Comparing the
server's newer status with the older local cursor falsely treated the phone as
replaced and permanently blocked its local grant.

The router and worker now check the same local grant identity on both sides of
the verified status call. They compare sequence numbers with a freshly read
Room cursor. A delayed reply below the already acknowledged cursor asks for a
fresh status instead of blocking the phone. A different scope or epoch, a
retired installation or a server cursor beyond the local ledger still fails
closed. Neither retry nor status lookup creates a sale.

The regression uses a real isolated Firebase and Android checkout: publish a
physical count between the router's initial read and verified status; then
inject an older status response. The first checkout must complete, the stale
status must leave stock unchanged and the grant intact, and a fresh response
must complete the remaining single sale exactly once.

Verified: the new regression first failed with `authority-session-changed`
on the unchanged router, then passed along with all 63 focused Android
API37 tests (real local Firebase), 159 JVM and 222 Functions tests. Debug
and test APK builds, lint and pre-release Room v1 policy passed. No hosted
Firebase deployment, activation or merge.
