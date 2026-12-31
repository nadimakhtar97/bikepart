# BikePart Approval Hub Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox syntax for tracking.

**Goal:** Replace phone-code sharing with reusable, permission-aware approval requests, an authenticated inbox, and notification result routing.

**Architecture:** Server-owned typed policy registry plus transaction-backed request lifecycle. Domain adapters invoke existing authoritative operations; notifications cannot grant privileges.

**Tech Stack:** Node 22 ESM/Firebase Functions and Firestore; Kotlin/Compose Material 3, Firebase Auth, WorkManager and FCM for the approved Android variants.

**Spec:** [Approved design](../specs/2026-12-31-approval-hub-design.md).

## Global constraints

- Strict primary writer, verified stock setup and drain/retirement remain unchanged. No independent secondary writer, no client self-granted privileges. Pending access recheck is not offline authority.
- Registry explicitly enumerates supported types; versioned contracts and exact shapes; current authoritative roles, no self approval; direct authorized Admin operations remain.
- Stable request ID, immutable target, current resource scope/epoch, one decision per request revision, server time, bounded payloads, no PII in notifications/logs.
- One eligible approver; no quorum workflow yet. Proposed primary-selection expiry 24h enforced against trusted server clock; expiry/retention policy reviewed before hosted rollout.
- Approval is not execution nor device activation. Notification is a hint only; no FCM exactly-once claim.
- Room v1 pre-release. Isolated local synthetic tests. No data resets, hosted services/IAM, Production activation, main merge or release publication. Use focused reviewable PRs, no merge without explicit approval. Broad UI mockup approval before implementation.

## Review focus
- Client adds role, UID, recipient, effect or arbitrary type to payload: strict rejection.
- Same UID on another phone: certificate/proof binding, never a public ID alone (phase 3).
- Two reviewers, cancel, retry or expiry race: one current revision and domain effect (phase 2/3).
- Permission revoked between notification and decision: list/detail/decision revalidate current member (phase 2/4).
- Push denied, stale deep link/account switch, duplicate delivery or app restart: inbox remains correct, no grant from notification (phase 4).

### Task 1: Pure policy and lifecycle foundation (PR 1, no runtime export)

**Files:** Create `functions/src/approval-policy.mjs`, `functions/src/approval-state.mjs`, `functions/test/approval-foundation.test.mjs`, this plan and approved design; modify `functions/package.json` to include test.
**Interfaces:** policyFor(type,version) returns the server-owned policy; parseApprovalCreate(input) returns normalized immutable canonical shape; mayReviewApproval(record, actorUid, member) checks current eligible approver. createApproval(input, trustedContext) returns a plain pending record; assertSameApprovalRequest(existing,input,uid) validates duplicate identity; approvalConflictKey(record) gives stable subject+scope key. decideApproval(record,command,context), cancelApproval(record,expectedRevision,context), expireApproval(record,now), invalidateApproval(record,expectedRevision,now) return new records with monotonic revision, separate effect. Context is trusted server-fetched identity/role/time, not client JSON, and create/approve validates primary request enrollment and authority scope. Only primary selection v1 supported here.

