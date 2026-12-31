# BikePart production-readiness audit

**Status: not production-ready.** Audit baseline: develop `69574fe959b82a7827db39ac84ef8cb26c44a0a9`. This checklist is not a release approval. A green Debug CI run does not establish real device, signed release, hosted backend, or physical shop readiness.

Use synthetic data, Debug and isolated Firebase emulators for engineering checks. Maintain Room v1 until the first published Production release. Only the strict primary device authority can mutate stock; do not reintroduce direct checkout or manual stock allocation. Never deploy, publish, reset a hosted shop or modify IAM as part of this audit.

## Acceptance matrix

| Parameter | Required evidence | Baseline finding / status |
| --- | --- | --- |
| Release and configuration | Correct package, non-debug variant, separate Firebase project and signing; signed exact commit; reject a wrong or disabled runtime; matching backend readiness | **Blocking:** generated release BuildConfig has PRIMARY_CHECKOUT_RUNTIME=false; production callable entry is intentionally Staging-only. Publication gate added by this PR; production activation remains blocked. |
| Authentication and authorization | Rules emulator and callable tests: wrong role, device, epoch, dataset, malformed input, stale membership, retry, private prices and contacts | Audit pending; existing deny-by-default primary collections and explicit member policy are source evidence, not a full security assessment. |
| Privacy and abuse | Least privilege, safe logs, backup/device transfer isolation, dependencies, explicit App Check rollout plan, no customer data in fixtures or snapshots | Audit pending. Raw Room DB already excluded from Android backup/transfer. |
| Stock and checkout | Competing last-unit requests, primary offline, no independent secondary writer; atomic receipt and deduction; repeat response/retry; zero and max quantities; verified state and permission | Existing signed authority tests; redo against combined source and gaps; real two-phone acceptance pending. |
| Offline/sync/recovery | Network loss, pending recheck, outbox, process death, reconnect, ordering, fresh setup, old primary retirement and lost-device physical counts | Re-run isolated integration tests, then physical staging drills. Unreplicated lost receipts cannot be magically restored. |
| Stability | Full relevant JVM, rules/Functions integration and actual Android instrumentation; process recreation, interrupted camera and scanner, background and idle | CI compiles test APK but does not execute instrumentation. Record actual runs, triage failures. |
| Performance | Startup/interactions, memory and frame timing, 50k catalog/search/picker, bounded transfer, no main-thread stalls | Existing [50k measurement](large-catalog-search-measurement.md) is a micro-measurement, not a frame/ANR guarantee. Measure baseline and after any fix. |
| Visual/accessibility | Light and dark, 320dp and 200% font, readable labels/touch targets, keyboard and predictive Back, camera/USB hardware as relevant | Prior targeted tests and approved mockups; broader review pending. |
| Distribution and operations | Current SDK/distribution policies, update authenticity/rollback, release signing, privacy declarations if Play is chosen, telemetry and support, recovery runbook | Existing [release guide](../releases.md); no physical USB/tested release candidate or Play pre-launch report yet. |

## Finding R-01: prevent accidental publication while primary runtime is off

The release variant inherits false from `app/build.gradle.kts` while shared production sessions depend on the primary-only architecture (see [ADR 0012](../adr/0012-primary-checkout-authority.md)). `functions/src/primary-checkout-staging-runtime.mjs` and the dedicated local package builder are explicitly Staging-only. The approved [rollout guide](../sync/live-rollout.md) keeps release disabled. A signed APK alone cannot make checkout operational.

The public-tag workflow now validates the actual generated **release** BuildConfig after its build. It rejects a disabled/missing/ambiguous flag, debug or Staging identity before release assets can be published. Manual artifact-only rehearsal remains possible. This guard is necessary, **not sufficient**: enablement, matching production backend preparation, verified physical Staging drills, and exact signed release candidate are separate gates. No flag was enabled, no hosted resources changed, and no tag was pushed.

Verification: generated real release BuildConfig reproduced false; 4 local Python regression methods (including malformed/missing/wrong variants and explicit enabled fixture) passed. The guard rejects the generated current release configuration. The existing five publication contract tests and 165 Debug JVM tests passed. PR CI executes the new regression tests. The public publication workflow was not triggered.

## References

- [Android core app quality guidelines](https://developer.android.com/docs/quality-guidelines/core-app-quality): visual quality, accessibility, compatibility, stability, performance and platform behavior.
- [Firebase launch checklist](https://firebase.google.com/support/guides/launch-checklist) and [security checklist](https://firebase.google.com/support/guides/security-checklist): environment isolation, configuration, access control, IAM, abuse prevention and operational readiness.
- [Primary Connected Staging drills](../sync/primary-connected-staging-drills.md) and [release candidate checks](../releases.md#check-the-exact-candidate-before-tagging).

Update this matrix with exact commit/test results and separate source review, synthetic device tests, and actual hosted/physical evidence. Resolve real defects in focused PRs. Do not mark an untested requirement as passed.
