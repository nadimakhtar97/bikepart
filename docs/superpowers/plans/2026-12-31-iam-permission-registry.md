# BikePart IAM Permission Registry Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** one reviewed permission contract consumed consistently by Android, Functions, Firestore Rules and the existing Approval Hub.

**Architecture:** A checked-in versioned registry generates deterministic adapters and controls capability eligibility only. Current membership, exact typed domain preconditions and the strict primary device authority remain independent authorization checks. Introduce inactive generated candidates, then migrate each consumer with parity tests and reconcile approval/grant writers after Approval Hub is stable.

**Tech Stack:** JSON, Node 22.15.1 built-in test runner, Kotlin/Compose, Firebase Auth/Firestore/Functions, local emulators.

**Spec:** [approved IAM permission contract](../specs/2026-12-31-iam-permission-registry-design.md).

## Global Constraints

- Preserve the five existing wire IDs: `editProducts`, `receiveStock`, `correctStock`, `checkout`, `readSales`.
- Admin has all five; Owner inherits Checkout; Owner/Staff other grants are explicit; pending/inactive grants nothing. Administrator duties, private costs and primary recovery are not grantable capabilities.
- No multi-shop or custom role engine, direct independent stock writer, implicit cloud permissions, changed Room schema policy or hosted reset.
- Separate branch and files from Approval Hub through the registry foundation. No simultaneous Android/Functions/Rules write or new grant writer. Later integration requires combined review and exact CI.
- Mockup approval before changing UI; separate approval for merge, hosted deployment/activation, release.
- Node-only local Phase 1 checks; actual emulator and Android parity are subsequently required before migrating runtime consumers.

## Review Focus

1. Unknown capability must not be allowed by Admin's broad default; deny unknown ID before applying role defaults (Phase 1 and 2).
2. Mixed version or malformed member cannot invent grants; new model must explicitly review migration rather than silently widen or block established users (Phase 1–3 and 6).
3. Old Admin UI write while a permission request awaits a decision must invalidate stale intent (Phase 4).
4. Existing own-receipt access, private costs and primary-stock device checks must not be replaced by broad role capability (Phase 2–3).
5. Revocation, pending access recheck, account switch and disconnected primary must never create new authority or erase previously recorded offline receipts (Phase 4–6).

## Phase 1 — independent registry and compatibility evidence

**Files:** create `contracts/iam/permission-registry.json`, `contracts/iam/README.md`, `contracts/iam/generated/{PermissionRegistry.kt,permission-registry.mjs,permission-registry.rules}`, `tools/iam/generate-permission-registry.mjs`, `tools/iam/permission-registry.test.mjs`, `.github/workflows/iam-contract.yml`, and `docs/reviews/iam-permission-baseline.md`. No runtime files changed.

**Interfaces:** `validateRegistry(value): void` throws on invalid shape, version, naming, duplicate IDs, references, role defaults, unsupported semantics. `renderRegistry(value): Map<string,string>` returns deterministic bytes for three inactive adapters. CLI `node tools/iam/generate-permission-registry.mjs [--check]`; check fails on missing/changed outputs, never rewrites. JS candidate exports `isKnownPermission(id)`, `allowsPermission(member,id)`; Kotlin and Rules candidate encode equivalent decision structure. Source-only audit records current domain policy locations separately.

- [x] Write tests for all 4 roles × active/inactive × 32 grant subsets × 5 permissions against independent compatibility expectations; unknown permission including Admin, malformed membership, unknown version, duplicates, injection-shaped IDs, invalid references; deterministic/golden drift check and UI label existence. Verify RED with `node --test tools/iam/permission-registry.test.mjs`.
- [x] Implement registry and generator; regenerate; inspect all three artifacts. Membership shape hardening in candidates does not yet change any actual enforcement. Generation must not install, deploy, invoke Firebase or edit runtime sources.
- [x] Run registry tests and `node tools/iam/generate-permission-registry.mjs --check`; existing Functions unit suite on Node 22.15.1. Report actual counts and unresolved runtime/emulator validation; commit scoped files and open stacked PR off approved spec. Local evidence: 9 contract tests and 269 Functions unit tests pass; actual Android/Rules parity deferred to runtime adoption.

## Phase 2 — adopt Kotlin and Node capability adapters only

