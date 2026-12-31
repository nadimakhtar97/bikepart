# BikePart Approval Hub — architecture and phased implementation proposal

**Date:** 31 Dec 2026 · **Status:** Approved by Nadim, 31 Dec 2026 at 13:35 IST. Implementation is phased; no hosted activity authorized.

## 1. Goal

A user should never need to copy a phone code, search for an administrator's contact, or leave BikePart just to request authorization. A user taps a contextual action, the system locates the people who can approve the specific request, and recipients see it both in Android notifications and an in-app center. The user receives the decision and the verified result. One system will support new approval types later.

**Non-goals:** Replace the primary stock writer, add multi-shop navigation, make every checkout manual, or build an unrestricted no-code authorization engine. An ordinary authorized secondary checkout remains an automatically processed operational request, not a human approval request.

### Approaches considered

| Approach | Trade-off |
| --- | --- |
| Separate per-feature approval screens and pushes | Fast initially; duplicated routing, audit, retry and authorization bugs. |
| Common approval engine with typed policies (selected) | Reuses lifecycle, inbox and delivery; each operation retains its specific security rules. |
| Arbitrary role/workflow rules editable by clients | Flexible, but difficult to reason about privilege escalation. Not suitable now. |

## 2. Current BikePart findings

- Existing membership signup writes a verified, inactive pending membership; the Admin membership screen approves it. `functions/src/member-alerts.mjs` sends a specific pending-member FCM message to active Admin device tokens.
- `FcmTokenRegistrar`, `BikePartMessagingService` and `MainActivity` currently handle that one notification type. Firebase Messaging is configured for Release; Connected Staging currently removes POST_NOTIFICATIONS and does not have the same messaging integration. Test messaging through a fake transport and explicitly enabled Staging variant before a real push rollout. Offline Staging remains network-free.
- `ShopRole` and `ShopPermission` already represent Admin, Owner, Staff, pendingApproval and scoped edit/receive/correct/checkout/read-sales rights. Owner has Checkout; explicit grants vary. Administrative powers are not interchangeable with shop permissions.
- `PrimaryDeviceControls` separates Register this phone, manual code selection and Activate this phone. `preparePrimaryAuthority` checks current Admin, enrolled installation and enrolled user's Checkout grant, dataset/epoch/fence, empty first baseline or verified retirement of the old primary. It prepares; it never activates. See ADR 0012.
- Reuse these validated domain services. Do not use a privileged notification worker to impersonate an approver or construct a parallel permission/primary writer.

## 3. End-to-end experience

```mermaid
flowchart LR
  U[Requester in BikePart] -->|Typed request + reason| API[Authenticated Approval API]
  API --> P[Server policy registry]
  P --> DB[(Approval record + audit + notification outbox)]
  DB --> IN[Authorized in-app inbox]
  DB -->|Retryable delivery| FCM[FCM generic alert]
  IN --> A[Eligible approver]
  FCM -->|Tap opens specific request| A
  A -->|Review + approve or reject| API
  API -->|Re-check policy and exact target| D[Existing domain operation]
  D --> DB
  DB -->|Decision and verified outcome| U
```

**Primary device example**

1. Owner signs in; Admin has approved shop access. Owner has Checkout.
2. On the intended connected phone, More → Sync status → Primary checkout phone → Register / Request primary access. Enrollment proves possession of the device's existing Keystore identity. The app automatically attaches the registered installation and current verified scope. Display a human-readable device name and optional reason; no code copy.
3. Requester sees “Waiting for Admin approval”. The authorized Admin(s) receive a generic OS notification (“New approval request”) and an unread Approval Hub entry. Sensitive details are fetched inside the app only after fresh authorization.
4. Admin sees the requester identity, requested phone (model/nickname clearly a descriptive label, not security evidence), the operation, current primary status and consequences. Approve/Reject is explicit. Rejection may include a short reason.
5. For a shop without a primary, successful approval invokes the existing preparation contract with the actual approving Admin's identity; the request shows “Approved · Phone selected, activation required.” Owner sees a notification and can open the activation screen directly. The same phone must complete verified setup; only “Primary phone ready” enables authority.
6. If the old primary is active, selecting another phone is not silently allowed. A separate replacement request can lead the authorized Admin to confirm the existing drain workflow. New selection must wait for verified retirement. Lost-phone recovery still requires physical retirement and reconciliation before another installation can activate. A notification or approval is never an offline grant.
7. A user who already owns authority for an operation can use the existing authorized direct path; do not force a sole Admin to approve their own request. A request cannot self-approve.

