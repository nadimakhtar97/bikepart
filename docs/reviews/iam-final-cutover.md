# IAM and Approval Hub source cutover

## What changes

Admin opens **More → Google account → Manage access** with current verified online access. An Owner's Checkout default is protected; explicit Owner/Staff grants and activity are revision-bound. Pending members are handled in Approval Hub, not by editing a pending record directly. The checked-in permission registry remains the developer-reviewed source for five known capabilities; adding one requires implementation and denial tests, not an arbitrary Admin-defined policy.

The direct IAM command and typed Shop access/Permission change approvals now use the same server `prepareGrantMutation` boundary. Admin identity, target role, exact capability set, grant revision, request decision and provenance are rechecked; the membership, immutable event and operation receipt are one transaction. Approval decision/outbox is also in that transaction. Approval and direct edit use distinct operation namespaces, so the same raw UUID cannot cross-replay. Android retains an exact unconfirmed command and does not create a new mutation to retry it. After confirmed receipt, current member is reread before displaying **Changes verified**. Approval is not stock authority; activation, primary drain/replacement and physical recovery keep their own existing safety checks.

## Close the old writer, not the old readers

The final reviewed Rules source allows only exact verified self-signup as an inactive pending member. All direct client Admin create/update/delete of other membership documents is denied unconditionally; no deletable activation document can reopen it. Self/get and Admin/list, device-token rules, and existing effective capability reads remain unchanged. Grant operations, events and revision initialization receipts are private server documents. This is a deliberate compatibility cutover: an old client cannot modify grants after matching Rules are deployed, even if its UI still presents the obsolete button.

Historical role defaults and readable mixed stored grants retain the prior compatibility evaluator; an unknown, duplicate or malformed grant list cannot be silently normalized to support an edit. Strict writer and editor reject malformed records. Existing valid grants and inactive status do not change during revision preparation. No stock, checkout or physical inventory writes are introduced by this cutover.

## Prepare existing memberships without changing access

`functions/src/membership-revision.mjs` is trusted source-only tooling, not a client callable, active server job or executable hosted migration. The future operator must be separately authorized to read and update the exact project/shop. `classifyMembershipRevision` provides a read-only disposition for each server snapshot:

| Disposition | Action |
| --- | --- |
| `INITIALIZE` | Valid Owner/Staff, current active or inactive state, exact known unique stored grant IDs, absent revision. Prepare reviewed plan only. |
| `CURRENT` | Valid Owner/Staff with existing positive usable revision. Leave unchanged. |
| `PROTECTED_ADMIN` | Valid Admin. Do not update or demote. Bootstrap remains separate. |
| `PENDING` | Inactive pending member with empty grants and no revision. Leave untouched; later admission requires actual verified applicant proof in Approval Hub. |
| `BLOCKED` | Unknown/malformed role, activity, grant list or revision, including explicit zero, duplicate/unknown IDs and overflow. Stop for review. Never guess or clear grants. |

For each `INITIALIZE`, `planMembershipRevision` binds the exact member path, prior role/activity/ordered grant list, Firestore update-time version and intended revision1. No profile data is copied. A reviewed one-member transaction calls `initializeMembershipRevision` only after verified Rules cutover and explicit trusted protocol selection. It rereads and compares the same version and exact shape, updates only `grantRevision`, and creates one private initialization receipt. Changed profile or grant data invalidates the reviewed plan; do another dry run. An exact lost-response retry returns its existing receipt and never reapplies the update. This source tests the CAS and classification in synthetic Firestore only; it does not read or update any real shop.

## Source and deployment boundaries

Current paired Approval/IAM Android runtime is enabled only in the explicit local primary-enabled Debug harness. The separate Staging Functions source package includes the fixed `iamUpdateGrant` callable, nine Approval Hub callables and two gated notification triggers; the shared Approval activation default is false and notification activation default is false. Identity/project/service-account/keyless guards reject wrong target, emulator and missing activation. The direct writer's trusted protocol is 1, with active-member revisionless fallback explicitly false. Do not enable a live gate to work around missing revision; approved pending admission remains a separate verified zero-version case. No hosted function, Rules, Android runtime, database or IAM account has been activated by source integration.

The future separately authorized rollout must do the following, in dependency order:

1. Verify the target project, exact package/source/rules/app commit, least-privilege service identities and current sole Admin. Plan rollback and old-client warning. Dry-run revision classification without writes; resolve any `BLOCKED` before enabling.
2. Deploy the reviewed matching Rules **first**, with exact approval. Verify old client membership writes and delete/recreate are denied while signup, reads and devices retain access. This temporary interval without grant editing is intentional safety, not a reason to reopen the old writer.
3. Complete the separately approved reviewed metadata-only revision initialization on that exact target; recheck all dispositions, receipt integrity and current Admin access. If anything changed, halt and re-review; no bulk normalization or test-data reset implied. Recheck pending old requests and invalidate/recreate stale reviewed intent.
4. Only then approve activation of the matching callable/Approval Hub and paired signed Android build on Staging. Keep notifications off while testing the in-app inbox and verified token binding. A real push test then needs a separate approved Staging-only enablement; keep delivery enabled only after the [notification acceptance checklist](staging-approval-notification-checklist.md) passes. Use an explicitly reviewed signed Connected Staging build configuration for physical use.
5. Complete [physical Staging drills](../sync/primary-connected-staging-drills.md) including two phones, actual notifications and denial of old clients. No Production publication or activation on synthetic evidence. If activation fails, disable new writer and keep Rules denial; don't restore two independent writers or rewrite revision history.

For an unconfirmed Admin operation during local workspace replacement, the durable command remains bound to its earlier project/shop/account/dataset/epoch. Do not clear that private retry file or replay it in a different workspace. Resolve its exact server operation receipt and current member under reviewed operator recovery; the regular editor fails closed while that earlier context cannot be verified. Automatic cross-workspace receipt recovery is not part of this local candidate.

The [approved IAM spec](../superpowers/specs/2026-12-31-iam-permission-registry-design.md) and [implementation plan](../superpowers/plans/2026-12-31-iam-permission-registry.md) provide rationale and acceptance criteria. Prior phase reviews describe the intentionally inactive intermediate candidates; this cutover supersedes those runtime-status statements.


## Local verification evidence

The exact combined source before this cutover (`d260a12`) has 179 passing JVM unit tests; both Android APKs and lint completed. Earlier integrated direct Admin route checkpoint `9044349` passed 14 actual Android tests, including real Auth/HTTP/Firestore exact dropped-response recovery, stale edit denial, Staff denial, revocation and actual Google account → Manage access. The combined Approval checkpoint verified the real typed permission route and UI cases; the worker will rerun both workflows and legacy primary selection/replacement against final merged Rules. The final cutover itself passed 38 IAM generator/contract tests, 295 Functions unit tests, 148 full actual local Firebase integration tests, and 37 actual compiled Firestore Rules/live-sync tests with zero failures or skips. Matrix checks cover every 256 valid role/active/grant subset and deny each old client direct write before testing persisted fixture semantics. Two actual revision initialization tests verify exact CAS, concurrent retry, preservation and stale stamp denial. This evidence is local only; final exact combined Android and fresh CI are separate merge gates.
