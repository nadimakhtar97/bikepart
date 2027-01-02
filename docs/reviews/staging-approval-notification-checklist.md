# Test Approval Hub notifications on two Staging phones

**Why:** A phone's notification permission and the server's delivery switch
are different. With hosted delivery switched off, the inbox can work even
though no push arrives. Verify those two paths in order, not by treating a
missing push as a failed approval or asking for delivery before enabling it.

## 1. First check the inbox, with delivery off

- Use two approved test phones and matching signed **BikePart Staging**
  APKs with the explicit [Approval Hub opt-in](../sync/connected-staging.md#explicit-approval-hub--iam-opt-in).
  Confirm the test project, build and Rules/Functions version with the
  operator. Never use Production or real sales, and do not clear app data.
- On phone A, sign in as the verified Admin. On phone B, use a synthetic
  pending applicant or active Owner/Staff with a missing known permission.
- Submit one request on B. On A, open **More → Notifications → To review**.
  Refresh if necessary. Review the named role and exact permissions, then
  choose **Approve** or **Reject**. Verify the outcome on B; a pending
  applicant must not enter the shop until membership verification completes.
  Active members can use **My requests**. For an applicant, use the waiting
  screen's status/refresh instead.
- Repeat while Android notifications are denied. Approval, rejection and
  in-app status must still work. Do not accept a different request, grant
  yourself a permission, or bypass the current verified account.
- Allow notifications on the test Admin phone, verify it remains signed in
  and ask the authorized operator to confirm the current installation's
  signed notification binding exists. Do not share the registration token.

At this point the server can still have delivery disabled. The binding and
in-app checks can pass without a real push; mark push **not tested**.

## 2. Test real push only after separate Staging approval

The operator must independently confirm the exact Staging-only notification
switch and test audience before a bounded test. This document does not
authorize changing hosted settings, triggering notifications for real users,
or deploying functions. Confirm that only the approved synthetic account
and installation are in the intended test audience; stop if that is unclear.

1. With A locked or the app in the background (not force-stopped), submit
   another synthetic request on B. Check if A receives **Approval update**.
   The generic message should not reveal the requester, grant, or other
   shop details on its lock screen.
2. Tap it on A. The app must verify the current account and load the
   authoritative request, not make a decision from the message itself.
   Check the request in the inbox if nothing arrives.
3. Deny the app's notification permission in Android settings. Confirm the
   inbox still works. Restore permission when done. Switch between approved
   test accounts; an old-account notification must never expose the other
   account's request.
4. For a retry, review the test event with the authorized operator. The
   initial event dispatch is immediate when enabled. The scheduled worker
   checks due/failed delivery every five minutes; that is a retry cadence,
   not a guaranteed arrival deadline. A disconnected or denied phone alone
   does not prove that the server's dispatch failed. Verify actual retry
   evidence and eventual receipt rather than manually replaying or editing
   the outbox or assuming silence is a retry.
5. If binding, account isolation, fallback, or real delivery fails, stop
   the test and have the operator return delivery to disabled. Do not relax
   access rules or enable Production. Keep Staging delivery enabled beyond
   the test only after the recorded checks pass and the rollout owner approves.

## 3. Save the result

Record candidate commit and APK hash, phone/Android version, account role
(no email or token), notification setting, expected request state, observed
in-app result, push result, and retry evidence if tested. Use **pass**,
**fail**, or **not tested** per check. Keep screenshots synthetic and free of
credentials. This is one part of the [physical Staging drills](../sync/primary-connected-staging-drills.md),
not release acceptance.

**Review evidence:** Current source uses More → Notifications, To review and
My requests, with a generic Approval update notification. The Staging entry
has separate approval/delivery gates and a five-minute retry schedule; its
notification runtime returns without dispatch if either gate is off.
The local [client gate review](approval-iam-connected-staging-gate.md)
contains emulator evidence, not physical delivery verification. No APK, real
phone, hosted setting or provider was changed or tested by this documentation
PR. See Android's [notification permission guidance](https://developer.android.com/develop/ui/compose/notifications/notification-permission)
and Firebase's [Android messaging setup](https://firebase.google.com/docs/cloud-messaging/android/get-started)
for the device permission and FCM prerequisites.
