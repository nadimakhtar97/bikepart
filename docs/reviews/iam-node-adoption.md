# IAM Phase 2A — preserve catalog and contact authorization during Node adoption

## Source boundary

Only the two existing authorization consumers `functions/src/validate.mjs` (`canWrite`) and `functions/src/customer-contacts.mjs` (contact Checkout eligibility) use the generated Node adapter today. The generated `functions/src/permission-registry.mjs` is byte-equivalent to the checked-in contract preview. Functions source packages do not import tooling or an external repository path. Generator check includes both copies; stale or absent output rejects without rewriting.

The shared role/default/permission evaluator is capability eligibility only. The narrowly named `legacyKnownRoleAllowsPermission` is a compatibility bridge used after the consumer's existing active test. No active membership, valid device, receipt identity, audience, generation, role mutation, approval, or stock authority comes from this helper alone. No primary checkout domain file, Approval Hub file, Rules, Android, or grant mutation path changes in this PR.

| Existing input / scope | Retained behavior |
| --- | --- |
| Admin | Known EditProducts/Checkout default; catalog private audience remains Admin-only. |
| Owner | Checkout default; catalog public edit requires explicit EditProducts. |
| Staff | Explicit matching known permission only. |
| Pending, unknown role | No eligibility. |
| Missing/duplicate/unknown capability as the **requested action** | Unknown ID always denied by generated lookup, even for Admin. |
| Missing or malformed **stored grant list**; duplicates or unknown extra grants | Existing role-default decisions preserved for Admin/Owner; an explicit known grant remains effective if it was previously honored. Strings/objects/non-Array cannot supply an explicit grant. Unknown extra entries confer no new grant. |
| Malformed **stored active field** | Existing catalog check historically treats truthy non-boolean values as active; contact requires exact boolean true. No silent semantic change or widening. |
| Contact generation or confirmed receipt actor mismatch | Rejected regardless of eligible Checkout, with no contact projection write. |

## Explicit hardening gate

The strict candidate `allowsPermission(member,id)` already requires boolean-active membership, a known role and a unique known grant list. Substituting it immediately would revoke some legacy malformed/mixed-version decisions and changes the catalog active-field behavior. Do not treat the compatibility bridge as a new authorization API; future scope-specific migration must prove stored membership shape and application compatibility, test Rules and callable parity and review the stale-grant/revision transition. In particular, the historical catalog truthy-active check is a legitimate hardening follow-up; no hosted data was inspected and this is not evidence of an exploitable deployed bypass. Do not alter production memberships to make an isolated test pass.

## Tests

- Test-first RED confirms the runtime generated adapter and generated-copy drift check were absent.
- 1,802 membership cases (valid role/grant subsets, unknown roles, inactive, non-boolean active, absent/null, wrong grant shapes, duplicate and unknown extra grants) verify equality to the old policy at the **actual** catalog entry point across four audience values (7,208 decisions).
- The same 1,802 inputs run through the actual customer contact transaction with an isolated in-memory document port and valid synthetic generation/confirmed receipt. Denial has no projection; permitted request writes the expected projection; wrong generation/receipt actor remains denied. This is a local Node test of the real function, not Firestore emulator or concurrency verification.
- Existing valid-role candidate parity, unknown capability, malformed strict candidate, deterministic registry regeneration and Kotlin/Rules wire allowlist tests retained. Stale/missing runtime copy no-write guard verified.
- Actual Firebase emulators, Kotlin/Gradle/JVM and physical Android are not run in this parallel Node-only slice. They remain combined runtime adoption gates.