## 4. Core modules

| Component | Responsibility |
| --- | --- |
| Approval API (Firebase callable) | Authenticated create/list/detail/decision/cancel/result endpoints, strict typed validation, bounded pagination, idempotent operations. |
| Policy Registry | A versioned, server-owned definition per allowed type: who may request, who may see/approve, target/resource scope, payload validator, expiry, conflict key and execution handler. Unknown types/versions are rejected. |
| Decision service | Transactionally validates current requester/approver, pending state, original exact payload, current resource revision/epoch and separation of duties. First authorized decision wins; changes invalidate stale requests. |
| Domain operation adapter | Reuses existing membership or primary-authority operation and its validation. No arbitrary callbacks or client-supplied executable actions. |
| Notification outbox/dispatcher | Durable event IDs, recipient resolution and revalidation, bounded fan-out, retries and invalid-token cleanup. FCM is a hint, not proof of delivery or authorization. |
| Android Approval Repository | Observe minimal user-specific wake hints; fetch authorized pages/deltas and details. One request identity and honest pending/result, across foreground and restart. |
| Approval Center and notification router | Common Material 3 list/detail UI and deep-link router, read/unread separate from decision status. Type-specific summary and action guidance. |

### Example policy definitions

| Type | Request eligibility | Approver | Validated effect |
| --- | --- | --- | --- |
| PRIMARY_DEVICE_SELECTION (first vertical slice) | Active Checkout user with verified own enrolled installation | Active Admin other than requester | Prepare exact installation, not activate, at current permitted authority state. |
| SHOP_ACCESS (second slice) | Verified authenticated pending applicant, existing shop | Active Admin | Approve pending membership with explicitly reviewed allowed role/grants; pending accounts cannot see shop. |
| PERMISSION_CHANGE (next) | Active member requesting specific allowed existing permission(s) | Active Admin or future explicitly scoped approval capability | Grant only enumerated permissions the server permits; cannot grant Admin or enlarge the approver's delegation authority. |
| PRIMARY_DEVICE_REPLACEMENT (next) | Eligible active member, verified target installation | Active Admin | Start or guide normal drain after explicit review; lost recovery remains separate and manually reconciled. |
| Future types | Per-type | Per-type current role/capability and resource scope | e.g. approved discount or stock correction. Must invoke strict existing stock/receipt protocol; never create a second writer. |

Adding an approval type requires a reviewed registry entry, payload schema, domain adapter, localized summary/labels and positive/negative tests. Existing inbox, notification transport, pagination, audit and state machine do not need a duplicate implementation. Approver recipients are not supplied by requesting clients. Initially one eligible approver decides; schema allows distinct decision records and later quorum policies, but no speculative multi-step workflow is implemented now.

## 5. Storage and state model (proposed)

Server-owned Firestore paths scoped to the fixed shop:

