# Firestore permissions checks

Run from the repository root with the Firebase CLI, its Firestore emulator,
and Node.js installed.

```sh
firebase emulators:exec --only firestore --project demo-bikepart-permissions \
  'node --test tools/firestore/permissions.test.mjs'
```

The tests connect to a local emulator and reset only the dedicated
`demo-bikepart-permissions` test project before seeding fixtures.

## Read-only v1 seed evidence

The v1 catalog protocol is gone: its Room wire/apply stack, its selling-price
engine, its client write rules and the four legacy catalog tables were deleted,
and the cutover tooling no longer exists. See
[ADR 0010](../../docs/adr/0010-remove-legacy-sync-protocol.md).

## Private product photos

Use the same Admin Google account and the same Room dataset on both phones.
In **More → Google Account → Private product photos**, choose **Connect photo
sync** and grant access. BikePart creates a dedicated private My Drive folder
using the `drive.file` scope. Firestore keeps only the folder ID, ordered file
references, hashes, sizes, versions and upload receipts. Do not share this
folder or its files. The connection is independent of Drive backup and the
backup phone designation.

`PrivateProductPhotoSyncTest` uses an isolated debug package, loopback Auth and
Firestore emulators, two Admin Firebase clients and an in-memory Drive boundary.
Forward the local ports to the physical phone and pass them as `photoAuthPort`
and `photoFirestorePort`. The test verifies Drive resume across a Room reopen,
retention of a usable photo when the next file cannot be verified, and the
regular Stock product details. `permissions.test.mjs` also checks Staff and
Owner denial, the designated Admin’s access and atomic photo receipt writes.

## Sync status

**More → Sync status** is a read-only diagnostic: pending count, last successful
sync, stock conflicts, photo consent state, and the offline-checkout designation
and retirement controls. It has no start, publish or connect action, and it is
never required to keep working — queued work syncs automatically, and catalog and
price changes travel through the automatic v2 live protocol.

## Read-only v2 migration inventory

`live-sync-migrate.mjs` inventories a shop for automatic live-sync migration
without writing. It reads per-phone Room catalog export JSON files: a
`{datasetId, revision, payload, stock, sales}` object kept from a pre-v2 build,
because the "Export catalog for cutover" control no longer exists. It then
Admin-reads the current live, catalog, stock, sale, checkout, photo-manifest and
cart documents. It reports dataset, generation, identity, allocation, origin and
pending-state mismatches. It refuses to activate while legacy collections remain,
and does not bind a dataset or write any document.

The report includes a `binding` verdict. It is `blocked` for independent nonempty
datasets, multiple Room datasets, or identity reconciliation; `activation-required`
when nonempty Room data has no remote marker; and otherwise `bindable`.
`selectedDatasetId` is always `null` because a dry run never selects or binds a
dataset.

```sh
FIRESTORE_EMULATOR_HOST=127.0.0.1:PORT \
  node tools/firestore/live-sync-migrate.mjs --dry-run PROJECT SHOP \
  selected-phone.json other-phone.json
```

Use a `demo-` project with the local emulator, or set
`BIKEPART_CUTOVER_TOKEN` to an authorized Google Cloud OAuth token for a read-only
live inventory. `--dry-run` is the inventory mode and `--seed-plan` is the
separate read-only seed-planning mode; `--activation` is the other read-only
mode and anything else is rejected. The command prints a
deterministic JSON report with `mode: "dry-run"` and `writes: 0`, followed by
mismatch and informational notes. It never prints tokens, private costs, photos,
customer text or raw Firestore payloads.

Exit status: `0` when there are no mismatches and binding is not blocked, `1` when
mismatches exist or binding is blocked, `2` for usage or export-input errors. The
reader exposes only `get` and `list`; every Firestore request is a GET. Run the
standalone tests with
`node --test tools/firestore/live-sync-migrate.test.mjs` (no emulator or network).


## Read-only v2 seed plan

`--seed-plan` turns the same Room export input into a deterministic, read-only
seed plan. It plans original-id public and private heads (private costs are
redacted unless `includePrivate` is requested by the authorized apply path),
one baseline `stockBalances/{productId}` value per product, and immutable
`stockOperations/{operationId}` history receipts. Existing sales, stock
receipts, results and private photo manifests are reported as preserved and
are never reissued or rewritten.
Stock history is imported as confirmed history, never as a repeated deduction.

```sh
FIRESTORE_EMULATOR_HOST=127.0.0.1:PORT \
  node tools/firestore/live-sync-migrate.mjs --seed-plan PROJECT SHOP \
  selected-phone.json other-phone.json
```

