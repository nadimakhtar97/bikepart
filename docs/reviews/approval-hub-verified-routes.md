# Approval Hub: authenticated in-app inbox and decision route

The approved notification screens now have real routes in the app's guarded
local development build: **More → Notifications → request**. The app asks the
approval service for its inbox; the server determines whether this account
may review requests. Android does not assign approver eligibility based on
a hardcoded list of roles. The first policy still requires Admin approval
for primary selection; a future reviewed policy can change routing without
changing the tab implementation.

The server returns only bounded current requester name and role to people
already authorized to read the request. The request reason and device
description remain in the authenticated inbox, not a lock-screen push.
No email/phone or arbitrary profile fields are returned. History and
pending pages share the existing bounded cursor.

Remote approval work requires the exact current verified account,
shop/dataset, live epoch, checkout fence and active Room generation.
The UI discards records during unverified access and on account changes.
A decision uses the exact displayed request revision; no self-approval
or duplicate concurrent mutation. After a response (including an uncertain
result), the app fetches the latest server state before enabling another
action. A reviewer cannot activate someone else's phone. A requester
may activate only when the separately verified existing primary setup
says this exact phone and authority epoch are ready; a finished
activation is shown only when the local verified grant exists.

Both routes use the shared Navigation 3 owner: protected ordinary
navigation is immediate; predictive Back remains supported for both
destinations and is blocked during a mutation. Existing checkout and
stock authority are unchanged.

**Runtime is local only.** Normal Debug without the explicit primary
emulator flag, Staging and Production do not expose this feature. The
additional callable exports exist exclusively in the guarded localhost
demo-bikepart-ci development harness. No hosted function, permission,
data reset or FCM configuration is changed.

## How to review

The real Android instrumentation fixture uses independent, authenticated
local Owner and Admin accounts. The Owner signs a legitimate enrolled
device request; the Admin opens More → Notifications, sees the authorized
name/device/reason, and approves. The test verifies the Owner can read the
confirmed backend status and the reviewing Admin has no activation action.
It also exercises the existing shared navigation and actual inbox history.
The source-only Owner-request creation UI and durable submission recovery,
notification registration/delivery, and real hosted two-phone acceptance
remain subsequent steps.

Verification: 280 Functions unit, 129 local backend integration, 34
Firestore rules, 167 Android JVM, Android app/test APK and lint pass.
Actual local Android tests include the signed Admin route, five
presentation tests and shared predictive Back across 34 route examples.
A further exact routed test passed after setting access Offline (the request name and Approve action disappeared), reverifying, approving, and viewing the current History entry. No protected offline approval action remained. The full seven-case set passed; the extended real route test passed again (15.388s).
