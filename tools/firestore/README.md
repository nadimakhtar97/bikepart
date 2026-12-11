# Firestore permissions checks

Run from the repository root with the Firebase CLI, its Firestore emulator,
and Node.js installed.

```sh
firebase emulators:exec --only firestore --project demo-bikepart-permissions \
  'node --test tools/firestore/permissions.test.mjs'
```

The tests connect to a local emulator and reset only the dedicated
`demo-bikepart-permissions` test project before seeding fixtures.

## Selling-price sync

For an isolated shop, give both phones copies of the same Room dataset and
seed the existing product in the Firestore catalog with its matching ID, SKU
and selling price. Add the signed-in accounts as active members. Enable the
flow by seeding `shops/bikepart-shop/sync/sellingPrices` with the common
`datasetId`. The Android app checks this marker against Room before it uploads
or receives price edits. A marker is provisioned by the isolated test setup.

`SellingPriceSyncTest` uses two Firebase clients and restores the first Room
dataset into a second database. Start local Auth and Firestore emulators for
`demo-bikepart-permissions`. Build an isolated debug package with matching
Firebase configuration and loopback HTTP enabled for the test. On a physical
phone, forward the local Auth and Firestore ports with `adb reverse tcp:PORT
tcp:PORT`. Pass their port numbers as instrumentation arguments
`sellingPriceAuthPort` and `sellingPriceFirestorePort`. The test skips without
the two arguments. It seeds its own unique shop on the emulator and exercises
a lost upload response, inbound Room apply and a stale competing edit.

## Complete Room catalog receipt

An isolated shop's trusted fixture publisher writes each immutable generation
under `shops/{shopId}/roomCatalogGenerations/{generation}/pages/{pageNumber}`.
Page numbers start at zero. Each page has one `payload` byte field, at most
512 KiB. After all pages exist, publish `shops/{shopId}/roomCatalog/active`
with the wire version, dataset UUID, generation UUID, increasing sequence,
page count, byte size, and SHA-256 of the concatenated bytes. The Android
`RoomCatalogWire` codec defines the public format. Private fields remain
in separately authorized documents. Client rules allow active members to
read these documents. Publication uses trusted fixture tooling.

Run `RoomCatalogSyncTest` and `RoomCatalogEmulatorTest` in an isolated debug
package with the local Auth and Firestore emulators. Pass their forwarded
loopback ports as `catalogAuthPort` and `catalogFirestorePort`. The emulator
test uses a unique shop and verifies receipt after reopening offline, rejection
of an incomplete generation, and receipt of a later complete generation in
the regular Android screens.

## Offline catalog changes

A verified active Room catalog generation enables the offline catalog queue.
The regular catalog screens save local changes and queue entries in the same
Room transaction. Firestore applies confirmed edits under
`shops/{shopId}/roomCatalogEdits/{generation}`. The revision document and its
`records` and `receipts` subcollections commit together. A receipt belongs to
one actor and operation ID. Retrying after a lost response reuses the receipt,
while an operation that depends on a conflicting change stays queued.
Conflicts retain their base, proposed, and confirmed public records for review.

Only the public catalog projection is uploaded here. Buying prices and product
photo files remain separate from the public Firestore records. A later trusted
seed for an active shop must include its confirmed edits.

Run both cases in `RoomCatalogEmulatorTest` with the receiver’s emulator ports.
The offline case uses two signed-in Firebase clients and two Room files,
interrupts local acknowledgment after upload, and verifies the ordinary Stock
and scanner screens. The rules suite also verifies atomic receipts and
revoked edit grants.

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


Admins can open More → Catalog sync to see pending changes on the current phone,
unresolved conflicts for the active generation, and the last successful sync.
A review can keep the confirmed catalog or publish the proposal. An Admin who
identifies a separate product can share it with its original ID and SKU. Keeping
a duplicate proposal local preserves the original phone's product and holds
dependent uploads. Firestore keeps the original review receipt and a linked
decision. The rules allow a single decision as part of the same transaction as
the catalog revision and any published records.

## Pre-release catalog cutover

Use the trusted operator command alongside a shop Admin. The source is the
first Room export on the command line. Keep both phones' current shop backups
and validate both as restore points before freezing shop work. Keep live writes
paused until both phones have verified the seed. The Firestore rules must
include the cutover lock before preparing a reset. Do not use the old
publication control during the cutover.

1. In **More → Google Account**, sign in as a verified Admin and choose
   **Export catalog for cutover** on each phone. Retain the generated JSON
   files and the complete shop backup from each phone. Each catalog export
   contains a single committed Room revision and its public catalog.
