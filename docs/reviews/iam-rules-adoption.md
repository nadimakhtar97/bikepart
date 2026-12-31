# IAM Phase 3 — bounded Rules registry adoption

The generator now embeds the exact reviewed fragment between dedicated IAM markers in `firestore.rules`. It refuses missing, duplicate or misplaced markers before writing generated files; check mode refuses stale/missing output without rewriting. Independent source on either side of the fragment is preserved, including approval collections and the primary stock/receipt deny rules.

Only three existing helpers adopt the compatibility predicates:

- `activeMember(shopId)` retains authenticated/current document existence and exact Boolean active checks; the known active role list comes from the registry.
- `hasPermission(shopId, permission)` keeps the same active-member check and evaluates known role defaults before inspecting explicit grants. Admin defaults to all known capabilities; Owner defaults to Checkout. Unknown requested capabilities and unknown roles deny. Previously stored missing, malformed, duplicate or mixed-version grant lists retain old known-role/default and explicit-known-grant behavior, not a new entitlement.
- `validMembership()` retains all previous shape/field/profile validation and checks generated known role and list allowlist/bound (five). Duplicates within that existing bound remain accepted for compatibility. Pending profile self-signup, direct Admin membership creation/edit, role immutability and self-revocation/exposure guards are not altered. The stricter candidate remains unused until explicit reviewed shape/revision migration.

No new authorization action or `allow` line appears. Existing catalog graph/financial/private audience, contact receipt ownership, Approval Hub, primary authority and server-owned stock/receipt writer predicates remain separately enforced. The client still cannot write stock balance, confirmed sale or primary authority with a capability grant.

## Actual local evidence

The actual local Firestore Rules regression matrix exercised 4 roles × 2 active states × 32 capability subsets (256 memberships): direct Admin create through Rules, manifest access, Checkout contact read and missing EditProducts request read (1,024 actual decisions). Separate cases cover role/active/list validation, unknown and oversized grants, old duplicate behavior, self/role-update denial, direct grant/revoke, malformed stored default semantics, and direct stock/receipt/authority denial. Existing pending onboarding, private costs, contact receipts and independent callable tests remain required. All fixtures use local synthetic emulator host only.

Node test-first RED→GREEN confirms the generated fragment and bounded replacement guard. The synthetic `demo-bikepart-permissions` emulator suite completed successfully: 110 backend integration tests and 35 actual Rules tests passed (including both new IAM tests), with zero failures or skips. Auth, Firestore and Functions emulators shut down cleanly. No hosted deploy/data access, Android instrumentation or physical device run.