The plan contains `seedDigest` over the complete intended seed, `pendingDigest`
over still-missing operations, `alreadySeeded` paths and sorted `blocking`
codes. Re-running after applying the returned operations yields an empty
operation list with the same digest and operation IDs. The command performs GET
reads only, writes no Firestore documents, and exits `1` when `blocking` is
nonempty, `0` otherwise.

## Read-only v2 activation plan

`--activation` prepares the one atomic `sync/live` marker after a complete seed.
It computes stage counts and digests, then checks inventory, dataset binding,
complete seed operations, sale/stock history parity, cart origins and operator
preflight evidence. It emits exactly one
`sync/live` activation operation with `state: active` and
`minimumClientProtocol: 2` only when every gate passes; otherwise it returns
zero operations. The tool is GET-only and never writes Firestore documents.

Supply preflight evidence in `BIKEPART_ACTIVATION_PREFLIGHT` as inline JSON or a
path to a JSON file. If it names an already-active matching marker the plan
reports `alreadyActivated` with no write; a different active marker or a
blocked marker fails closed. The command prints the deterministic JSON plan and
exits `1` when `blocking` is nonempty, `0` otherwise.

```sh
FIRESTORE_EMULATOR_HOST=127.0.0.1:PORT \
  BIKEPART_ACTIVATION_PREFLIGHT=activation-preflight.json \
  node tools/firestore/live-sync-migrate.mjs --activation PROJECT SHOP \
  selected-phone.json other-phone.json
```

## Shared stock operations

Arrivals, corrections and completed offline sales enter the device-local Room
outbox with their business records. Online checkout saves a durable attempt and
commits the Room sale after Firestore confirms it. Retries reuse the operation
or sale ID, and stock conflicts stay available for Admin review.

Arrivals and corrections update `stockBalances/{productId}` with an immutable
`stockOperations/{operationId}` receipt. Checkout stages a verified hold for
each product against `stockCheckoutAttempts/{saleId}`. The final transaction
publishes `sales/{saleId}` and commits the marker after all declared lines have
holds. The marker makes on-hand and allocation deductions effective immediately.
Stock readers use the marker until the stock heads are updated. Cleanup is safe
to retry. Stock readers can access the marker while receipt details require the
appropriate sales permissions.

An online sale uses unallocated stock. An offline sale deducts its quantities
from the designated phone’s shared allocation when it syncs. If the actor loses
checkout access before sync, the designated phone can submit a proof-backed
review proposal without changing stock. Admin confirmation commits the sale
through staged checkout; allocation remains held until the review is complete.
An Admin must explicitly confirm that recovered receipts and physical stock
have been reconciled before retiring a designation. The retirement records the
Admin and server time, blocks later proposals and commits, and preserves the
allocation hold until replacement assignment is confirmed. Room applies
confirmed quantities so Stock, search, scanning and product details agree. See
[ADR 0006](../../docs/adr/0006-allocate-stock-for-offline-checkout.md).

The permissions suite covers proof-backed review submission, retirement, staged
checkout and a 24-product cart. `CheckoutTest`, `SharedCartCheckoutTest` and
`StockSyncOutboxTest` cover competing checkout, queued movements, interruption
during staging and a lost commit response on the device itself; run
`LiveSyncHistoryTest` with the loopback Auth and Firestore ports
(`liveAuthPort`, `liveFirestorePort`) for the emulator-backed marker path.

## Run the fresh-phone setup suite

