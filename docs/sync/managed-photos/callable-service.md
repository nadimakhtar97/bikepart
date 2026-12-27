# Managed photo callable service (inactive)

[Start here](README.md). Internal services are composed by trusted server configuration, not caller JSON. The production Functions index does not export these callables yet. No hosted project or credential configured.

- Admin begins a one-use storage account attempt, sends Google system authorization code, server verifies minimal grant and subject, reserves private folder key, verifies folder, stores refresh token in exact Secret Manager version; first verified account becomes primary. Reconnect verifies same subject and folder; no automatic reconnect or provider scope changes.
- Upload first authorizes current Admin/product/dataset, verifies canonical JPEG bytes (500000 max, 1600 max edge, no application metadata), selects the server-owned primary account, refreshes only its scoped secret credentials, verifies provider readback and registry transaction. No provider/user ID or raw URL accepted.
- Publish/read APIs use existing verified head/cursor contract; Staff/Owner receive authorized current bytes only, never secret or locator. On each provider credential use recheck actor and account. Refresh token rotation stores new secret version, checks account unchanged and CAS pointer before using token. Short-lived access token retained only per server request.
- Callable factory accepts bounded exact fields and base64; HTTP bearer token + verified Firebase membership; fixed safe errors/log fields; concurrency 2, maxInstances 4, 512MiB, 60s. Capacity/reservations and rate limits beyond these instance bounds remain phase4 work. Actual production export, trusted environment config, complete live-mode/cutover and security review pending; no fake adapter switch in production.

## Local-only verification

Pure composed handler tests 2/2 (actual JPEG validator plus synthetic provider, Staff read-only, invalid input rejected before provider). Separate test-only harness under functions/test, excluded by normal firebase.json deployment, checks exact demo project/local emulator hosts and requires emulator mode. It exports actual Gen2 callable factory with persistent synthetic provider only, no OAuth/Drive/Secret Manager calls.

Run from repository root after pinned Node/dependencies, with no other emulator using these local ports:

```sh
firebase emulators:exec --config firebase.managed-photo-callable.test.json --only auth,firestore,functions --project demo-bikepart-permissions 'MANAGED_CALLABLE_EMULATOR=127.0.0.1:8381 npm --prefix functions run test:managed-photo-callable'
```

Actual local Gen2 callable/Auth/Firestore harness 1/1 passed (7.49s): Admin canonical upload/publish, Staff current byte/page read and revocation, rejected unauthenticated/Staff upload/foreign selector, one immutable synthetic provider object. Android client/encoder will use this Debug-only loopback with actual synthetic Auth; Android runtime pending. No hosted deployment or real consent.
