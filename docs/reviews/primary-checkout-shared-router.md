# Strict shared checkout router

The selected primary can complete a sale locally with its verified Room
authority and signing key when there is genuinely no validated connection.
If the network is available, it must first verify the current scope and
selection; an online timeout does not silently switch to offline checkout.
A replaced, blocked, or unenrolled installation cannot write stock.

A secondary with verified current access submits a durable frozen checkout
request for the primary to process. It receives a **pending request**, not a
receipt. The same pending cart is reused across retry or network loss; a
different device/account cannot adopt its request. An offline secondary
cannot create a new checkout. The completed receipt is recovered only for
the original cashier. Receipt-share eligibility is decided in the actual
Room commit so retry does not count as a new sale.

The repository now exposes the typed result for the checkout screen. The
guarded runtime remains inactive while the pending UI, admin selection,
stock mutation, fresh setup and replacement cutover are completed. The
old shared checkout entry point explicitly fails in the new mode.

Verified: 62 actual API37 tests with local Firebase, 159 JVM tests, 222
Functions tests, Debug and test APK builds, lint and Room v1 checks passed.
