# Stock changes follow the same primary authority as checkout

An authorized selected primary commits local stock when actually offline,
or when online status verifies its current authority. An online transport
failure is not permission to write offline. A connected secondary captures
an immutable request and waits for the primary worker; a disconnected
secondary cannot create a new stock change. An existing pending request can
be reopened without inventing another operation. The result distinguishes a
local primary commit from a secondary request.

A reviewed physical count is checked again in the primary Room transaction,
so a newer sale cannot be overwritten. Existing direct primary price inputs
are preserved. Secondary price fields without a supported mediated contract
fail explicitly rather than silently dropping an edit; private-cost and
metadata mediation will follow before final activation.

The actual local Firebase regression exercises offline-primary arrival,
online failure without mutation, offline-secondary denial, connected
secondary request and exact retry, automatic execution and stale count
rejection. UI forms and full legacy-writer gate follow; no hosted activation.

Verified 64 real API37 tests with local Firebase, 160 JVM, 229 Functions,
debug/test APK build, lint, exact Room v1 and packaged schema. In the actual
regression, stock moved 5→6 on the offline primary, then 6→7 after the
secondary request; offline secondary and online failure had no effect.
