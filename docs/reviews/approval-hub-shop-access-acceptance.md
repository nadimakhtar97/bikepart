# Shop Access actual visual and applicant acceptance

The approved 31 Dec Shop Access mockup had pinned standard-size actions,
semantically colored inherited Checkout, pending sign-out above the body,
and large-text controls continuing down the scroll. Compare against the
actual synthetic Android screenshots, not the concept images.

Baseline visual RED on #471: standard Admin Reject was below viewport, so
actual `ShopAccessVisualAcceptanceTest` failed 1/3; applicant screenshots
also showed the actions scrolling rather than fixed, duplicate pending lock
copy and non-semantic icon colors. Dark 320dp/200% review title was truncated.
Baseline real applicant MainActivity/observer test already passed 1/1.

Refinement uses existing shared approval layout: standard actions pinned
with explicit grant summary, role choice and permission order preserved;
large text/narrow widths keep scroll-following actions and full wrapping
route title. The inherited Checkout switch is still disabled and checked, now
semantic blue with lock icon. Applicant request has taller reason field,
lock icon, fixed Send and sign-out; pending has top sign-out, green completed
step and concise lock explanation, fixed Refresh/Cancel; approved completion
while membership verification is outstanding says “Verifying access”.
No authority, permission, request or account-session semantics are changed.

## Fresh actual verification

`./gradlew -PprimaryCheckoutEmulator=true :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug`
passed: 169 JVM tests with zero failures, errors or skips; Debug and test APKs,
lint. Only the explicit local demo flag is used for the real guarded route.

Actual synthetic API37 AVD: 7/7 presentation and visual tests, including pinned
standard actions, inherited Owner permission, exact Staff selection,
unconfirmed retry, conflicting pending request/cancel, and dark 320dp/200%
review/confirmation actions. Additional actual system font scale 2.0 test 1/1
passed, restored to 1.0. Screenshot comparison verified fixed footer, full
large title, locked blue Checkout and semantic status colors. The mockup's
exact spacing/icon drawings remain illustrative; runtime uses BikePart
existing components and tokens.

Real local `demo-bikepart-ci` Firebase services only: applicant MainActivity
1/1 proves synthetic verified email, pending-only real server request,
no private shop until approval, then actual `ShopAccessObserver` sees
verified active membership and normal app opens without primary activation.
Admin MainActivity 1/1 proves exact typed Staff/Receive stock grant via the
actual server callable and no activation. Test hooks in Hilt fixture bind
only those local synthetic clients and observer. No hosted credentials,
Firebase deploy, production data, primary activation, Room migration or main
change. Synthetic AVD and transient services stopped, old font setting restored.

This closes the locally verified applicant and Admin UI acceptance slice,
not the entire Approval Hub: IAM grant-writer provenance/revision integration,
legacy pending alert parity, Permission Change and replacement device types,
notification/hosted readiness and full Phase 6 security gates still remain.
