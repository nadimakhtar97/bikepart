# Owner requests primary access without a phone code

The Owner signs in with Checkout permission and opens More → Sync status.
After the existing secure phone registration, **Request primary access**
opens a short reason dialog. Send records a signed request in the Approval
Hub; the app opens that request's status. No phone code or clipboard handoff
is required. The Admin reviews it in Notifications. Admin may still directly
select their own registered phone using the existing verified operation,
but other phones can use the review flow instead of pasted codes.
Approval Hub remains local-experiment-only; Staging and Production are unchanged.

On a disconnected phone the form is clearly Not sent and Send is disabled.
The Owner may type a local draft, but no approval, checkout, or stock
authority is created until access is verified and the current scope is safe.
An active other primary is not displaced by a new primary selection.
Normal replacement and lost recovery remain separate workflows.

Before the first network call, an atomically written private intent stores
the exact normalized request ID, reason, device and prior authority,
bound to the signed-in account and full shop/dataset/epoch/fence scope.
It lives in Android no-backup private storage; there is no new Room schema
or backup field. If the acknowledgement is lost, an explicitly retried
request reuses that same ID and payload. Its reason cannot silently change.
Only a matching confirmed response retires the retained intent. A corrupted
file fails closed. An unrelated account, scope or device cannot load the
previous request. The retained data is a draft intent, not authorization.
A local registered device may need to reverify enrollment after restart;
that is an idempotent proof, not a new primary grant.

Once the Owner receives an approved result, use Refresh (or later
notification-driven refresh) to fetch current status; only the separate
existing verified activation may enable checkout. The Owner result shows
Primary phone ready only after that local readiness is verified. No
hosted registration, push, deploy, main merge or permission change is made.

## Verification

Actual local Android instrumentation covers:
- Owner logs in, registers the enrolled Keystore key, requests access in
  the real Sync status UI (no code displayed); Admin approves through
  the real local Firebase service; Owner refreshes and activates; local
  authority remains absent before activation.
- Request dialog, exact retained retry and disconnected draft gating.
- Private retained intent survives reconstruction of its store, is
  isolated by account/scope/device, rejects changed and corrupt contents,
  and clears only on the matching confirmed request.
- The full existing signed checkout emulator exercise deliberately loses
  create acknowledgement, reopens this durable store and retries the
  same Unicode/slash/quote payload and request ID; separate primary
  activation and sale/replacement regression continues.

The final five Owner/presentation/storage tests passed (38.392s); the full existing signed checkout and durable response-loss test passed (74.859s). All 167 JVM, app/test APK and lint checks passed. Backend source is unchanged from #434. Rebuilding/reopening a store is not
a claim that Android process kill or physical two-phone push was tested.
FCM account registration, notification delivery/handling, new policy
types and the hosted rollout remain subsequent work.
