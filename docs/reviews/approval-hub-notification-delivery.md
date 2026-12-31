# Approval Hub: generic Android notifications and in-app refresh

A new hint must match the current local notification binding, installation,
account and expiry. It is deduplicated before delivery; re-check these facts
before showing an Android notification. The message uses generic text only,
private lock-screen visibility, and an immutable unique opaque tap. Android
notification permission denial does not prevent the authorized inbox wake;
the real inbox reloads the current server records, not notification data.
If nobody is listening, opening the inbox still fetches the server. A detail
route reloads only the matching request when no decision is running.

The Release FCM service routes this new type to the shared handler only behind
the currently disabled runtime gate. Legacy pending-member alerts remain
unchanged. Actual FCM token registration, explicit messaging variant compile
and connected provider acceptance are next; ordinary Debug and Offline
Staging still have no Messaging SDK. No provider or hosted operation was run.

Verification: actual Android notification manager records confirm generic
private presentation and immutable tap presence; wrong account, malformed
hint, duplicates, simulated denied permission and late account changes are
covered. A real local Firebase Admin inbox starts empty; an Owner creates a
signed request, the accepted hint with OS permission denied refreshes the
visible list without manual refresh, and existing access revocation and
manual decision assertions still pass. All 3 actual API37 Android tests,
169 JVM tests, both APKs and Debug lint pass. The first OS-test assertion
read NotificationManager before asynchronous posting completed; final bounded
wait confirms the actual record. No physical device, Release SDK-only build
or provider delivery was verified in this increment.
