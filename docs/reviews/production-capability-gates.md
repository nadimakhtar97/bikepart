# Production capability and abuse-protection gates

**Review date:** 31 December 2026. **Status:** source review only, not release approval. The app currently distributes APKs through GitHub Releases; no Google Play publication is configured. All hosted operations require separate approval. Local synthetic checks cannot prove live identity, provider access, physical phone behavior or release readiness.

## 1. Confirm the capabilities for the first release

| Capability | Current source evidence | Must be demonstrated before claiming ready |
| --- | --- | --- |
| Primary checkout | `PRIMARY_CHECKOUT_RUNTIME` defaults false in Release. A dedicated, disabled Production Functions package exists. Publication is blocked while the flag is off. | Exact signed build, matching hosted functions/rules and the two-phone [primary drills](../sync/primary-connected-staging-drills.md). No independent stock writer. |
| Managed product photos | `MANAGED_PHOTO_SYNC` defaults false; the only opt-in is Connected Staging. `ShopSession.managedPhotoClient` verifies that Staging app identity and uses the Staging transport. | Owner decision on first-release managed photo requirement; if included, a separate inactive Production source and exact client identity, approved OAuth/account/capacity setup, then two-phone Add/Edit/download/revoke tests. |
| Managed portable backup | `ShopSession.portableBackupClient` is guarded by the same Staging mode, verified Admin identity and separate backup transport. The managed photo Staging entry exports photo and backup callables under separate OAuth secrets and service identities. | Separate approved backup account/permissions and verified capture + isolated restore preview, old archive while moving photos, interrupted/retried backup and revoked-account denial. Do not call this a working Production backup without evidence. |
| App Check | Current Gradle dependencies do not install an App Check provider. Direct primary and managed-photo/backup HTTP transports send Firebase Auth bearer tokens but no App Check header. | Decide provider and distribution policy; test legitimate signed Staging installs and all transport families before enabling any hosted enforcement. Auth, role, signed device and stock checks remain mandatory. |

Recommended first-release baseline: include the managed photo and separately approved portable backup workflows if those are part of the shop's required data/recovery experience. Do not silently replace them with a legacy path or describe them as deployed. If a narrower initial release is chosen, explicitly disclose the unavailable capabilities, verify the approved alternative backup/recovery workflow, and obtain the owner's release decision.

### Managed photo and portable backup preparation

1. Review [current managed-photo architecture](../sync/managed-photos/README.md) and [Staging-only runtime](../sync/managed-photos/staging-runtime.md). Its source packager never deploys; it is not a Production package.
2. Prepare an isolated Production codebase/entrypoint with explicit disabled-by-default flags, exact project/package/certificate and purpose-specific keyless workload identities. Keep live-photo and backup OAuth clients, secrets, folders and access scopes separate. Validate cross-project or wrong-purpose configuration before SDK/network initialization. Do not reuse Staging credentials, grant broad IAM, or claim the configuration proves hosted identity.
3. Prepare separate client transport targets for known Production identity. No fallback SDK calls to Staging. Verify local Auth, rules, wrong actor/scope and restore/photo hash/byte checks with synthetic fixtures.
4. Obtain explicit approval for project/account/IAM/hosted changes and provider consent. Validate real Staging first: two distinct signed phones, exact revision/hash match on both, token expiry and revoked access, backup completion and isolated restore. Inspect provider capacity and actual billed usage before setting budgets.
5. Enable only a reviewed, signed candidate after independently verifying the matching hosted components. Stop on an unavailable provider or inconsistent stock/receipt evidence. Never choose a new primary or reset shop data to make a photo rollout pass.

## 2. App Check: add abuse protection without locking out the shop

App Check verifies app/device attestation, whereas Firebase Auth proves the user identity. It does not replace existing role checks, rules, device signing, idempotent receipts or primary authority. Google documents Play Integrity support for APKs distributed outside Play. For the current GitHub-only distribution, its [Android provider guidance](https://firebase.google.com/docs/app-check/android/play-integrity-provider) recommends not requiring Play recognition/licensing and requiring device-integrity attestation. The owner must confirm whether GitHub-only remains the release channel. Do not assume an off-Play APK can meet Play-only verdicts, or enable enforcement on rooted/unsupported/real shop devices without an agreed policy.

Review sequence (all source/hosted changes gated separately):

1. Choose the approved provider and configure the project/certificate only with approval. Do not enable billing, link Play Console, register debug tokens or change IAM silently. Keep emulator/CI local-only; never use a production debug secret.
2. Install the compatible provider before Auth/Firestore initialization in the appropriate connected variant, using the existing pinned Firebase BoM. Custom HTTP callable clients must explicitly attach the fresh attestation token as the `X-Firebase-AppCheck` header because they do not use the Functions client SDK. Never put tokens in URLs or logs. See [callable protocol](https://firebase.google.com/docs/functions/callable-reference) and [Android custom resources](https://firebase.google.com/docs/app-check/android/custom-resource).
3. Initially collect only appropriate approved aggregate verification metrics without rejection. Verify normal Google sign-in, Firestore reads/listeners, online primary sync, secondary request, approvals, photo/backup requests, reconnect and app update using valid Staging APKs. On emulators test malformed/missing/expired/cross-project attestation through an injected fake verifier; do not pretend it is real attestation.
4. Test the effect of attestation unavailable, offline, and delayed refresh. No pending request may become a stock mutation or lose a committed receipt. Existing offline primary ledger remains the only local stock writer; secondary cannot finalize offline. A retry uses its original operation ID. Explain the state and keep safe local work accessible.
5. Before enforcing [callable App Check](https://firebase.google.com/docs/app-check/cloud-functions) or other Firebase products, review legitimate device coverage and denial/retry behavior. Enforcement is a separate explicit rollout decision, with a verified rollback plan that does not relax user/device/stock authorization. Limited-use attestation/replay protection adds request latency and IAM prerequisites; it is not a replacement for the current idempotency protocol.

## 3. Evidence before a release decision

Record each item as **pass**, **fail**, or **not tested** with exact commit/build hash. Never turn a not-tested item into pass on the basis of Debug CI. The current production gates remain open. See [production-readiness matrix](production-readiness.md), [release candidate checks](../releases.md#check-the-exact-candidate-before-tagging), and [backup and recovery guide](../backup-and-recovery.md).

No Firebase settings, provider registration, dependencies, IAM, flags, credentials or deployed resources were changed by this review. It records the concrete source gaps, recommended decisions and acceptance tests so a future rollout cannot mistake prepared source for verified capability.
