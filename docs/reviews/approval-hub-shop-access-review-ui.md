# Typed Shop Access review UI (Phase 5A, local candidate)

This stacked draft completes the reviewed applicant conflict-state presentation
and connects the approved Admin review controls to the guarded mixed-record
Approval Center. The inbox and notification target resolve typed records rather
than assuming every request is primary selection. The current primary selection
review and separately verified activation path remain unchanged.

The reviewer explicitly picks Owner or Staff, no role selected initially.
Owner's inherited Checkout is shown locked on and is not silently added to a
Staff grant when changing roles. The submitted grant consists only of the
chosen role and explicit permission set, after a visible confirmation. Reject
reason is bounded by the same canonical validation as the server. Mutations
use the current scope and exact displayed revision; the UI refetches after an
uncertain response. Shop Access approval does not select or activate a phone.

The pending applicant now sees a different authoritative existing request
separately from an unconfirmed retained intent, may cancel the exact verified
pending request, and cannot retry a conflicting intent while another is
pending. Cancelling that record does not discard the retained submission.
Refresh always invokes the existing verified membership observer, because a
successful admission changes the member's authorization from the pending-only
status API to the active membership path. Neither a request result nor a push
hint opens the private workspace directly.

## Exact verification

- RED: the first Debug Android-test build failed at the missing new review
  composable. The first implementation exposed a Kotlin Compose labeled-return
  D8 codegen error; `javap` identified the non-local marker immediately after
  the new review call. A structured if/else removed the marker and the build
  succeeded without changes to dependency versions or build guards.
- `./gradlew :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug`
  passed (169 JVM tests, zero failures/errors/skips, APKs and lint).
- Actual synthetic API37 AVD: 4/4 presentation tests. Exact retry,
  approved-but-locked applicant, different pending conflict and cancellation,
  inherited Owner Checkout and exact Staff grant confirmed.
- `./gradlew -PprimaryCheckoutEmulator=true :app:assembleDebug :app:assembleDebugAndroidTest`
  passed. `demo-bikepart-ci` local Auth/Firestore/Functions only, loopback
  ports 9099/8080/5001 reversed to the AVD. No hosted credentials/deployment.
- `ShopAccessAdminVerifiedRouteTest`: 1/1 pass, real verified synthetic applicant
  creates request; Admin list/detail selects Staff and Receive stock, approves;
  resulting member is active Staff with exactly `receiveStock`; no phone
  activation action appears. Existing `ApprovalHubVerifiedRouteTest`: 1/1
  pass, signed primary request, notification-wake/permission-denial fallback,
  scope loss/recovery, approval and history.
- Run each real route test on a separate fresh transient demo Firebase instance.
  Initial unflagged APK correctly failed the local transport guard; a later
  combined run exposed a stale persisted anonymous fixture account (present in
  synthetic Firestore, absent from newly started Auth service) and an older
  pending row contaminating the prior primary test's empty-inbox expectation.
  Both independent reruns passed; authorization was not weakened and no hosted
  data was accessed.

## Remaining acceptance and rollout gates

This is not Phase 5 or 6 completion. Real applicant activity-level access
transition, responsive/dark screenshot comparison and notification parity are
still pending. Existing Admin direct-grant paths remain as specified; the IAM
provenance/revision writer and legacy pending alert migration require a
coordinated cutover, not duplicate grant logic. Permission-change and primary
replacement domain adapters, full suite/security audit, fresh stack CI,
physical two-phone and separately authorized hosted rollout remain open.

No Room migration, authority logic, direct member API, hosted Firebase,
Production runtime, main merge or release publication changed.
