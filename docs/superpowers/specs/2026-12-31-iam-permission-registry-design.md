# BikePart IAM — centralized permission contract

**Status:** approved 31 Dec 2026. Nadim approved the plan and specification, explicitly requesting parallel implementation with isolated boundaries: “specs approved है implementation बिना conflict के... boundary के साथ start कर दो”. This authorizes source implementation, not a merge, release or hosted change.

## 1. What we want

One consistent answer to “who can do what?” across Android, Firestore, callable Functions and Approval Hub. Keep the simple single-shop experience: an Admin manages members; an Owner or Staff receives clear, granular capabilities; a missing requestable permission has an in-context Request access action, not a phone code or a separate approval engine. Add future permissions intentionally with a stable identity, explicit enforcement, audit and tests. Preserve the approved primary-only stock architecture.

## 2. Existing system and gaps

- Firebase Authentication establishes UID and verified identity. Membership lives under `shops/{shopId}/members/{uid}`; current membership, not merely Google sign-in or a role claim, controls shop access. Pending applicants are inactive, with no grants.
- `ShopRole`, `ShopPermission`, `ShopMembership.allows` in `FirebaseShopAccess.kt` distinguish Admin, Owner, Staff and PendingApproval. The current five explicit grant IDs are `editProducts`, `receiveStock`, `correctStock`, `checkout`, `readSales`; Admin has all five; Owner has Checkout by role; other grants are explicit. Pending has none. Preserve these semantics before adding any new capability.
- `firestore.rules` duplicates those role defaults and five-permission allowlist; Functions independently apply role, permission, audience and domain checks (e.g. `validate.mjs`, `primary-checkout-authority.mjs`). Android also has multiple consumers; the source is not a single contract. A new permission can drift between layers. This is a maintenance risk, not evidence of an existing privilege bypass.
- Approval Hub is a separate, approved, still-in-development execution/notification workflow. Reuse it for access requests. It must not become the source of truth for grants or bypass existing primary authority.

## 3. Approaches

| Option | Trade-off |
| --- | --- |
| A. Keep manual enums, rules and Functions checks | Minimal change today, but repeated definitions and drift as capabilities grow. |
| B. Reviewed, versioned shared permission registry (selected) | One source for stable IDs, role defaults, grantability and display metadata; deterministic platform adapters and verified domain checks. Requires a generator/check and parity coverage. |
| C. Runtime custom roles and arbitrary policy expressions | More flexible; introduces a policy interpreter, escalation hazards and compatibility burden. Not justified by a single shop and current roles. |

## 4. Proposed architecture

```mermaid
flowchart TD
  C[Reviewed permission contract in Git] --> G[Deterministic generation & parity checks]
  G --> A[Android capability model and UI metadata]
  G --> R[Firestore Rules predicates and grant validation]
  G --> F[Functions authorization helpers]
  I[Firebase Auth UID] --> M[(Current shop membership and grant revision)]
  M --> F
  M --> R
  M --> A
  A --> H[Approval Hub request]
  H --> P[Server-owned typed approval policy]
  P --> F
  F --> D[Existing domain operation, device proof and stock authority]
  F --> M
  F --> L[(Audit and notification outbox)]
```

The contract is checked-in, immutable within a release, schema-versioned and reviewed. It is not client-editable or a remote executable expression language. Use stable wire IDs; metadata includes category, string-resource reference, requestability and allowed granting role. Distinguish ordinary capabilities from Admin-only domain actions; an Admin-only operation is not automatically a grantable capability. Unknown role, operation, schema or permission must not grant access. Android may display a safe unknown-version state; no invisible grants. Do not place secrets in the registry. Generated Kotlin/JS and a generated Rules fragment are checked into source, with deterministic regeneration and CI drift check; Firestore rules do not load remote JSON to decide authorization. Domain constraints remain explicit in each service. Example: Checkout grant permits requesting checkout; a signed primary ledger is still required to execute it.

### Roles and capabilities (initial compatibility contract)

| Capability | Admin | Owner | Staff | Pending |
| --- | --- | --- | --- | --- |
| Edit products | Yes | Explicit grant | Explicit grant | No |
| Receive stock | Yes | Explicit grant | Explicit grant | No |
| Correct stock | Yes | Explicit grant | Explicit grant | No |
| Checkout | Yes | Role default | Explicit grant | No |
| Read sales | Yes | Explicit grant | Explicit grant | No |

Admin-only management, private buying costs and lifecycle/recovery retain existing explicit boundaries; inventory write ownership, own-receipt visibility and product-state restrictions are separate domain predicates. This table is role capability eligibility, not permission to mutate the stock database directly. No existing role or user is promoted or demoted by registry adoption. Owner's current Checkout default is retained, not silently made revocable. Any future change to defaults or field-level/record-specific scope is an explicitly reviewed policy version, with migration and compatibility assessment. No multi-shop or custom-role engine now.

## 5. Grant life cycle and seamless UX

An authenticated current Admin can use the existing authorized management path. An active member who lacks an eligible grant can request the exact capability via Approval Hub. The server derives requester UID, existing shop, current membership and policy eligibility; no client-selected recipients, arbitrary target role or grant actions. Only eligible current approvers can decide. Pending onboarding remains separately validated. An approved exact grant change is transactional with server membership revision, immutable decision/effect audit, and outbox. Recheck current actor, grantability, exact requested IDs, reviewed membership revision and scope at execution. Preserve existing shared-shop and device scopes. For a conflicting revision, reject as stale and require refreshed intent; an identical retry returns the recorded result. Unknown IDs and privilege escalation/self-approval deny. Admin direct changes use the same validated grant mutation and audit path. Reject/cancel/expire leave membership untouched. Do not implicitly add other permissions. A member cannot request Admin status through this generic capability flow.

