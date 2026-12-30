# Safe Staging product lifecycle acceptance

## Why
The connected Staging guide still told testers to delete a raw Firestore product
record and expect the phone to accept it. That belongs to the retired lifecycle
flow. Today's primary phone owns product deletion and restoration; raw console
edits cannot prove that the actual app transaction works. The guide also mixed
up the existing direct Drive photo check and the separately gated managed service.

## What changed
Use the [current connected Staging checklist](../sync/connected-staging.md#5-verify-product-deletion-and-restore-through-the-primary-phone).
It now describes the real two-phone Admin request, primary confirmation,
restart, and restore, preserving the product identity and quantity. It also
links the distinct managed-photo activation prerequisites. No app, backend,
permissions, rules, or data changed.

## How to review
- Compare the steps with the [product lifecycle contract](../sync/product-lifecycle.md),
  [signed Android lifecycle test evidence](primary-secondary-catalog-lifecycle-android.md),
  and [managed-photo rollout guide](../sync/managed-photos/staging-runtime.md).
- Firebase's [security rules guide](https://firebase.google.com/docs/firestore/security/rules-structure)
  distinguishes client rules from privileged server IAM; do not use raw operator
  edits as a substitute for testing the app.
- Relative links and current source/menu labels were checked. This is a docs-only
  change. No APK or hosted Staging test was run. The physical acceptance checklist
  must still be performed under separate deployment approval.