2. Start dedicated Auth and Firestore emulators for a `demo-` project. Set
   `FIRESTORE_EMULATOR_HOST` to the local Firestore endpoint. The operator
   command uses the emulator's administrative boundary or an authorized
   Google Cloud OAuth token in `BIKEPART_CUTOVER_TOKEN`. A live run requires
   `--live-cutover`. A live reset additionally requires
   `--recovery-verified` after the isolated rehearsal.
3. Use the following command on the same shop and with the same exports and
   archive path for each phase.

   ```sh
   node tools/firestore/catalog-cutover.mjs PHASE PROJECT SHOP ADMIN_UID \
     selected-phone.json other-phone.json legacy-archive.json
   ```

   - `prepare` freezes legacy catalog writes, records the confirmed source
     identity, archives every legacy catalog document and the initial import
     marker, and stages and verifies immutable seed pages. Review the listed
     secondary-phone products by ID and SKU. A barcode assigned to different
     records must be reconciled by the Admin before proceeding.
   - `reset` verifies the archive and staged seed before deleting only the
     documents immediately under `catalog` and `imports/initialCatalog`.
     Accounts, memberships, the shop document and unrelated collections stay
     in place. Rerun after an interruption.
   - `recover` verifies and restores the archived legacy fields before
     releasing the legacy write lock. Rehearse it after `reset` and before
     `activate`, confirm the legacy fields and memberships, and repeat
     `prepare` and `reset` using the same exports. After activation, use the
     validated shop backups and ordinary shop recovery process. The pre-release
     tool does not roll back a catalog after clients can write to it.
   - `activate` exposes the verified seed to signed-in phones through the
     normal Room sync path. The phones keep their product IDs, SKUs, local
     history and existing shared labels. An independently seeded phone must
     still be at its exported Room revision when it receives the seed.
     **More → Catalog sync** shows the products that were kept on that phone
     for Admin review. Matching is by ID. Independently created products are
     held locally with their dependencies, including when they have the same
     name as a product seeded by the selected phone.
     Activation also creates one `stockBalances/{productId}` document for
     each seeded product. Client stock operations must not sync until these
     baselines exist.
   - On both phones, use Stock search, a printed QR and product details
     to verify the same seeded product, SKU and quantity. Verify the other
     phone still has its originally unmatched products before resuming work.
   - `retire` requires `--screens-verified` after checking both phones. The temporary
     Shared catalog control is hidden once retirement is recorded.

Keep the original export files, verified recovery file and both complete shop
backups until cutover verification is complete. The files may contain shop
records and belong in the shop's recovery storage.

To rehearse the trusted reset and recovery boundary, run
`FIRESTORE_EMULATOR_HOST=127.0.0.1:PORT node --test tools/firestore/catalog-cutover.test.mjs`
with a local Firestore emulator. Run the cutover scenario in
`RoomCatalogEmulatorTest` and the file-backed checks in `RoomCatalogSyncTest`
with the local Auth and Firestore ports configured as described above.

## Read-only v2 migration inventory

`live-sync-migrate.mjs` inventories a shop for automatic live-sync migration
without writing. It reads Room "Export catalog for cutover" JSON files and
Admin-reads the current live, catalog, stock, sale, checkout, photo-manifest and
cart documents. It reports dataset, generation, identity, allocation, origin and
pending-state mismatches. It does not clear legacy collections, bind a dataset or
write any document.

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
separate read-only seed-planning mode; `--legacy-intents` and `--activation`
are the other read-only modes and anything else is rejected. The command prints a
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
receipts, legacy catalog queues, results, edit generations and private photo
manifests are reported as preserved and are never reissued or rewritten.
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

## Read-only v2 legacy-intent plan

`--legacy-intents` converts legacy `roomCatalogEdits` catalog intents and
`photoSync` photo manifests into deterministic v2 head operations without
writing. It converts each pending intent exactly once, keeps the original
record keys, reuses the publishing legacy receipt operation ID when present,
and retains the receipt actor. Edit times are reused only when the intent
already carries a non-negative integer `recordedAtMillis` or `editedAtMillis`.
Only the current active legacy generation's catalog records are converted;
historical generations are reported as `legacy-intent-stale-generation`, and a
missing active generation blocks catalog conversion for explicit reconciliation.
An intent without a trustworthy recorded time is emitted as `legacyUnversioned`
recovery with empty stamps; the tool never uses migration-time "now" and never
claims an LWW order for an unknown historical timestamp.

```sh
FIRESTORE_EMULATOR_HOST=127.0.0.1:PORT \
  node tools/firestore/live-sync-migrate.mjs --legacy-intents PROJECT SHOP \
  selected-phone.json other-phone.json
```