### Phase 2A — isolated catalog and customer-contact Node predicates

- [x] Preserve current runtime policy behavior for every valid role/grant combination and malformed/mixed membership cases; record divergence from strict candidate explicitly. Test actual `canWrite` and `processCustomerContactRequest` entry points.
- [x] Ship generated Node copy inside Functions source and have generator --check fail on missing/stale copy. Use narrowly named `legacyKnownRoleAllowsPermission` behind the existing active-field/scope checks in `validate.mjs` and `customer-contacts.mjs`. No primary authority or Approval Hub file changed.
- [x] Run all IAM focused tests and existing Node Functions unit suite. See [Phase 2A evidence](../../reviews/iam-node-adoption.md). Firestore runtime/emulator and Android/JVM remain future combined integration checks.

### Phase 2B — isolated typed Kotlin membership

- [x] Add exhaustive JVM coverage of typed membership, active/pending projection, known role/wire IDs and strict raw eligibility. Preserve existing normalized enum semantics.
- [x] Generate byte-identical Kotlin runtime copy and drift check; delegate `ShopMembership.allows` to generated typed helper without rebuilding grant wire lists. Leave wire parsing, `ShopMember.membership`, UI, Rules, Approval Hub and primary authority unchanged.
- [x] Run actual JVM and app checks: 171/171 JVM (4 new), Debug and Android test APK compilation, lintDebug, 14/14 Node contract tests. See [Phase 2B review](../../reviews/iam-kotlin-adoption.md); no emulator or physical-device claim.

### Phase 2C — remaining primary capability consumers

Before replacing primary-domain predicates, reconcile the integrated Approval Hub branch and test exact device/stock scope and malformed membership behavior. Use the existing runtime semantics until a reviewed migration allows stricter shape/active validation.

**Files:** `app/src/main/java/com/nadim/bikepart/sync/FirebaseShopAccess.kt`, new generated `sync/PermissionRegistry.kt`, `ui/account/MemberGrants.kt` label binding, `app/src/test/java/com/nadim/bikepart/ShopPermissionsTest.kt`; generated `functions/src/permission-registry.mjs`, `functions/src/validate.mjs`, `functions/src/primary-checkout-authority.mjs`, focused `functions/test/primary-checkout-authority.test.mjs` and `validation.test.mjs`. Inventory any other duplicated role check from baseline before adopting, never refactor unrelated domain conditions.

**Interfaces:** existing `ShopMembership.allows(ShopPermission): Boolean` delegates to generated known capability model; `ShopPermission.wireName` and enum entries remain compatible; Node `allowsPermission(member, id): boolean` handles known eligibility only. Existing role/active/UID and device-specific callable checks remain at their original boundaries.

- [ ] Pin current effective grants for all role/subset cases and unknown membership wire types; tests fail if Owner Checkout becomes revocable or an unknown capability grants access. Pin admin-only private costs, own receipt, device proof and stock writer decisions in existing tests before changing code. Review precise old-vs-new malformed/prior-version membership behavior.
- [ ] Install exact generated adapters (generator check covers destination bytes); replace only proven equivalent predicates. Do not activate Approval Hub files or introduce role revision in Phase 2.
- [ ] Run JVM, Functions unit, signed local Firebase authority tests and actual Android if integration changed; report fresh CI before next PR.

## Phase 3 — adopt Firestore Rules

**Files:** `firestore.rules` bounded marker-generated fragment, `tools/iam/generate-permission-registry.mjs` check runtime fragment, `tools/firestore/permissions.test.mjs`, `tools/firestore/live-sync.test.mjs`, existing `functions/test/primary-checkout-authority-emulator.test.mjs`.

**Interfaces:** `hasPermission(shopId, permission)` combines authenticated active member and generated capability eligibility; generated `validPermissionIds(list)` handles known IDs. Keep all ownership, document scope, shape and admin-only checks; keep old grant mutation path until replacement cutover.

- [x] Prepare actual Rules emulator matrix for all role/active/grant combinations and malformed/direct grant behavior; retain existing private buying-cost/receipt/own-request/pending onboarding coverage and no new direct writer. Actual emulator matrix and full Rules suite passed.
- [x] Insert the generated fragment at fixed markers; integrate only compatible active-role, role/default lookup and current grant allowlist. Retain historical duplicate/malformed behavior; do not move member writes to callable. Node drift tests pass.
- [x] Run isolated local Firebase Functions/Firestore Rules tests and exact generator check: 110/110 integration and 35/35 Rules passed, zero skips. Existing malformed/old data remains explicit migration concern, not a silent release. Standalone CI is verified separately at the PR head.

