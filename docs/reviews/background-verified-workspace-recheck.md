# Access recheck without interrupting a verified workspace

Previously every Firestore membership metadata transition (even a reconnect
with exactly the same grant) discarded `PhoneSetup.Ready`, replaced the whole
shop with a checking screen, and prevented local work. A real local-Firebase
MainActivity regression reproduced the missing Stock search while the marker
read was deliberately delayed.

- Within the same signed-in membership and open Room generation, a successful
  server marker/membership transaction records the verified shop identity.
  Same-grant Offline/Verified rechecks retain the workspace and previously
  permitted local writes under that exact identity. Route and search survive.
- A separate server-proof flag pauses foreground remote sync and new online
  checkout or authority requests until verification succeeds. Cached grant
  status never substitutes for network detection. Actual offline checkout is
  still limited by the primary-device authority and ledger.
- A denied or unknown server response invalidates the proof; marker dataset
  or epoch change blocks the workspace until a safe new setup/generation.
  Account/role/permission and Room generation changes discard the old session.
  Cancelled or stale reads cannot publish a result. A later disconnect cannot
  erase a known mismatch.

This change preserves an already verified in-process workspace. The explicit
per-device durable grant proof for new-mode cold offline startup and the safe
replacement/epoch rebase are covered in the subsequent setup/recovery work.
No hosted state or deployment changed.

Verification: real MainActivity + local Firebase reproduces the missing search before the fix, then both same-grant recheck and revocation UI tests pass. 71 more focused API37 tests (including four existing marker/permission/stale-response regressions), 160 JVM, 229 Functions, debug APK/test APK, lint and exact Room v1 pass.
