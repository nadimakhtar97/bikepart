# IAM permission contract

The checked-in [permission-registry.json](permission-registry.json) describes stable capability wire IDs, categories, label references, requestability and the role rules. The registry is code-reviewed, never an editable shop document. It contains no user identities, memberships, tokens, hosted configuration or arbitrary executable policies.

Regenerate and verify with the pinned Node in `functions/.node-version`:

```sh
node tools/iam/generate-permission-registry.mjs
node tools/iam/generate-permission-registry.mjs --check
node --test tools/iam/*.test.mjs
```

The [Kotlin adapter](generated/PermissionRegistry.kt) now has an exactly generated copy in [Android source](../../app/src/main/java/com/nadim/bikepart/sync/PermissionRegistry.kt), consumed solely by typed `ShopMembership.allows`. The [Node adapter](generated/permission-registry.mjs) has an exactly generated copy in [Functions source](../../functions/src/permission-registry.mjs), used by the typed capability consumers and shared grant/approval validation. The [Firestore Rules](generated/permission-registry.rules) fragment is now embedded between explicit generated markers in [firestore.rules](../../firestore.rules), used by active-role and capability-default membership read predicates. The standalone IAM check verifies both runtime copies and the bounded Rules fragment; actual Rules emulator/JVM checks run separately. Regeneration refuses missing/duplicate fragment markers and preserves unrelated Rules source byte-for-byte. The integrated source uses the shared authoritative grant writer and approved Android UI in the synthetic local harness; hosted activation remains separate. See the [source cutover and rollout gates](../../docs/reviews/iam-final-cutover.md).

## Semantics and boundaries

- Admin has all five known capabilities; Owner inherits Checkout; Owner/Staff may receive explicit grants. Pending and inactive memberships have no effective grants. Admin management itself is not a capability granted to others.
- `requestable: true` means a missing known grant may be eligible for the typed Approval Hub request flow; it is not approval or an entitlement. Only active Owner/Staff missing such a grant can request it after server eligibility checks. Granting role is Admin. Checkout inherited by an Owner is not a missing capability.
- Typed Kotlin adoption uses the existing normalized role and enum grant set. The active/pending member projection, wire parsers and offline access paths remain unchanged; no per-call grant list is rebuilt. The raw stricter candidate is only tested, not substituted for wire parsing.
- Rules adoption preserves existing active Boolean/member role gates and lazy role defaults for stored membership reads. Final client membership write allowance is only verified inactive pending self-signup; direct Admin grant create/update/delete is denied. The strict server writer and editor reject malformed/duplicate/unknown input. Existing revisionless valid Owner/Staff require separately approved metadata-only preparation; no silent normalization, stock writer or receipt writer.
- Strict generated eligibility accepts a valid known capability, active known role and known grant list; malformed, duplicate or unknown grant IDs are rejected in that candidate. Existing catalog and customer-contact consumers retain the narrowly named `legacyKnownRoleAllowsPermission` bridge after their own existing active check. Historical stored-read compatibility is unchanged, while unknown capability and unknown role always deny. The new strict reviewed grant writer does not broaden that bridge. Do not adopt the stricter membership evaluator or broaden use of the bridge without reviewed migration/consumer tests; see [the boundary review](../../docs/reviews/iam-node-adoption.md).
- A generated positive eligibility never authorizes stock mutation by itself. Resource identity, current member, exact signed primary authority, private costs, own receipts and Admin management/recovery remain separate domain checks; no direct independent stock writer, no new administrator or self escalation.
- Schema version 1 defines the four fixed roles and the existing role defaults. Future effective policy changes require review, a compatible transition and test evidence. Unknown schema and invalid reference definitions fail at generation time.

## Adding a future permission after runtime integration

1. Propose its exact domain action, allowed actors, default/explicit semantics, wire ID, category, localized label and requestability. Review any changed role/default behavior first; no custom arbitrary policy expressions.
2. Add the reviewed stable ID and metadata, label resource, and required role defaults; regenerate candidates and update reviewed compatibility expectations.
3. Migrate every relevant consumer in dependency order. Add the explicit server domain check, Rules enforcement where applicable, matching client behavior, and deny/allow regression at each actual entry point. A registry entry alone cannot expose a new action.
4. Test stale access, malformed and mixed versions, idempotent grants/revocation and private/primary boundary. Keep Approval Hub the only request engine. Require actual local Firebase and Android tests and fresh CI before requesting separate merge or hosted approval.

See [approved architecture](../../docs/superpowers/specs/2026-12-31-iam-permission-registry-design.md), [phase plan](../../docs/superpowers/plans/2026-12-31-iam-permission-registry.md), and [baseline inventory](../../docs/reviews/iam-permission-baseline.md).
