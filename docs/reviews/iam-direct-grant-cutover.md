# IAM Phase 4B direct Admin adapter and cutover checklist

**Status:** inactive source candidate only. The reviewed helper from #457 is used by this adapter, but no Firebase callable, scheduled function, Rules, Android transport, or Approval Hub effect imports the adapter. No live writer changed.

## Proposed direct command

The future authenticated callable receives exactly:

```json
{
  "subjectUid": "existing-member",
  "mutationId": "00000000-0000-4000-8000-000000000001",
  "expectedGrantRevision": 2,
  "role": "staff",
  "active": true,
  "permissions": ["checkout"]
}
```

The server, not the caller, selects configured project, default Firestore database, shop, protocol version, transition allowance and authenticated actor. The request cannot name a shop or role for the actor, indicate a pending admission, specify executable policy, or request a legacy fallback. `runDirectGrantCommand` checks the configured protocol and explicit project bindings, re-verifies the token with revocation checking against the callable framework's authenticated UID, then delegates the current Admin/subject checks and atomic mutation to `applyGrantMutation`. Exact response-loss retry uses its existing immutable audit/receipt; no extra transaction, stock mutation or primary activation.

Only existing Owner or Staff grants may be edited; the member's existing role is retained. Pending admission is a separate verified applicant operation through the future Approval Hub integration, not an arbitrary direct edit. Existing Admin subjects and self changes are denied; first Admin bootstrap remains out-of-band. Owner Checkout default remains inherited. A grant revision compares the actual member mutation, not Approval Hub decision revision or checkout epoch.

## Integration sequence (not authorized for execution by this note)

1. **Combine exact stacks for review.** Bring the reviewed #457 helper and this source-only adapter into the stable Approval Hub tree after #456 and the current IAM registry. Verify latest develop, the two exact heads, merge-tree, and actual combined CI. Before exposing any writer, independently review the current Admin UI's role-change behavior, malformed historic membership handling, and whether pending admission through Approval Hub is sufficient; preserve current valid grants and sole Admin access. Do not silently change compatibility.
2. **Server callable and approval effect candidate (inactive).** Wrapper accepts framework-authenticated UID and raw Bearer header with the existing bounded validation, supplies trusted fixed runtime project/shop/default DB, and never forwards client configurations. Map fixed adapter error codes to sanitized HTTPS errors: invalid command → invalid-argument; denied → permission-denied; stale/no-change/invalid revision → failed-precondition; mutation ID conflict → already-exists; invalid receipt → internal (operator review). Unexpected errors remain generic. Actual code must add bounded diagnostics without IDs, tokens or private payloads. No active export yet. Approval Hub policy versions capture subject grant revision and verify typed requested grants, current applicant identity, current Admin and request revision before sharing the same transaction helper. Every read preceding helper's writes stays in the same transaction. Old v1 pending admissions lack grant revision: explicitly invalidate/recreate rather than silently reinterpret.
3. **Client source candidate (inactive).** Read member grantRevision and use only the exact stable command. Missing field maps to zero solely during approved revisionless transition. Actual UI keeps current verified Admin account/workspace fence and emits one stable operation ID until confirmation. Compare latest verified revision on retry; refresh on stale conflict. No fallback to direct Firestore mutation. Review the update-required/no-edit UX before UI work, including pending applicant flow, inherited Owner Checkout default, accessibility and sole Admin availability. Preserve offline entitlement and checkout authority behavior.
4. **Rules candidate, isolated tests first.** Propose denial of legacy direct Admin writes to membership fields/create while preserving verified self-pending signup, permitted reads, and device registration boundaries. Server-only grant operations/audit collections must remain client read/write denied (no broader recursive match). Use actual Firebase Auth/Firestore/Functions integration to prove both old-client denial and the new candidate authorized direct grant + verified pending grant. Test all existing Admin and pending fixtures, grant races, replay, no-op, stale revision, old policy v1, unknown identifiers, project/scope mismatch, and sole Admin safety. Actual Android plus synthetic Firebase test before rollout. Prove no new stock writer.
5. **Separate explicit deployment approval, fail closed.** Candidate source and matching app may be reviewed/merged without activation. For the approved target only, first verify backup/rollback/sole Admin access and no outstanding unreviewed v1 requests. Deploy Rules closing legacy direct writes FIRST; test denial with old client and preserved onboarding/read/device flows. Temporary inability to edit grants is intentional safety. Only after verified denial enable the new protocol and reviewed callable + matching membership approval effects on the same target. Revisionless transition flag is server-only, default off; allow zero only after legacy writers are closed, and disable after the agreed legacy reconciliation. Version 1 protocol flag alone is not evidence that cutover happened. Do not enable the new writer merely because backend deployment or source merge succeeded.
6. **Post-cutover verification and rollback.** Verify current Admin edit, pending admission, exact response retry, stale writes denied, no Admin promotion and no old-client fallback. If activation fails, disable new writer and retain legacy denial rather than reopen both writers. Never clear live data or rewrite grant revisions. Production remains a distinct approval gate from Staging.

## Source-only verification scope

The test port exercises project/database and current Auth checks, exact payload, revoked/mismatched identity, delegated grant and canonical receipt, role restrictions and explicit legacy-transition flag. It does not prove active onCall wiring, real token transport, legacy Rules denial, Android UI, mixed clients, or hosted cutover. Those remain gated.

### Actual local adapter verification

The inactive adapter's explicit project/default database binding passed with a fresh pinned Admin SDK instance before any reads, real loopback Firebase Auth sign-ins for verified synthetic accounts, and actual Firestore transactions. Competing Admin edits produced exactly one revision, event and operation receipt; exact retry returned the same result. Caller-supplied actor/shop scope, Staff access and mismatched authenticated UID were rejected. Updating an actual synthetic Auth account to disabled, and revoking a second real emulator token with a later `tokensValidAfterTime`, both caused fresh Auth verification and adapter rejection. No revocation-gap diagnostic occurred. Two integration tests passed without skips. The adapter was invoked directly from the test harness, not an exported callable; framework Bearer transport, mixed clients, Rules cutover and hosted activation remain unverified. The pinned Firestore SDK exposes its project getter internally; explicitly configured project binding worked in this test and must be retested on SDK upgrades.
