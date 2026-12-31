# Approval Hub: register the current verified phone for notification hints

The verified workspace obtains a token only from its enabled provider adapter,
then binds it to the current account, dataset/epoch/fence and separate
notification-only Android Keystore identity. The shared registration controller
serializes attempts and reuses an unchanged current binding; token rotation
or changed scope forces a fresh signed registration. No Checkout permission
or stock-authority reuse. A late response cannot authorize a new session.

A sign-out or account switch clears foreign local binding metadata using the
actual current account inside the lock and cancels obsolete Approval Hub alerts.
No raw FCM token is saved in local metadata or logs. A logged-out or different
account drops old hints; the server independently resolves active recipients.
The authenticated server binding expires and can be replaced when re-registering.
Existing member-alert support remains until the new shop-access type is ready.
In-app inbox works even if token registration or OS permission is unavailable.

Regular Debug/Offline Staging has no Messaging SDK. The explicit
`-PapprovalMessagingSourceCheck=true -PprimaryCheckoutEmulator=true :app:compileDebugKotlin`
compiles the real Release notification adapter under synthetic Debug config,
with package/install tasks refused. It never builds an APK or requests a real
provider token. Normal Release approval runtime remains inactive until approved
rollout; no hosted/physical or connected Staging push was verified.

Verification: final actual API37 test uses ShopViewModel to register a synthetic
token against real local Firebase with the separate device key, reuses the same
binding, then receives an opaque tap and separately activates the primary.
Token rotation, account mismatch, foreign cleanup and stale result cases tested.
3 actual Android tests, all 169 JVM, both standard Debug APKs and lint passed;
real Release Messaging adapter compile-only check passed on exact final source.
Next: isolated disabled dispatcher/runtime source and additional approval types.
