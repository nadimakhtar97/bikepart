# Approval Hub: reliable notification delivery (Phase 4A)

An approval request and its notification intent are already recorded together.
This change adds an inactive, server-only delivery worker. It checks the
current approval revision, shop scope and eligible users **when sending**, not
only when a request was originally created. A revoked Admin no longer
qualifies; a result is sent only to its requester. If there is nobody with a
current registered device, the request stays visible in the authorized inbox
and the signal can be retried when a device becomes available.

The worker claims at most 25 device bindings at a time, with a two-minute
lease to avoid ordinary concurrent sends. A bounded due query returns up to
20 events. It resumes via a cursor, retries transient errors up to five times
per page with backoff, and waits 15 minutes before rescanning an empty
audience, up to the event's expiry. A terminal result has a 24-hour hint
lifetime. A superseded revision or changed shop fence is not sent. A known
unregistered token can be removed only if its binding is still unchanged;
a concurrently rotated registration is preserved. Tokens are private
server-owned documents and their raw field is not indexed.

The message is a short-lived data-only hint: kind, opaque event ID, and
opaque installation binding ID. It contains no descriptive text, user
identity, device label, reason, stock information or permission grant.
The Android client must check the current account/binding and retrieve
authorized details; a notification cannot itself approve anything. **DISPATCHED**
means the messaging service accepted at least one hint, not that a person
received or read it. Lost responses and abandoned leases can repeat hints;
the inbox is the source of truth and client deduplication remains required.
An already in-flight hint cannot be recalled when access is revoked.

Notification binding is independent of Checkout enrollment so future
permission requests can work even for users who do not have Checkout.
This PR defines the private binding record and validates its key, account,
scope and expiry; the tests seed synthetic bindings only. Authenticated
binding registration, token uniqueness/rotation, local account-switch
handling, UI, scheduling, current-member onboarding exceptions and actual
FCM transport remain later integration steps. Neither the worker nor a
trigger is exported from a hosted entry point; no real push is sent.

## How to review

Run the local Firebase integration test suite. The approval-store tests
exercise current approver routing, no eligible device, obsolete/expired
signals, result routing, duplicate concurrent workers, transient retry,
conditional invalid-token pruning, bounded pagination, retry exhaustion,
and abandoned lease recovery. The existing direct-access test includes
approval notification bindings. Actual local tests: 280 Functions unit, 128 backend integration
(including 18 approval-store cases), 34 Firestore rules; all passed, no
skips. Android source is unchanged; Android build/device tests were not
re-run for this backend-only change. No Android UI or real push is claimed.

References: [Firebase registration management](https://firebase.google.com/docs/cloud-messaging/manage-tokens),
[FCM message types](https://firebase.google.com/docs/cloud-messaging/customize-messages/set-message-type),
[FCM error codes](https://firebase.google.com/docs/cloud-messaging/error-codes).
