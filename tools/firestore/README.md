# Local Firestore and primary checkout verification

Use explicit synthetic Firebase projects only. No hosted operation, default project
deploy, credentials or Production data is needed for these tests.

```sh
firebase emulators:exec --project demo-bikepart-permissions --only auth,firestore,functions   'npm --prefix functions run test:emulator && node --test tools/firestore/live-sync.test.mjs tools/firestore/permissions.test.mjs'
```

For full signed callable integration:
```sh
firebase emulators:exec --config firebase.primary-checkout-callable.test.json --project demo-bikepart-permissions --only auth,firestore,functions   'PRIMARY_CHECKOUT_CALLABLE_EMULATOR=127.0.0.1:8387 npm --prefix functions run test:primary-checkout-callable'
```

The real Debug runtime requires the local-only `firebase.primary-checkout-dev.json`
config and `demo-bikepart-ci`. See [rollout](../../docs/sync/live-rollout.md) for flags,
and [ADR 0012](../../docs/adr/0012-primary-checkout-authority.md) for the single
writer. Legacy direct stock, allocation, checkout attempts and sale reads/writes
are denied for all roles and authority states. Signed primary authority is the
only stock-changing protocol; ordinary metadata rules and private audiences
remain covered. Portable backup and managed photos have separate tests.

## New empty Staging shop

[Staging bootstrap](../../docs/sync/staging-bootstrap.md) is the only supported
pre-release bootstrap. It refuses nonempty or unexpected shops. No migration of
old data/quotas is supported. Never run a hosted bootstrap, reset, IAM operation or
deploy without separate approval; no tool in this guide does those things.
