# Primary authority enrollment transport — Phase 2B

This dependent change connects real Firebase Auth callable transport to the secure enrollment helpers, then provides an Android client that can explicitly enroll a device and let an Admin select it for **preparation**. The owner can log in on the primary device; the Admin need not stay logged in there.

## What changed

- Firebase test-only callable harness uses an exact local demo project and loopback Auth/Firestore endpoints. Production entry point remains unchanged.
- Real callable ID token and UID are checked together; the backend verifies revocation, active membership and current shop/dataset/fence. Invalid fields and unknown errors are sanitized.
- Owner signs a short-lived challenge using the existing nonexportable key. The Admin selects the verified installation code. A second device using the same owner login but a different key cannot prove possession. The server only records preparing state.
- Authority status exposes just state, public installation code, epoch and confirmed sequence; no challenge, private details or key material.
- Android client validates challenge actor/scope/installation and response shape. It derives the endpoint from a trusted project, disallows redirects and automatic network retries, and binds each HTTP response to the same Firebase user. No production composition wires it yet.
- Preparation deliberately does not activate any checkout or stock operation. The primary ledger phase must establish an authoritative verified local baseline and a safe activation proof. For this clean pre-release replacement, **first activation starts from a genuinely empty verified shop**, not a legacy migration. If any old stock/receipt exists, fail closed rather than silently deleting it; a separately authorized staging reset or later recovery route is required. Replacement of an existing primary is a separate reconciled recovery workflow.

## Verification

Run the pinned Functions suite, and the actual test harness with local-only `firebase.primary-checkout-callable.test.json`. Test user accounts are synthetic and the harness fails closed outside `demo-bikepart-permissions`. Android tests require local port arguments and ADB reverse; no hosted endpoints used.

See [security review](primary-checkout-authority-security.md) and [implementation plan](../superpowers/plans/BikePart-Primary-Checkout-Implementation-Plan.md). Prototype transport remains inactive; no deployment, user data or production stock authority change.

## Verified results

- 188/188 Functions unit tests and 157/157 Android JVM tests; APK, test APK and lint passed.
- 1/1 actual local Firebase callable test with real emulator Auth tokens: valid owner enrollment, same-account alternate-key rejection, invalid fields, outsider/staff denial, Admin-only preparation, sanitized status, revocation, no stock or sale writes.
- 1/1 actual API37 Android test using the nonexportable Keystore and the local callable transport: owner enrolls, Admin prepares, owner sees the same status, signed-out request fails. Kotlin challenge signature accepted by Node.
- Production entry point, hosted data and setup UI unchanged. Activation of a verified empty primary and stock ledger follow; lost-phone retirement remains a recovery phase. No Production or connected Staging testing performed.