- `approvals/{requestId}`: schema/policy version, type, requester UID, authenticated installation binding where needed, validated canonical target and scope, immutable sanitized reason, creation/expiry timestamps, state revision, decision metadata, separate execution state/result reference. Preserve only data necessary for review and audit.
- `approvalEvents/{eventId}` (or bounded child records): append-only state transition history, actor, time, request/revision and outcome. No tokens, secrets, raw key proof, complete customer details or receipt contents.
- `approvalNotificationOutbox/{eventId}`: server-owned delivery intent and retry metadata. Recipient and token scoped, deduplicated logical event. No client writes.
- `approvalInbox` is a **server-derived** bounded, permission-scoped projection/query, not a client-writable authorization list. Prefer callable list/detail and minimal per-user wake signals; any optional materialized projection must not disclose sensitive details after permission changes. In-app unread state is independent of authorization and can be stored per UID.
- A server-owned active-conflict index or transactional canonical subject key prevents two pending requests for the same type/subject/scope; repeated same operation ID returns the same request rather than creating more. A new attempt after terminal result requires a new identity.

All paths default deny direct client accesses except narrowly scoped wake/read-state rules if needed. Server APIs check current membership and permissions, not a cached role or client claim. Pending applicant exception allows reading only that authenticated user's own access request, never the shop inbox.

### Lifecycle

```text
Local draft (offline, not submitted) → PENDING (server receipt)
 PENDING → REJECTED | CANCELLED | EXPIRED | INVALIDATED
 PENDING → APPROVED (decision is durable)
 APPROVED → EXECUTION_PENDING → COMPLETED
                         └────→ BLOCKED / FAILED (reason; safe retry or new request)
```

For operations that can atomically commit decision and domain effect in the same Firestore transaction, do so. Still expose distinct decision and effect fields: e.g. selected is not activated. For longer operations the decision creates a durable execution command keyed to that request/revision. A worker may retry only its own authorized command, rechecking exact context and never inventing a grant. Domain operations must be idempotent. If conditions change before effect, stop and expose reason; require fresh approval if the target/context changes. No blind retry with a new ID. Append event and notification intent atomically with state transition. Duplicate dispatch may occur; client deduplicates by event ID. No exactly-once FCM delivery promise.

## 6. Notification and offline behavior

- Receive requests in a single app Approval Center (bell with unread count; My requests and Requests to review; filters Pending/History). Read detail shows current status, explanatory context and appropriate actions. Pending badges never suggest a permission has been granted.
- When app is foreground, refresh an authorized inbox on wake/FCM. Background OS notification launches that request through a verified in-app route; if signed out, authenticate first, then resolve under that account. Stale/wrong-account link fails closed.
- FCM message contains an opaque event/request identifier and generic text, not names, phone codes, private prices, stock quantities, customer data or receipt details on the lock screen. Approve/Reject occurs only inside authenticated app, not blindly from notification action.
- Reuse and harden token registration: installation/account binding, token rotation, best-effort unregister on logout, current approver selection at send time, prune terminal invalid tokens, bound retry/fan-out. Device switching cannot gain access from a stale push. A delivery failure must not lose the request; inbox remains authoritative.
- Offline user can write a local request draft, clearly “Not sent”. Submit requires authenticated verified connectivity; approval and privilege changes are online only. No cached approval may unlock stock or private access. On reconnect submit the same stable ID and show the server result; process death, notification denial, no FCM token and push delay remain safe.
- If no approver currently qualifies, retain visible “No approver available” without widening access; reevaluate routing when rights change. Rate-limit and de-duplicate requests/pushes. Expiry is server-time, enforced transactionally even if cleanup has not run.

## 7. Authorization invariants

1. A notification is information, not authority. Requester, approver, shop, scope, type and target cannot be forged or swapped by a client. An authenticated current approver may approve only the exact request and version they reviewed.
2. A caller may request a permission they lack; that request never grants it. Pending accounts only use the narrowly defined onboarding exception. A user cannot approve their own permission escalation. Admin's existing direct operations stay guarded.
3. Resolve eligible approvers from current server membership/capability, never from requester-supplied role or recipient IDs; recheck at list, detail, decision, execution and notification delivery. Race two Admin decisions: one terminal transition and at most one domain effect.
4. Bind primary-device requests to existing enrolled installation and proof of possession, current dataset/liveEpoch/checkoutFence and expected current authority. Never store a user-editable phone model as security evidence. A second phone with the same account cannot inherit the first phone's key or authority.
5. Preserve one-writer stock protocol, primary activation and fence checks. Active old primary cannot be displaced by the generic engine. No automatic checkout approval for each secondary sale. No direct client stock/receipt writes.
6. Server-side deny unknown/malformed payloads, cross-shop requests, stale or revoked identities, stale requests, oversized reasons and duplicate/cancel races. Limit lifetime, list size and audited retention; specify retention before launch. Logs use fixed outcome codes without customer data, keys or device identifiers.
7. Only approved, authorized users can fetch sensitive details. Immutable audit and non-PII notification signals survive push and process failures. Room v1 pre-release remains; if local persistence is needed, store minimal scoped drafts/cursors and exclude sensitive authorization state from backup. No hosted reset.

