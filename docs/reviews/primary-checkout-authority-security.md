# Primary checkout authority — security foundation (Phase 2A)

A primary phone is an enrolled app installation, not a Google UID. An Admin may designate the owner's phone without logging into it. The phone proves possession of its own P-256 key; knowing its public code, or signing in on another phone with the same Google account, is not enough.

## What changed

- Android signing primitives and Android Keystore credential. Private key is not exportable; normal lookup never creates a replacement. A new key is created only by explicit enrollment. Signed stock and enrollment messages use stable Node/Kotlin encodings.
- Trusted Functions-side enrollment challenge with expiry, verified Firebase ID token (including revocation), current shop membership and live dataset/lifecycle check. Admin may prepare the already verified owner's installation. Preparation alone **cannot** grant checkout authority or replace an active primary.
- A publication gate checks the authenticated executor, actual payload hash, active installation/key, current dataset/live fence/authority epoch and exact next sequence in the transaction. It is read-only: the later ledger phase must validate the original cashier/stock operation and atomically advance the sequence with the stock/receipt commit. Retries must look up immutable existing receipts rather than reapply a deduction.
- Server-only authority/enrollment paths deny direct client writes even for Admin. Presence of the authority marker, including preparing/retired or malformed state, prevents old client checkout, reservation and mutation routes from changing stock. The server's catalog processor also rejects old opening and product lifecycle writes while that marker exists. Pure metadata edits with no stock/lifecycle effect remain possible. The stock-writer fence does not affect a shop with no authority marker.

## Review scope

The new server helpers are **not exported from the hosted Functions entry point**, and the app has no enabled enrollment or checkout flow yet. They cannot create an active primary or sell products. The next stages must add an explicit authenticated transport, readiness/activation proof, serialized Room ledger and mediated request processing, then delete the obsolete allocation paths. No hosted Firebase deployment, schema migration or data reset. These are prototype security rules tested locally; review before enabling them in a real environment.

Device key possession is not proof of hardware-backed attestation: Android Keystore prevents ordinary export of the generated private key, while the backend verifies P-256 signatures, not physical device attestation. Authentication plus enrollment and Admin selection are the trust boundary. Membership changes, original cashier permission, recovery and stock commit remain independently enforced. Privileged Firebase IAM administrators can bypass rules and must use the authorized recovery workflow.

## How to verify

Run the pinned Functions unit tests using `tools/ci/test-functions.sh`. The authority-specific tests are `functions/test/primary-checkout-authority.test.mjs`, `functions/test/primary-checkout-authority-emulator.test.mjs`, `PrimaryCheckoutProofTest` and `PrimaryCheckoutDeviceKeyStoreTest`. Local Auth and Firestore emulators only. Use disposable API37 Android emulator for Keystore. The clean-cutover phase must preserve the old receipt and stock invariants with new protocol tests; legacy restoration discrepancies discovered in Phase 1 remain tracked.

See [ADR 0012](../adr/0012-primary-checkout-authority.md) and [implementation plan](../superpowers/plans/BikePart-Primary-Checkout-Implementation-Plan.md).

## Verified results

- Node 22.15.1 pinned Functions unit tests: 188/188. Eleven new authority tests cover key possession, altered actor/scope/epoch/operation/payload/sequence, revoked membership, exact challenge expiration, Admin selection and failed replacement.
- Android JVM 157/157; Debug APK, instrumentation APK, lint passed. API37 real Android Keystore test 1/1: nonexportable private key, repeated lookup, matching signed enrollment challenge, no silent regeneration after loss.
- Local Auth/Firestore/Functions regression suite: 43/43 (live checkout, create-product and new authority rules tests). Two old tests expecting legacy fallback for paused/mismatched markers failed on untouched phase-one runtime too; their assertions were aligned with already-existing fail-closed behavior. No runtime relaxation. The 24-product staged rule-budget test passed.
- New entry points are not exposed, no shop authority marker or hosted changes were made. Full enrollment transport/activation, primary Room ledger, online mediated requests, clean cutover, and lost-device recovery remain to be implemented. Actual hardware-backed attestation and connected Staging remain unverified.
