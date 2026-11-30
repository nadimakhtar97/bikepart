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
the regular Android screens. Live cutover is tracked separately in issue #71.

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
