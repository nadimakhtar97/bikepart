# The owner can reach the primary phone settings

A selected phone is not tied to the Admin's Google account. The original Sync
Status route was restricted to Admins, so an authorized Owner could not reach
registration/activation even though the inner control supported that role.

In the new primary mode, an enrolled or eligible seller/stock/catalog worker
can open More → Sync status. Admin-only photo/legacy allocation controls and
primary selection remain restricted. Existing legacy-mode route permissions
are unchanged. A small access-recheck status appears on this screen without
replacing it; online setup and request cancellation wait for actual proof.
When proof returns the primary status is refreshed automatically.

The real MainActivity Owner test initially failed to find the Sync Status row.
No hosted deployment or merge is done.

Verification: the real Owner More-to-Sync-Status flow failed before the fix and passed afterwards, including delayed background verification and no Admin-only photo/legacy allocation controls. Existing Admin dashboard and recheck tests also pass (4 actual MainActivity + Firebase), plus 73 focused API37 tests, 161 JVM, 229 Functions, APK/test APK and lint, exact Room v1.
