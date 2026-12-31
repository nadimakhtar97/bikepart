# Strict primary checkout: local verification and rollout gates

**No hosted activity is authorized by this document.** Use exact synthetic
emulator projects for engineering tests. Do not invoke default Firebase deploy
or deploy to Production. Start from an empty disposable shop; pre-release test
data need not be migrated. Existing hosted data is not automatically deleted.

## Local Debug

Run Firebase emulators with the checked-in Debug-only configuration:
```sh
firebase emulators:start --config firebase.primary-checkout-dev.json --project demo-bikepart-ci
```
Local normal metadata triggers and the guarded primary callable harness both
run at loopback. Reverse Auth 9099, Firestore 8080 and Functions 5001 with adb.
Build `./gradlew -PprimaryCheckoutEmulator=true :app:assembleDebug` with the
checked-in emulator-only Google Services fixture. Local offline Staging and
release remain disabled. No emulator secrets or real account files are bundled.
Install only on a test phone/emulator and use synthetic accounts.

## Connected Staging source preparation

After the exact reviewed source is committed, the local package builder:
```sh
node tools/ci/prepare-primary-checkout-staging.mjs --project bikepart-staging-97
```
creates a standalone, SHA-stamped primary-checkout-staging codebase artifact.
It does not contact Firebase, deploy, or include credentials. The ordinary
metadata codebase and separate managed-photo source packaging remain distinct.
Dedicated Staging service account and `BIKEPART_PRIMARY_CHECKOUT_ENABLED=true`
are required on the primary callable runtime. Default is off. Production,
emulator, wrong project and key-file environments fail closed.

Connected Staging requires the verified Staging config/signature and **both**
`-PconnectedStaging=true -PprimaryCheckoutStaging=true`. The flag is not a hosted
activation. Review matching strict Firestore rules, ordinary Functions, primary
callables, Android build, dedicated IAM and project identity before seeking approval.

## Production source preparation (inactive, not deployment)

The separate local-only builder now prepares the exact reviewed Production
commit without enabling the Android Release runtime:

```sh
node tools/ci/prepare-primary-checkout-production.mjs --project bikepart-e0528
```

Run from a clean reviewed commit, not a dirty working tree. The output contains
only committed Functions source/lockfile, a separate
`primary-checkout-production` codebase and provenance with
`activationDefault:false` and `deployed:false`; it has no default project,
credentials, or emulator configuration. The ordinary `live-sync` entry and
Staging codebase do not import this Production entry. The builder only creates
local files. Do not invoke a Firebase deployment from this artifact.

The proposed runtime uses the fixed Production project and dedicated
`bikepart-primary-checkout@bikepart-e0528.iam.gserviceaccount.com` identity
(account **not provisioned by source preparation**). Its distinct activation
parameter `BIKEPART_PRIMARY_CHECKOUT_PRODUCTION_ENABLED` defaults to false;
the Staging flag cannot activate it. Before any Admin SDK access, the runtime
requires matching Firebase project configuration, Cloud Run service/revision
environment and the exact dedicated identity, and rejects emulator endpoints
and key files. Those local checks are not cryptographic evidence of hosted IAM
or service identity. See [Firebase environment configuration](https://firebase.google.com/docs/functions/config-env)
and the [Cloud Run runtime contract](https://docs.cloud.google.com/run/docs/container-contract).

Production remains blocked until the physical Staging drills, precise IAM
review, matching hosted rules and Functions, explicit activation approval and
a separately reviewed exact signed Release candidate pass. Keep
PRIMARY_CHECKOUT_RUNTIME=false in Release until then. The public publication
gate rejects disabled runtime. The managed photo/portable backup runtime also
remains Staging-gated; follow the [Production capability and abuse-protection gates](../reviews/production-capability-gates.md) before any enablement.

## Physical acceptance

Review the [physical acceptance drills](primary-connected-staging-drills.md):
two distinct phones, last unit, primary online/offline, pending/revoked access,
response loss, process restart, Samsung locked/idle, 50k bounded transfer, drain/
seal and lost recovery. Record exact build SHA and each result. No blanket
rollback to a direct writer: freeze checkout and reconcile verified stock,
preserving immutable receipts and the authority epoch. If any prior stock or
receipt evidence exists in an incompatible format, refuse first activation.
No real shop reset or migration without separate explicit authorization.
