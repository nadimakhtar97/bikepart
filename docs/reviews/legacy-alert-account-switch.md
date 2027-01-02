# Can the previous admin's phone still be targeted?

Keep [preflight gate 3](play-data-safety-preflight.md) open. If the old device row survives and the admin stays active, the legacy worker still selects that phone. A second staff registration for the same token does not displace it. This is a local targeting result only. Token survival, hosted delivery and visibility on a specific phone remain unverified.

## Reproduce offline after Functions dependencies are installed

Use the pinned Node version in functions/.node-version and run from the repository root.

```sh
node --test functions/test/member-alerts.test.mjs
```

The “legacy targeting” test calls the real notifyAdminsOfPendingMember with fresh in-memory rows and a recording fake per case. One new pending member triggers the following results.

| Simulated state before selection | Messages recorded |
| --- | --- |
| Signed out, active admin A's device row retained | 1 |
| Same token also stored under staff B | 1 |
| A inactive, both rows retained | 0 |
| Only B's device row remains | 0 |

This characterizes a risk. Replace the positive expectations with rejection checks when retiring the legacy path. The fixture assumes the rows and never runs Android, Auth, rules or FCM.

## Why the rows matter

- ShopApp.kt registers on a non-null access UID. Release FcmTokenRegistrar.register reads Auth when token retrieval completes. BikePartMessagingService.onNewToken also reads current Auth. Both skip a signed-out user. A callback seeing B writes for B. The checked-in Firestore devices rule requires the writer's UID but permits the same token under different members. Neither write removes A. GoogleAccountRoute.kt signs out and clears credentials without an explicit device delete. In-flight write timing is untested.
- [Firebase Auth signOut](https://firebase.google.com/docs/reference/android/com/google/firebase/auth/FirebaseAuth) clears the current user and cache. [FCM registration](https://firebase.google.com/docs/reference/android/com/google/firebase/messaging/FirebaseMessaging) identifies the app instance. Neither contract guarantees deletion of BikePart's member rows.
- memberPendingReviewAlert in functions/src/index.mjs calls [member-alerts](../../functions/src/member-alerts.mjs). It checks pending status and the sent marker, then reads every device of each active admin without checking age or current phone user. Success leaves the row. Selected provider errors can prune it. Revocation after selection cannot recall an in-flight alert.
- The mixed payload contains generic text and a pending UID. The legacy foreground handler checks permission before posting but skips account verification. [Android background delivery](https://firebase.google.com/docs/cloud-messaging/android/receive-messages) can put the notification in the tray and pass data in tap extras. A foreground check alone cannot cover this. MainActivity checks for the extra's presence and ShopApp restricts review navigation to admins. Targeting alone proves no access to applicant records.

## Owner decision before release

Prefer authenticated in-app review alone until a separately approved cutover can retire the legacy sender for all client versions, with no fallback to raw rows. Plan for queued notifications and existing tray entries. A best-effort delete on logout cannot cover offline exits or already selected messages.

Reuse the signed Approval Hub design only after confirming pending signups have equivalent coverage. ApprovalRuntimeConfiguration gates hosted notifications to opted-in connected Staging. Require one current account per installation and token, rotation and revocation, expiry, and a current grant check before sending. Send only opaque data hints. Invalidate local bindings and clear old alerts on account loss, retry exact unbind safely, and verify the current account, installation, binding and access before display and open. Suppress uncertain states.

ApprovalNotificationBindingEmulatorTest covers account replacement, stale replay and unbind. ApprovalNotificationDeliveryTest covers wrong actors, duplicates, late changes, denied permission and opaque taps. These cover the separate signed path. Before cutover require isolated evidence for signed-out and switched phones, offline logout, delayed delivery, rotation, revocation, foreground/background, permission denial and tap after switch. Require zero stale posts or old-account opens and a working authorized control. Runtime, rules, IAM and deployment decisions remain separate.
