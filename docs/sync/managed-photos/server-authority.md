# Phase 2A: server-only authorization and verified asset registry

[Start here](README.md). This is an **internal inactive** backend foundation. No callable exported, no Drive/OAuth or image decoder, no client change, no photo-head writer, no cutover. Current legacy sync still works unchanged.

## What runs

```mermaid
sequenceDiagram
  participant T as Trusted server caller
  participant A as Firebase Auth
  participant R as Firestore transaction
  participant P as Adapter
  T->>A: Verify real ID token, check revocation
  T->>R: Check active membership, live and photo markers, accepted product, account
  R-->>T: Immutable operation reservation or verified existing asset
  T->>P: Create once or read existing, readback exact hash and size
  T->>A: Verify token again
  T->>R: Recheck authorization, product, account, reservation and asset
  R-->>T: Verified asset revision 1 or retry
```

`managed-photo-auth.mjs`: trusted project/shop configuration, Firebase ID token including revocation check, exact current live dataset/epoch, separate managedPhotoProtocol/current active marker, active Admin for write/manage or active Owner/Staff for product read. Product must be accepted and not deleted. This checks catalog membership, not by itself reference-level access; head/ref read validation still needs implementation. No role or UID taken from JSON. Recheck membership inside each transaction and after I/O. No current production marker is created or activated.

`managed-photo-registry.mjs`: upload reservation in managedPhotoOperations, immutable digest includes scope, actor, product, operation ID and reference. Destination is supplied **only by trusted server code** and verified against current server-owned live-purpose account document. Provider must honor idempotent operation ID and folder/scope binding, bounded readback. Verified candidate creates managedPhotoAssets once, with epoch/dataset/hash/size/location/revision/timestamp. A retry re-verifies existing bytes; same operation ID with different content rejects. Distinct simultaneous operations cannot replace existing committed locator. An uncommitted candidate may remain on storage; no deletion. Account/dataset/revision changes stop final publication; account fallback and move policy intentionally pending. No product photo head or receipt/stock write is performed.

Internal locators, account settings and operation reservations have no Firestore client grant; tests exercise both Admin and Staff REST denial. Explicit stored credentials and provider consent not implemented. The registry only verifies byte identity, not a real image: **do not expose it to client uploads before independent bounded image validation, server-configured adapter selection, rate limiting, and callable integration are complete**. No real Drive provider or secret access. The synthetic marker is provisioned only in test fixtures; legacy writer fencing and cutover remain pending.

## Verification

Actual local Auth, Firestore and Functions emulators, demo project only, Node 22.15.1: 7/7 focused tests and 84/84 complete Functions emulator suite (66.45s), 0 failures:
- genuine synthetic Auth ID tokens for Admin, Owner, Staff and pending member;
- wrong project/shop/dataset/epoch, missing marker, deleted product, membership revoked;
- immutable registry after twice-retried and distinct same-hash upload; operation reuse rejected;
- corrupted bytes, account disable, member revoke and marker deactivation during I/O cannot publish;
- concurrent different operations for one hash retain one committed location;
- direct Firestore read and write denied to both Admin and Staff for all new private collections.
Run from repository root using the isolated emulator command in [functions README](../../../functions/README.md); the package test:emulator target includes managed-photo-authority-emulator.test.mjs. These tests are internal services exercising real Auth/Firestore, not exported callable tests or real provider/phone tests.