Use a clean checkout with the [debug build prerequisites](../../SETUP.md) and
one disposable Android emulator. API 37 was used for the
[initial device run](https://github.com/nadimakhtar97/bikepart/pull/160#issuecomment-7705642115).
Do not use a shop phone, sign in to the app, or point the suite at live Firebase.
The suite creates its own sample shop in `demo-bikepart-permissions`.

Start Auth and Firestore from the repository root in one terminal:

```sh
firebase emulators:start --only auth,firestore --project demo-bikepart-permissions
```

After both emulators are ready, use a second terminal. Check that `adb devices`
lists only the disposable emulator in the `device` state. Replace
`emulator-5554` below if its serial is different.

```sh
adb devices
adb -s emulator-5554 shell getprop ro.build.version.sdk
adb -s emulator-5554 reverse tcp:9099 tcp:9099
adb -s emulator-5554 reverse tcp:8080 tcp:8080

./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.PhoneSetupEmulatorTest \
  -Pandroid.testInstrumentationRunnerArguments.liveAuthPort=9099 \
  -Pandroid.testInstrumentationRunnerArguments.liveFirestorePort=8080
```

On PowerShell, use `.\gradlew.bat` and put the Gradle
arguments on one line. The test uses both ports on the Android device's loopback
address; missing arguments are test failures, not skips. When finished, stop
the local Firebase emulators and remove the two reverse mappings on the test
emulator with `adb -s emulator-5554 reverse --remove tcp:9099` and the same
command for `tcp:8080`.

Record the tested commit, emulator API level and actual pass/fail/skip counts.
Building the test APK alone does not run this suite. A passing suite verifies
fresh-phone setup on synthetic data; it does not replace manual UI, permission,
or Drive restore checks.

## Step-by-step stock sync check

The surviving checks split into device-local suites that need no Firebase
emulator and one emulator-backed two-phone suite. They act like two phones: two
Firebase clients, or two `Shop` handles on one file-backed Room database, a fresh
random shop per run. They never read or change live Firebase data, and no app
sign-in or pre-release cutover is needed.

### Before you start

- Install Node.js, the Firebase CLI, and the Android toolchain listed in
  [SETUP.md](../../SETUP.md).
- Use an Android emulator or a USB-connected Android phone with USB debugging
  enabled. Keep the phone awake while instrumentation tests run.
- Run these commands from the repository root in PowerShell. A test that reports
  as skipped is not a pass.

### 1. Local checkout, cart and outbox checks (no emulator)

These suites drive the real `Shop` boundary over file-backed Room databases.

**Two carts race for the last item; only one sale wins.** Both handles end with
one receipt and stock at zero, and an interrupted commit leaves no partial sale.

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.CheckoutTest#beforeCommitFailuresRollbackAndCompetingCartsSellTheLastPieceOnlyOnce"
```

**Another phone's cart cannot be paid for here.**

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.SharedCartCheckoutTest#remotePhoneCannotCheckoutOriginOwnedCart"
```

**The designated phone sells its last allocated unit while offline.**

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.CheckoutTest#offlineAllocationProtectsUnitsFromTheOtherPhoneAndTagsTheQueuedSale"
```

**An offline sale still needs origin and allocation proof.**

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.SharedCartCheckoutTest#offlineSaleStillRequiresOriginAndAllocationProof"
```

**An unconfirmed online checkout survives restart without completing the sale.**

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.StockSyncOutboxTest#anUnconfirmedOnlineCheckoutSurvivesRestartWithoutCompletingTheSale"
```

**Queued stock operations and a multi-product sale survive a Room reopen.**

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.StockSyncOutboxTest#stockOperationsAndMultiProductSaleStayQueuedAcrossRoomReopen"
```

Drop the `#method` suffix to run a whole class.

### 2. Start local Firebase

Open a terminal and leave this running:

```powershell
npx -y firebase-tools@latest emulators:start --only auth,firestore --project demo-bikepart-permissions
```

Wait until the output says both Auth and Firestore are ready. The configured Auth
and Firestore ports are `9099` and `8080`.

### 3. Connect the Android device to the local emulators

In a second terminal, check the device serial and forward both local ports.
Replace `emulator-5554` with the serial shown by `adb devices`:

```powershell
adb devices
adb -s emulator-5554 reverse tcp:9099 tcp:9099
adb -s emulator-5554 reverse tcp:8080 tcp:8080
```

### 4. Run the two-phone live-sync history suite

Keep the Firebase emulator running until Gradle finishes. The explicit port
arguments matter: `LiveSyncHistoryTest` fails with
`Required emulator argument: liveAuthPort` when they are missing.

**Arrivals, corrections and sales sync once, and history stays consistent.**

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.LiveSyncHistoryTest#arrivalCorrectionAndSaleHistorySyncOnce" "-Pandroid.testInstrumentationRunnerArguments.liveAuthPort=9099" "-Pandroid.testInstrumentationRunnerArguments.liveFirestorePort=8080"
```

**Checkout under an active `sync/live` marker commits once and rejects a stale draft.**

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.LiveSyncHistoryTest#activeMarkerCheckoutIsIdempotentAndBlocksStaleDraft" "-Pandroid.testInstrumentationRunnerArguments.liveAuthPort=9099" "-Pandroid.testInstrumentationRunnerArguments.liveFirestorePort=8080"
```

### 5. Check Firestore rule permissions

With the local emulator available, run this in another terminal. It checks
that allowed writes succeed and unauthorized or duplicate writes are rejected.

```powershell
npx -y firebase-tools@latest emulators:exec --only firestore --project demo-bikepart-permissions "node --test tools/firestore/permissions.test.mjs"
```

### 6. Confirm the result and stop

Gradle should report the selected test as **passed**, not **skipped**. The
connected-test results are also saved under
`app/build/outputs/androidTest-results/connected/debug/`. When finished, stop
the emulator process with Ctrl+C. The emulator data is local test data and can
be discarded.
