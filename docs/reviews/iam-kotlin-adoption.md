# IAM Phase 2B — generated Kotlin membership eligibility

The new byte-identical generated Kotlin runtime file is consumed only by the existing `ShopMembership.allows(ShopPermission)` method in `FirebaseShopAccess.kt`. Role and permission enum wire IDs, type, member construction and storage, wire parsers, route behavior, identity checks and access-recheck/offline logic remain unchanged. Typed memberships already carry normalized enum grants. The generated typed helper checks known IDs and role defaults and reads the existing grant set rather than converting the set on every call.

Admin still has each known capability, Owner still inherits Checkout, other explicit Owner/Staff grants remain unchanged and PendingApproval has none, even when a typed pending object is constructed directly. `ShopMember.membership()` still refuses inactive or pending members; adopting the generated capability predicate does not create any membership or new device/primary writer. The raw strict evaluator remains a separate candidate for future wire-boundary shape/revision changes. Existing Android malformed/unknown wire grant handling is not silently replaced.

**Boundaries:** no Rules, primary authority, Approval Hub, grant writer, shared state, UI redesign or hosted work. The generator's --check refuses stale or missing runtime Kotlin and Node copies without rewriting them. The standalone Node check verifies source parity and wire allowlists; actual Kotlin behavior is covered by the focused JVM fixture:

- stable role and permission wire IDs and generated label metadata mapping;
- 4 roles × 32 grant subsets × 5 requested actions = 640 typed membership decisions;
- 4 roles × 2 active states × 32 subsets × 5 actions = 1,280 actual member projection decisions;
- the same 1,280 strict raw candidate decisions and malformed/unknown inputs denied;
- existing screen, private cost and receipt/route permission regression tests retained.

No new persisted data or migration. Firebase Rules/runtime emulator, actual Android instrumentation/device, and integrated Approval Hub/primary authority are later gated checks. Actual local `:app:testDebugUnitTest` passed 171 tests, including 4/4 new registry checks, with no failures, errors or skips. Debug APK and Android test APK both compiled, and separate sequential `:app:lintDebug` passed. The 14 Node contract checks and generator copy check passed; compiling a test APK does not run instrumentation.