- [x] Write tests: unsupported/malformed/oversized/forged fields, duplicate canonical ID and conflict key, active owner/staff checkout, admin-only review and self denial, stale authority context and revoked requester/approver, exact revision, expiry, cancel/reject, approved effect pending and no mutation of original fields.
- [x] Run `node --test functions/test/approval-foundation.test.mjs`; expected RED missing new module.
- [x] Implement pure typed policy/lifecycle with no Firebase runtime export and no direct writes. Use existing requireAuthorityScope/requireCheckoutMember to avoid role drift; enrollment and proof must be verified server-side in later task.
- [x] Run focused suite and full pinned Functions unit suite; expected all pass, no skipped tests.
- [x] Commit phase-one source, documentation and regression tests; request CI (#426, both checks passed).

### Task 2: Durable storage/callables

**Files:** new `functions/src/approval-store.mjs`, `approval-auth.mjs`, `approval-command.mjs`, `approval-device-proof.mjs`, `approval-callable.mjs`, `approval-inbox.mjs`, corresponding unit and local emulator tests; Firestore rules explicit deny for internal approvals/events/outbox/conflict keys and chronological inbox indexes.
**Consumes:** Task 1 policy/transition contracts. **Produces:** create, detail, list, decision, cancel, expiry, durable event+outbox transitions; stable revision and exact payload. Typed operations only, no production export. Ruling: server proof verification moves into Phase 2, since a durable create endpoint must never accept an unverified proof flag. Phase 3 implements matching Android signer and the existing primary preparation domain transaction.
- [x] Red→green transaction tests: duplicate ID same/changed payload, concurrent approval/cancel, duplicate pending subject, exact revision, expired state, role revocation, cross-user read, scope change, no direct client access.
- [x] Implement transaction service; fetch authenticated actor/current membership and resource snapshots in the transaction. Persist request/active-key/event/outbox atomically. Cursor-bounded authorized inbox; no global client listener for sensitive data. Return exact same result on identical retry; conflicting retry denied.
- [x] Emulator verify actual Firestore transactions/rules plus unit suite (280 unit, 117 integration, 34 rules); open stacked focused PR.

### Task 3: Primary selection adapter and local E2E

**Files:** `primary-checkout-authority.mjs` validated preparation helper; new `approval-primary-device.mjs` proof/adapter; callable local harness; Android `sync/ApprovalClient.kt`, `ApprovalRepository.kt`, `sync/PrimaryDeviceSetup.kt` and tests.
- [x] Add P-256 signed request purpose domain separator binding authenticated requester, exact canonical request, installation and live scope. Verify key and enrollment in server transaction. Wrong same-account phone, replay, revoked grant, stale epoch and active old primary must fail.
- [x] Reuse primary preparation validator in same transaction as decision; no worker impersonation or stock activation. Preserve original direct Admin path. Result selected/preparing and local separate Activate this phone. Actual local HTTPS and Android instrumentation passed, including response loss and Unicode proof. Open focused PR.

### Task 4: Approval Center and notifications

**Files:** Android `ui/approval/ApprovalCenter.kt`, `ApprovalRequestDetail.kt`, shared router/repository + existing navigation/notification entry; server `approval-notification-outbox.mjs`, token registration and scoped hints; tests.
- [x] Share and obtain mockup approval before visual implementation (Nadim approved 31 December 15:12 IST).
- [x] Phase 4B presentation: To review/My requests, pending/history filters, review and result pages, reject reason, status colors, large-font layout and actual emulator screenshots.
- [x] Phase 4C: authenticated inbox/details and decision route in guarded local dev harness; server-derived reviewer capability, bounded requester description, exact current-scope mutation and separate activation presentation. Actual Android Admin route and shared predictive Back tests.
- [x] Phase 4D: Owner request from Sync status, no code sharing in approval mode, private durable exact submission/retry and separately verified activation.
- [x] Phase 4E: authenticated, signed, notification-only installation binding; token uniqueness, account switch, rotation, expiry and bounded challenge issuance tested locally. No FCM delivery or hosted callable activation.
- [x] Phase 4F1: strict opaque hint parser, installation-local registration metadata, bounded persistent dedup, token/account/scope rotation and stale response protection. Tested with synthetic registration result on Android.
- [x] Phase 4F2: verified notification-tap routing into real Owner request detail, fresh server lookup, exact binding/account/scope checks and consumed-intent recreation handling. Actual Android + local Firebase flow, synthetic intent only.
- [x] Phase 4F3: opaque local delivery with account/install/expiry rechecks, actual generic private Android notification, inbox/detail wake and local permission-denial fallback. Release receiver source gated; actual provider registration/variant check pending.
- [x] Phase 4F4: verified workspace binds notification-only installation, reuses current token, clears foreign account on sign-out/switch, provider callback source connected and compiled without Production configuration. Actual local Android + signed Firebase registration, no provider token/hosted push.
- [x] Phase 4F5: separate inactive Staging callable/notification dispatcher package, purpose-specific planned keyless identities, bounded leased event and retry handling, no normal index export. Actual provider delivery still requires explicit rollout.
- [ ] Notification badge/deep-link routing, current-account notification registration and real delivery handling.
- [x] Phase 4A: server-only leased notification outbox with bounded due query and fan-out, live eligible-recipient checks, opaque event/binding hints, retry/expiry and conditional token prune. Synthetic bound-device tests only; no hosted trigger.
- [ ] Complete reusable generic FCM event routing, no PII; current eligible recipient resolution, account/installation binding, expiry, bounded retries and duplicate events. In-app authoritative fetch survives FCM disabled. Fake local messaging and actual emulator tests for foreground/background, account switch, notification denial, process restart, 320dp/200%, predictive Back.
- [ ] Keep Offline Staging disconnected; Connected Staging notification integration only explicit variant; real hosted push separate approval.

### Task 5: Expand types

Phase 5A backend: [typed shop-access policy and minimal pending status](../../reviews/approval-hub-shop-access-backend.md). Android mixed types/onboarding and notification parity remain; no hosted activation.

Phase 5A Android: [pending-only status transport](../../reviews/approval-hub-pending-android-client.md). Existing active Approval Center requires a typed mixed-record adapter before onboarding is exposed. [Mixed typed read/review transport](../../reviews/approval-hub-mixed-android-client.md) verified; UI presentation and pending request submission remain.

**Files:** type policy and adapter modules, existing member signup/admin review, permissions, primary replacement flow. Add types independently in dependency order.
- [x] SHOP_ACCESS own verified pending applicant, exact Admin review/grants, shared audited IAM admission and authoritative access refresh locally verified. Legacy notification retirement remains separately gated on hosted delivery parity.
- [x] PERMISSION_CHANGE exact missing known grant delta, immutable server-derived prior revision, no self-grant/role change, current verified Admin/scope, durable retry and actual local UI proof.
- [x] PRIMARY_DEVICE_REPLACEMENT authorizes normal drain only with explicit review; separate retirement, selection and activation stay constrained; lost recovery remains physical.
- [x] Full local authority, permission and live-sync suites plus actual Android scenarios; [exact combined evidence and visual review](../../reviews/approval-hub-permission-change.md).

### Task 6: Readiness, review and gated rollout

- [x] Document local security review, type extension, failure/status, bounded cost/retention proposal, operations/rollback and App Check feasibility/physical limitations: [readiness review](../../reviews/approval-hub-readiness-review.md). Real attestation/retention activation require separate approval.
- [x] Re-run full local Node/IAM, backend, Rules, Android JVM/build/lint and actual Android integrated scenarios, preserving one-writer and recovery invariants.
- [ ] Fresh Android, Functions and IAM CI per exact PR head before ordered develop merges.
- [ ] Report exact PR sequence, outstanding physical two-device and authorized hosted notification/activation checks. Never imply deployment, merge or Production-ready before separate approvals.

Each phase revalidates exact current develop and relevant earlier PR heads before work; stacked PRs may be reviewed separately, never merge a child before its parent.