## 8. Phased plan (reviewable PRs)

| Phase | Build | Acceptance |
| --- | --- | --- |
| 1. Foundation | ADR, policy registry, contract schemas, in-memory tests; authorize only explicitly supported types, default deny; no live activation | Unknown types, malformed inputs, permission combinations, expiry, cancel, duplicate request-ID and immutable payload tests pass. |
| 2. Durable approvals | Callable endpoints, Firestore transaction storage, decisions/audit, outbox and scoped inbox access; local emulator tests | Cross-user and wrong-role reads/decisions fail; concurrent approvals/retries and expiry produce one decision/effect; no direct writes; no hosted changes. |
| 3. Primary-device vertical slice | Bind verified enrolled installation; integrate preparation with decision using an authenticated Admin; real local Android owner→admin→owner flow; no manual code required | Admin sees target, selects valid phone; Owner receives result and activates via existing verified setup. Active old primary cannot be displaced. Signed wrong device/revoked member/stale epoch rejected. |
| 4. Shared notification and UI | Modern Material 3 Approval Center, unread and history, context CTA, deep link, reusable delivery driver and generic FCM; mockup review before layout; fake/emulator delivery first | Foreground/background, notification permission denied, process death, duplicate/reordered/cancelled event, sign-out/account switch, dark/light, 320dp and 200% font, predictive Back. Real signed two-device Staging push requires explicit rollout approval. |
| 5. Expand types | Integrate shop-access approval, permission change and ordered primary replacement using existing services; retire redundant feature-specific request UIs once parity proven | Pending applicant isolation, immutable approved roles, explicit permission bounds, old-device drain/lost recovery safety and original single-writer regression pass. |
| 6. Production readiness | Review rules/App Check feasibility, privacy, cleanup/retention, observability, bounded fanout/cost, regression and signed candidate; document how a future type is added | All local JVM/Functions/rules/instrumentation and fresh CI green; physical Staging tests across two phones and hosted deployment/production rollout separately approved. |

**Verification matrix:** All types: allowed/denied requester and approver, stale grant, request expiry, duplicate ID/conflicting ID, first terminal decision wins, revoked approver, simultaneous approval/cancel, replay/response loss, invalid version, oversized input and account switching. Domain effect: primary authority still inactive until activation; old authority remains fenced; stock/receipt counts unchanged on denied requests. Delivery: no token, notification denied, network loss, process killed, token rotated, old account, redelivery and unread reconciliation; local fake delivery is not real FCM evidence. Standard Android build, lint, actual emulator and backend tests separately reported. No main merge or hosted release implied.

## 9. Decisions to confirm before implementation

- Approve this detailed design, including one current eligible approver per request, no self-approval (direct pre-existing authorized Admin action remains possible), explicit approval only inside app, and primary selection first.
- For production operational policy, propose per-type expiry and bounded retention during implementation review; do not silently grant new approval capabilities. Replacement starts safe recovery/drain, never bypasses it.
- UI mockup review before broad design work. Keep the current strict primary design and existing simple one-shop workflow.

Next: once detailed spec is approved, turn phases into focused file-level test-first PR tasks and execute sequentially. Existing production-readiness audit remains separate. No product code or Firebase changes in this design document.