Before planning a write, the tool compares each intended document with the
existing v2 head at the same path. An identical head is reported in
`alreadyConverted`; a differing existing head is never overwritten and is
reported as a `legacy-intent-conflict:<path>` blocking code for explicit
reconciliation. Legacy intents that disagree with the committed Room export, or
two intents that map to the same path with different content, are held the same
way. Private photo-manifest heads are redacted by default, so photo file IDs are
omitted unless `includePrivate` is requested. The command performs GET reads
only, reports `writes: 0`, and exits `1` when `blocking` is nonempty, `0`
otherwise.

## Read-only v2 activation plan

`--activation` prepares the one atomic `sync/live` marker after a complete seed.
It computes stage counts and digests, then checks inventory, dataset binding,
complete seed operations, settled legacy intents, sale/stock history parity,
cart origins and operator preflight evidence. It emits exactly one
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
checkout and a 24-product cart. Run
`RoomCatalogEmulatorTest` with the loopback Auth and Firestore ports to verify
competing checkout, queued movements, interruption during staging, and a lost
commit response.

## Step-by-step two-phone stock sync check

These automated checks act like two phones: they use two Firebase clients and
two separate Room database files on one Android device. They connect only to
the local emulators and create a fresh, random shop for each run. They do not
read or change live Firebase data. No app sign-in or pre-release cutover is
needed.

### Before you start

- Install Node.js, the Firebase CLI, and the Android toolchain listed in
  [SETUP.md](../../SETUP.md).
- Use an Android emulator or a USB-connected Android phone with USB debugging
  enabled. Keep the phone awake while instrumentation tests run.
- Run these commands from the repository root in PowerShell. The emulator
  project name must stay `demo-bikepart-permissions`; the configured Auth and
  Firestore ports are `9099` and `8080`.

### 1. Start local Firebase

Open a terminal and leave this running:

```powershell
npx -y firebase-tools@latest emulators:start --only auth,firestore --project demo-bikepart-permissions
```

Wait until the output says both Auth and Firestore are ready.

### 2. Connect the Android device to the local emulators

In a second terminal, check the device serial and forward both local ports.
Replace `emulator-5554` with the serial shown by `adb devices`:

```powershell
adb devices
adb -s emulator-5554 reverse tcp:9099 tcp:9099
adb -s emulator-5554 reverse tcp:8080 tcp:8080
```

### 3. Run the two-phone scenarios

Run each command from the repository root. Keep the Firebase emulator running
until Gradle finishes. The explicit port arguments matter: without them these
instrumentation tests are skipped.

**Two online checkouts race for the last item; only one sale wins.** Both Room
copies must end with one receipt and stock at zero. This scenario also checks
that queued arrivals and corrections reach the other Room copy.

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.RoomCatalogEmulatorTest#competingOnlineCheckoutsLeaveOneReceiptAndOneStockDeductionInRoom" "-Pandroid.testInstrumentationRunnerArguments.catalogAuthPort=9099" "-Pandroid.testInstrumentationRunnerArguments.catalogFirestorePort=8080"
```

**The allocated phone sells its last item while offline.** The other phone
cannot spend that allocation. After reconnecting and reopening Room, the sale
receipt is applied once and both stock copies show the updated quantity and
allocation.

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.RoomCatalogEmulatorTest#designatedPhoneSellsItsLastAllocatedUnitOfflineAndAppliesTheReceiptOnceAfterRestart" "-Pandroid.testInstrumentationRunnerArguments.catalogAuthPort=9099" "-Pandroid.testInstrumentationRunnerArguments.catalogFirestorePort=8080"
```

**A revoked phone submits its completed offline sale for Admin review.** The
Admin reconciles it once, retires the old phone, and a late upload from that
phone is rejected. The old allocation stays held until replacement is
confirmed.

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.RoomCatalogEmulatorTest#revokedOfflineSaleCanBeReviewedOnceAndRetiredPhoneCannotUploadLateSale" "-Pandroid.testInstrumentationRunnerArguments.catalogAuthPort=9099" "-Pandroid.testInstrumentationRunnerArguments.catalogFirestorePort=8080"
```

For the interrupted staged-checkout and lost-response recovery check, replace
the test method above with
`aLargeCheckoutResumesAfterAStagedHoldAndRecoversItsCommittedReceipt` and run
the same two port arguments.

### 4. Check Firestore rule permissions

With the local emulator available, run this in another terminal. It checks
that allowed writes succeed and unauthorized or duplicate writes are rejected.

```powershell
npx -y firebase-tools@latest emulators:exec --only firestore --project demo-bikepart-permissions "node --test tools/firestore/permissions.test.mjs"
```

### 5. Confirm the result and stop

Gradle should report the selected test as **passed**, not **skipped**. The
connected-test results are also saved under
`app/build/outputs/androidTest-results/connected/debug/`. When finished, stop
the emulator process with Ctrl+C. The emulator data is local test data and can
be discarded.