## Phase 4 — authoritative grant writes and Approval Hub integration (dependency gate)

**Files:** `functions/src/permission-grants.mjs` + `functions/test/permission-grants-emulator.test.mjs`; established Approval Hub files (confirm path on the selected integrated head; planned `functions/src/approval-policy.mjs`, `approval-store.mjs`, `approval-effect.mjs`); `firestore.rules` cutover guard; `app/src/main/java/com/nadim/bikepart/sync/SharedShop.kt`, `ShopViewModel.kt` and corresponding tests. Update Approval Hub plan/review only after its Phase 5 branch is stable.

**Interfaces:** server-owned `applyGrantMutation(tx, {shopId,actorUid,subjectUid,expectedGrantRevision,grantIds,operationId})` validates current Admin, current subject, revision and exact reviewed capabilities then transactionally records membership, revision, audit and outbox. Typed permission request policy resolves current eligible Admin; no caller-selected approver. Legacy membership revision backfill must be proven safe first. Pending onboarding is a separate typed operation.

- [x] Test exact grant, revoked/expired/cancelled/no-op, unknown/self/role escalation, stale revision, concurrent direct/approval writes, response retry collision, immutable audit and outbox exactly once. Test old client during mixed version transition, sole Admin remains able to manage members, old pending request cannot authorize changed role.
- [x] Implement single mutation and compare-and-set helper; authorize through both direct Admin and Approval Hub, then disable competing direct write only after exact migration/compatibility tests. Existing live member fields and device authority remain untouched by mere request approval.
- [x] Verify local rules/callable and Android integration with genuine synthetic Admin/Owner; add migration/recovery plan and evidence; no hosted backfill/reset. See [final source cutover evidence](../../reviews/iam-final-cutover.md); exact final combined Android/CI remains Phase 6.

## Phase 5 — verified access and Admin UX

**Files:** `app/src/main/java/com/nadim/bikepart/ui/account/MemberGrants.kt` and new screen/routes only after approved mockup, `ShopViewModel.kt`, `sync/SharedShop.kt`, `sync/ShopAccess.kt`, `res/values/strings.xml`, corresponding account and Approval Hub actual Android tests; `docs/ui-guidelines.md` if shared pattern changes.

**Interfaces:** generated capability labels/category metadata + currently server-verified effective capability set; `Request access(permissionId)` only on missing requestable known grant; inherited Owner Checkout visible, not editable. Show actual request state and verified result, audit history and revocation feedback.

- [ ] Present mockup for approval first. Test initial member list, inherited/explicit controls, request missing permission, pending/approved/rejected/expired, denied notifications, dark/light/large font/Back, account switch, revoked/changed grant. Existing authorized Admin path remains available.
- [x] Implement approved context action using Approval Hub; no new engine, no privilege upon push arrival; fetch authoritative access then update effective capabilities only after verified response. Preserve local offline behavior and background recheck policy.
- [ ] Actual Android UI+Firebase tests and fresh JVM/Functions/lint; screenshots of approved design and implementation. Report what was not tested.

## Phase 6 — compatibility, security, and release gate

**Files:** `contracts/iam/README.md`, `docs/reviews/production-readiness.md`, `docs/sync/primary-connected-staging-drills.md`, `docs/releases.md`; add focused combined regression tests at existing Functions/Rules/JVM/Android entry points.

- [ ] Review mixed app/server versions, malformed historical membership, account replacement/recheck, actual disconnected primary revoke/reconnect, legitimate queued receipt reconciliation and no second stock writer. Test all capability pairs at real consumer boundaries.
- [ ] Run complete JVM/Functions/Rules/actual Android suite and exact fresh CI; verify generated-artifact drift check is required by CI process. Document how to add a stable capability with domain enforcement, denial/allow tests and reviewed version evolution.
- [x] Record separate physical signed two-phone Staging and hosted approval acceptance gates. Merge or release only after specific user authorization; never silently change Production Firebase or an IAM cloud account. Do not claim production ready from synthetic evidence.
