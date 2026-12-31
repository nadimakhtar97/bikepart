# IAM permission contract (Phase 1, inactive)

The checked-in [permission-registry.json](permission-registry.json) describes stable capability wire IDs, categories, label references, requestability and the role rules. The registry is code-reviewed, never an editable shop document. It contains no user identities, memberships, tokens, hosted configuration or arbitrary executable policies.

Regenerate and verify with the pinned Node in `functions/.node-version`:

```sh
node tools/iam/generate-permission-registry.mjs
node tools/iam/generate-permission-registry.mjs --check
node --test tools/iam/permission-registry.test.mjs
```

The checked-in [Kotlin](generated/PermissionRegistry.kt), [Node](generated/permission-registry.mjs) and [Firestore Rules](generated/permission-registry.rules) candidates are **not connected to runtime consumers**. Phase 1 changes no live authorization, existing Admin UI, callable, rule or membership schema. The IAM contract check is standalone so it can run on stacked PRs without touching the other Approval Hub workstream or launching Android or Firebase emulators.

## Semantics and boundaries

- Admin has all five known capabilities; Owner inherits Checkout; Owner/Staff may receive explicit grants. Pending and inactive memberships have no effective grants. Admin management itself is not a capability granted to others.
- `requestable: true` means a missing known grant may be eligible for the future typed request flow; it is not approval or an entitlement. Only active Owner/Staff missing such a grant can request it after server eligibility checks. Granting role is Admin. Checkout inherited by an Owner is not a missing capability.
- Generated eligibility accepts a valid known capability, active known role and known grant list; malformed, duplicate or unknown grant IDs are rejected in the candidate. Existing Android wire handling and some old membership validators differ on malformed or mixed-version data. No existing runtime behavior is changed here. For migration, explicitly review behavior and test existing memberships before adopting exact candidate predicates.
- A generated positive eligibility never authorizes stock mutation by itself. Resource identity, current member, exact signed primary authority, private costs, own receipts and Admin management/recovery remain separate domain checks; no direct independent stock writer, no new administrator or self escalation.
- Schema version 1 defines the four fixed roles and the existing role defaults. Future effective policy changes require review, a compatible transition and test evidence. Unknown schema and invalid reference definitions fail at generation time.

## Adding a future permission after runtime integration

1. Propose its exact domain action, allowed actors, default/explicit semantics, wire ID, category, localized label and requestability. Review any changed role/default behavior first; no custom arbitrary policy expressions.
2. Add the reviewed stable ID and metadata, label resource, and required role defaults; regenerate candidates and update reviewed compatibility expectations.
3. Migrate every relevant consumer in dependency order. Add the explicit server domain check, Rules enforcement where applicable, matching client behavior, and deny/allow regression at each actual entry point. A registry entry alone cannot expose a new action.
4. Test stale access, malformed and mixed versions, idempotent grants/revocation and private/primary boundary. Keep Approval Hub the only request engine. Require actual local Firebase and Android tests and fresh CI before requesting separate merge or hosted approval.

See [approved architecture](../../docs/superpowers/specs/2026-12-31-iam-permission-registry-design.md), [phase plan](../../docs/superpowers/plans/2026-12-31-iam-permission-registry.md), and [baseline inventory](../../docs/reviews/iam-permission-baseline.md).
