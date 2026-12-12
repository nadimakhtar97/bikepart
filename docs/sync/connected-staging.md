# Connected staging: Firestore test shop

Use the offline **BikePart Staging** APK for a side-by-side install check. It
cannot sign in, connect to Firestore or run this demo. This runbook describes
the separate online environment to build for [issue #136](https://github.com/nadimakhtar97/bikepart/issues/136).
It does not record a deployment or a passing device test.

## 1. Choose and approve the target

Record the exact staging Firebase project ID, owner, region, deployment actor
and test operators. The production project in
[.firebaserc](../../.firebaserc) is never an allowed staging target. Use test
accounts with minimum permissions and fresh synthetic data, not a production
backup. Confirm who owns the billing account before enabling Blaze:
[Firebase requires Blaze to deploy Cloud Functions](https://firebase.google.com/docs/functions/get-started).
The Firebase Emulator Suite is the no-cloud alternative while waiting.

## 2. Verify the backend before any cloud deployment

1. Run `bash tools/ci/test-functions.sh` and the relevant cases in the
   [isolated emulator guide](../../tools/firestore/README.md).
2. For a real staging deployment, confirm the active credentials and
   independently verify the project ID in the Firebase console. Give every
   deploy command the exact approved `--project` ID; never use the repo default.
   Deploy only the [repository's rules, indexes and Functions](../../firebase.json).
3. Create a disposable shop with fresh dataset and generation IDs, a test admin
   and a permitted test staff account. Use the supported bootstrap and
   [activation checkpoints](live-rollout.md). The seed planner is read-only.
   If a supported empty-shop bootstrap is missing, stop and implement one for
   staging, rather than copying a live marker or inventing a production write.

## 3. Verify the connected Android build

Register the staging application ID and its test signing certificate in the
staging project. A connected build must validate the expected project
configuration before Firebase initializes, reject a missing or mismatched
configuration, and never fall back to production. Keep the offline variant
usable. Leave Drive backup, production notifications, and the production
updater disabled in test builds. Do not turn on networking by removing the
offline manifest check without adding those protections.

Install normal and staging APKs side by side on a test device. Sign in with a
staging account. Check that staging test data is not accessible from the normal
build and that the connected staging build rejects a wrong project
configuration. Do not inspect or copy credentials into Git or test evidence.

## 4. Exercise the sample deletion

Follow the [demo steps in issue #136](https://github.com/nadimakhtar97/bikepart/issues/136#issue-body).
Use a zero-stock sample product with no cart lines. Delete only its editable
staging `publicRecords` document in the active generation, then check for an
accepted commit and verify the result in **Stock** and **Archived products**.
Confirm the deleted part stays out of Stock after a restart. Do not delete any
sale, stock, or internal sync document. Log the build, project (without account
secrets), date and actual test outcome. Use a new sample shop for a clean rerun
rather than resetting an unrelated shop.