The app derives visible actions from its effective verified capability set, not duplicated role guesses. Missing grant: explain why and offer Request access when policy permits. Track waiting/approved/rejected in Approval Hub, refresh the effective capability set after a verified server update. No new screen design implemented without mockup review. Notifications carry opaque generic hints; never convey a permission token. Approval and permission mutations are online-only; app reads authoritative fresh result. Cached UI state is not authorization.

## 6. Security boundaries and offline constraints

- Identity (Firebase UID) is separate from role, capability, enrolled device key, verified membership and stock authority. A valid ID token alone never elevates access. Every remote operation checks current membership and explicit resource/action conditions; Functions using Admin SDK bypass Rules and must enforce the same authorization themselves. Rules reject direct client writes to server-owned authority/grants where the corresponding mediated writer is migrated; no parallel writer for the same controlled mutation. Handle rollout sequencing to avoid locking out authorized existing management before its equivalent is verified.
- Adopt server-issued monotonic membership/grant revision plus existing Android access-revision/session fencing, atomically bound to mutation. Any role/active/permission edit invalidates pending approval intent based on older membership. Backfill explicit revision for existing membership only via tested compatible transition; no production data reset implied. Deny malformed/unknown revision after cutover; deployment compatibility and exact preconditions documented before enabling. Review direct edit path parity and Admin availability, especially sole Admin; no self-escalation and no loss of authorized management.
- Preserve previously approved offline behavior: previously verified permissions may permit existing offline-capable local operations under current strict primary protocol, never establish a new grant. Pending access recheck is not a confirmed offline transition. Secondary can only queue permitted drafts/requests; no independent stock writer. Online revocation takes effect at current authoritative check; while disconnected a phone cannot know new revocation immediately. On reconnect refresh verified identity/grants and fence stale work per existing authority contract, with audit/reconciliation for legitimate already-recorded offline events (never silently delete a receipt or double-deduct). Any policy for offline grant expiry or emergency revocation requires separate decision, not surprise behavior change. Account switch/sign-out cancels stale effects and clears foreign sensitive UI; no cached authority across installation or OS backup.
- Membership revision is not checkout authority epoch. Keep dataset, liveEpoch, checkoutFence, Keystore device proof, ordered stock ledger, atomic receipt, drain/seal, lost-device reconciliation intact. New grant does not designate or activate primary. Operational secondary checkout remains auto-processed, not manually approved.

## 7. Approved implementation phases

1. Inventory current action-to-capability checks, explicit Admin-only operations and private read scopes; pin behavioral truth table and existing authorization tests. Add reviewed contract schema, deterministic generator/check (no runtime change).
2. Generate Kotlin and Node adapters; refactor duplicated capability predicates incrementally without widening behavior. Keep action-specific policies separate; test all role/grant combinations, invalid IDs and stale identity.
3. Generate bounded Rules fragment and membership validators; parity test actual Rules emulator and callable integration with all representative permissions. Preserve direct-path behavior until replacement is proven; server authorization mandatory despite UI.
4. Unify grant mutations with authoritative revision, audit, exact request payload and Approval Hub adapter. Protect pending applicant scope, Admin management and revocation, idempotent retries and concurrent requests. Coordinate after completed Approval Hub types; no parallel or contradictory writer.
5. Seamless permission UI, context-specific request CTA, verified refresh, readable denial and status, notifications and request history. Mockup approval first. Test account changes, dark/light, large fonts, accessibility, push unavailable, offline vs pending recheck and session recreation.
6. Regression, security/abuse review, documentation and release compatibility. Run full JVM/Functions/Rules/actual Android plus exact fresh CI. Physical signed two-phone Staging review and separate hosted activation approval. No main/production release, IAM cloud account changes or real hosted data mutation authorized by this document.

## 8. Acceptance criteria

- One reviewed registry change produces deterministic Kotlin/Node/Rules alignment; unknown capability never interpreted as permission. CI fails on generated drift, duplicate IDs, unrecognized semantics or missing enforcement test. A new definition alone never opens a domain action.
- Existing five permissions and Admin/Owner/Staff/Pending behavior remain equivalent (including Owner Checkout default, Admin-only costs and shopper own-receipt rules); test active/inactive and all grant subsets and malformed members in JVM, actual Firestore Rules and Functions.
- Approval: authorized exact grant, disallowed grant, self-approval, stale approver/requester/revision, concurrent decisions, cancel/expiry, replay/response loss, audit/outbox exactly once. Direct Admin action cannot bypass validation. Revoke grant and verify no new remote access; cached offline authority is bounded by existing primary policy and safe reconciliation.
- Test permission missing/approved/rejected/expired, no push, offline, pending access recheck, account change, mixed app/server versions, primary and secondary stock invariants and no data loss. No physical-device or hosted evidence can be replaced by synthetic tests.
- Future developer guide: add a stable capability ID, define grantability/defaults and exact domain action, regenerate, add explicit denial/allow tests before exposure, review policy version/rollout; update UI metadata and Approval Hub eligibility, no new standalone approval engine.

## 9. Approved decisions and execution boundary

The user approved this architecture and requested implementation in parallel with Approval Hub, while keeping the two workstreams isolated. The initial release preserves existing role/grant semantics, uses a code-reviewed registry, and leaves future capability semantics subject to individual review. Complete the independent registry foundation first; only integrate live grant writers after both workstreams are stable and reconciled in dependency order. Implementation uses the [file-level plan](../plans/2026-12-31-iam-permission-registry.md). No implicit merge, hosted activation or release permission.
