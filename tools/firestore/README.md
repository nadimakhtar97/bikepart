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
