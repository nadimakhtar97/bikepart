# Approval Hub: select the primary phone without copying a code

An Owner with Checkout permission creates a stable request signed by the
phone's real enrolled P-256 Android Keystore key. The Admin receives the
authorized inbox record and reviews it. A successful approval now invokes
the existing primary preparation operation in **the same Firestore
transaction** as the decision, audit and outbox event. The actual approving
Admin is verified, as is the original enrolled requesting user; no worker
pretends to be Admin.

Approval means the chosen phone is **selected / preparing**. It is not an
active grant: the Owner must still independently verify the stock baseline,
sign activation and commit the local Room proof. An older active phone
cannot be displaced by an approval. If a nonempty legacy baseline or another
existing domain precondition prevents preparation, the approval result
truthfully says blocked, without modifying stock or authority. A new request
requires a fresh safe context. Two requests for different phones racing
can select only one. Exact decision retries do not create another
preparation or wake event.

The Android signed client uses a bounded, verified callable transport
and strict typed response parsing. It reuses the existing protected
Keystore and JSON canonicalization; the new approval route is enabled
**only in the explicitly guarded local emulator harness**, not in hosted
Staging or release. Existing direct Admin selection remains available and
idempotent. No UI or notification dispatch is enabled yet.

## Actual verification

- RED: approval previously left execution pending and no primary preparation.
  New 10 local Firebase tests passed (one atomic selection, rejected and
  cancelled records, old baseline blocked, different-device race, retries,
  signatures, authorization, inbox and expiry).
- Local real callable HTTP Node integration 1/1: blocked baseline, authenticated
  Owner request/Admin decision, receipt retry, separate activation and
  existing stock/sale lifecycle. The local-only harness shares the same
  strict project/emulator guard.
- Primary-enabled Debug real Android test (1/1, 59.078 s) passed: actual
  Firebase Auth owner and Admin, Android Keystore proof including Unicode,
  slash and quote text, lost create response, authorized inbox, denied
  self-approval, atomic selected state, same decision retry, Owner sees
  approval, no local authority until separate signed activation; existing
  Room/stock/receipt/replacement exercise remains. The test initially
  failed to compile without the approval transport/client.
- Full 280 Functions unit, 120 local backend integration and 34 Firestore
  rules tests pass, no skips. 165 JVM and app/device builds pass; lint
  and fresh hosted CI checked separately.

This is not a deployed approval feature. Next: approved visual UI mockup,
shared in-app notification center, safe deep links, token binding,
dispatch/outbox retry and then additional policy types. External physical
two-phone push and hosted rollout require separate approval.
