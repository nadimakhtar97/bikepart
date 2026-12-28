# Staging-only runtime and activation (not deployed)

[Start here](README.md). The normal `functions/src/index.mjs` remains unchanged and never exports managed photo functions. The separate `managed-photo-staging-entry.mjs` binds separate live-photo and portable-backup OAuth JSON secrets and purpose-specific dedicated Staging workload identities, and checks fixed project/shop + explicit runtime opt-in before initializing any credential. No emulator or production fallback. This is code preparation only, not hosted configuration.

## Local preparation

After all stacked PRs are merged/reviewed and the exact commit is chosen, the following command only creates an isolated local source package. It reads committed source and package metadata, never `.env`, untracked credentials, test harnesses or user data. It refuses every other project, including Production.

```sh
node tools/ci/prepare-managed-photo-staging.mjs --project bikepart-staging-97
```

The returned local directory has its own `firebase.json`, distinct `managed-photo-staging` codebase, separate package entry, and `BUILD_PROVENANCE.json` with commit/project/deployed=false. It does not run Firebase CLI, enable billing, provision secrets/accounts, deploy functions, or activate a managed generation. The ordinary deployment config/source remains intact. Do not deploy this package before the owner explicitly approves hosted rollout and the final security review and local integration verification.

## Trusted configuration required (pending)

- `BIKEPART_MANAGED_PHOTO_OAUTH`: bound Secret Manager JSON with exact Staging clientId, clientSecret, projectNumber and actual supported redirectUri. Keep values out of source/chat. Never reuse a Production OAuth client.
- `BIKEPART_MANAGED_PHOTO_SERVICE_ACCOUNT`: dedicated service account in bikepart-staging-97. Review minimally necessary IAM for Firebase Auth token verification, exact Firestore shop data, Secret Manager version create/access and required Drive OAuth token exchange. If permissions cannot be restricted adequately, stop rather than give broad default service-account access.
- `BIKEPART_MANAGED_PHOTO_ENABLED`: defaults false; set true only after separate approval and security review. The Android `-PmanagedPhotos=true` opt-in requires explicit Connected Staging; offline/default builds disabled.
- `BIKEPART_MANAGED_PHOTO_HEADROOM_BYTES` and `BIKEPART_MANAGED_PHOTO_BUDGET_BYTES`: explicitly approved positive decimal per-account byte thresholds, headroom less than budget. No assumed spend or quota guarantee; Drive errors and conservative reservation ledger still gate all writes.
- `BIKEPART_PORTABLE_BACKUP_OAUTH`: separate backup-purpose JSON, same exact four keys; separate authorized backup account/consent and distinct Staging backup folder. Never share refresh grants with live photo storage.
- `BIKEPART_PORTABLE_BACKUP_SERVICE_ACCOUNT`: separate dedicated Staging workload with only the backup service's required access. Review secret namespace permissions and Firestore IAM before granting.
- `BIKEPART_PORTABLE_BACKUP_ENABLED`: defaults false independently of the managed-photo flag. No credentials or client initialization during endpoint discovery; authenticate/shape-check before runtime factory. Both flags need separate owner-approved rollout.
- The isolated source exports 20 managed photo and 17 portable backup callables. The usual production index remains unchanged. Real Google OAuth, Drive quota, IAM, provider folder behavior, and Staging two-phone acceptance are not established by synthetic tests.
- Secret Manager requests for both purposes always target the fixed textual Staging project ID; the configured project number is only checked against canonical response/version names. A wrong number cannot redirect writes or reads to another project and fails the canonical check. See [Secret Manager REST access](https://docs.cloud.google.com/secret-manager/docs/access-secret-version). Secret Manager stores scoped refresh grants by immutable version reference; workload ADC does not use downloaded service-account key files. See [Firebase environment parameters](https://firebase.google.com/docs/functions/config-env) and [Firebase ADC guidance](https://firebase.google.com/docs/admin/setup).

## Managed generation cutover

Trusted operator helper `inspectManagedPhotoActivation` runs inside a transaction. Default is read-only preflight. Exact active v2 dataset/epoch, no managed marker/cursor/settings, no legacy photo folder binding, private photo heads or readable private photo records. Any evidence blocks activation. Explicit confirmation creates only the managed protocol marker in that same transaction; no legacy records, files, account or backups are deleted or relabelled. Existing legacy publisher transaction reads the same marker/cursor and rejects new legacy photo edits once active. Old local phones with pending/legacy photos may still require operator resolution and cannot be silently adopted.

No apply CLI or callable is exposed. A separate reviewed operator workflow must perform verified dry-run and explicit activation after all feature phases. The owner's disposable Staging decision is not authorization for a reset by these PRs. Real two-phone OAuth/Drive acceptance still pending.
