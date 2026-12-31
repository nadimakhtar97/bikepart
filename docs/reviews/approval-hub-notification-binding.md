# Approval Hub: secure notification binding

FCM is a hint channel, not an authority. The phone signs a short-lived server
challenge with a dedicated P-256 installation key (not the checkout key).
The proof binds the current user, shop/dataset/epoch/fence, installation,
operation, token hash and expected current binding. The authenticated server
transaction rechecks active membership and the authority scope before storing
a binding. No Checkout permission, stock enrollment or stock grant is issued.

A new account on the same phone must prove possession of the same key; the
previous challenge cannot unregister the new account. Token claims are unique
within the shop, rotation releases the matching previous claim, and provider
UNREGISTERED pruning removes only the exact current matching binding and claim.
A five-minute challenge and issuance window limit replay and repeated requests.
Bindings expire in 30 days. Private Firestore documents are denied to clients.
TTL cleanup policy must be configured before hosted activation. The raw token
is stored privately, never returned in the response or included in notifications.

Verification: 281 unit tests, 133 local Firebase integration tests, 34 Firestore
rules tests, 167 JVM tests and one real API37 Android Keystore/local Firebase
HTTP test passed. The Android test binds a synthetic token for a staff account
without Checkout, retries the original proof, switches accounts with the same
key, rejects stale replay, unbinds, and rebinds. Both APKs build and lint pass.

Next: the actual FCM registration lifecycle, receiving opaque hints, safe
current-account navigation, permission denial and background/process-death
handling. No real FCM token or provider delivery was tested; no hosted
functions, rules, TTL configuration or deployment was changed.
