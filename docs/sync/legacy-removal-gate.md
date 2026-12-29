# Legacy-removal precondition gate (plan Task L0)

> Historical evidence only. This predates the current strict primary checkout authority and is not an active rollout or stock-write guide. See [ADR 0012](../adr/0012-primary-checkout-authority.md).

Recorded: 2026-12-11 23:44 IST by the `orchestrator` worker (kanban card `t_65071c94`,
"R1 - Legacy sync removal"). Operator / shop owner: Nadim Akhtar.

This is plan Task L0 evidence. It is read-only: nothing was written to Firestore, nothing was
deployed, and no marker was changed.

## 1. Live marker — `shops/bikepart-shop/sync/live`

Read with `GET https://firestore.googleapis.com/v1/projects/bikepart-e0528/databases/(default)/documents/shops/bikepart-shop/sync/live`
using the deploy principal's own OAuth token (refreshed from the local
`firebase-tools` credential; the token value is deliberately not recorded here).

```json
{
  "fields": {
    "state":                { "stringValue": "active" },
    "schemaVersion":        { "integerValue": "2" },
    "minimumClientProtocol":{ "integerValue": "2" },
    "datasetId":            { "stringValue": "9e827612-1173-4ded-95fd-baa611e80a89" },
    "epoch":                { "stringValue": "1def7bbb-b185-4378-848b-2dbbfd19df25" },
    "activationId":         { "stringValue": "7731e74c-c283-57a2-9fa3-1028cca1a467" },
    "legacyWriters":        { "stringValue": "blocked" },
    "legacyCollections":    { "stringValue": "read-only" },
    "seedDigest":           { "stringValue": "bec485fe567858c9ecab80ff9228acedce30bf49292f44c2f851e30dee54d5bf" },
    "convertedDigest":      { "stringValue": "3c07bd24cb8b2f7ae9afd835cdbd0c57edfb552055f43e5922ba5f97d200c341" },
    "parityDigest":         { "stringValue": "ce0c4803ba104d9fe079b2b633c37b1717640b0a792d27fa3091005bfe842787" },
    "counts": {
      "mapValue": { "fields": {
        "publicHeads":    { "integerValue": "16" },
        "privateHeads":   { "integerValue": "0" },
        "sales":          { "integerValue": "4" },
        "carts":          { "integerValue": "0" },
        "stockHistory":   { "integerValue": "0" },
        "stockBalances":  { "integerValue": "1" }
      } }
    }
  },
  "createTime": "2026-12-11T15:09:41.075038Z",
  "updateTime": "2026-12-11T15:11:07.501179Z"
}
```

Gate reading: `state: active`, `schemaVersion: 2`, `minimumClientProtocol: 2`, and
`legacyWriters: blocked` — so the deployed rules and the enrolled client already treat the v1
writers as blocked.

## 2. Read-only inventory (`--dry-run`, writes: 0)

```
node tools/firestore/live-sync-migrate.mjs --dry-run bikepart-e0528 bikepart-shop \
  C:/Users/somyp/AppData/Local/hermes/profiles/orchestrator/cache/scratch/j8-2026-12-11/export-existing.json
EXIT=0
```

Verbatim excerpts of the report:

```json
{
  "mode": "dry-run",
  "writes": 0,
  "binding": {
    "decision": "bindable",
    "reasons": [],
    "candidates": [
      { "source": "remote", "datasetId": "9e827612-1173-4ded-95fd-baa611e80a89", "nonEmpty": true },
      { "source": "room",   "datasetId": "9e827612-1173-4ded-95fd-baa611e80a89", "revision": "15",
        "productCount": 1, "nonEmpty": true }
    ],
    "selectedDatasetId": null,
    "identityReconciliationRequired": false
  },
  "remote": {
    "live": {
      "datasetId": "9e827612-1173-4ded-95fd-baa611e80a89",
      "epoch": "1def7bbb-b185-4378-848b-2dbbfd19df25",
      "state": "active",
      "schemaVersion": 2,
      "minimumClientProtocol": 2
    }
  },
  "counts": { "publicHeads": 16, "sales": 4, "stockBalances": 1 },
  "mismatches": [],
  "notes": []
}
```

`mismatches: []` and `binding.decision: "bindable"` with exit code `0`: no inventory mismatch, so
no catalog/stock/sale identity drift is outstanding.

## 3. Unsettled legacy catalog intents: none

`roomCatalogEdits` is walked read-only (list documents, then `records` and `receipts` per
generation). A legacy intent counts as settled when a receipt whose `recordKeys` contains it and
which carries no `conflict` field exists — a receipt is keyed by receipt id, not by the intent's
operation id, so a name-to-name comparison is wrong and must not be used.

```
roomCatalogEdits generations: 1def7bbb-b185-4378-848b-2dbbfd19df25
  gen 1def7bbb-b185-4378-848b-2dbbfd19df25: records=1 receipts=2 unsettled=0
UNSETTLED_TOTAL 0
```

The single record `makes-2c1b956b-c3b3-4dbc-bd1b-feb42a2cb213` (revision 2) is covered by
receipt `62c861b0-0cb7-4f90-a248-8280a8c367ea`, whose `recordKeys` contains
`makes-2c1b956b-c3b3-4dbc-bd1b-feb42a2cb213` and which has no `conflict` field.

## 4. Shop-phone build: not verifiable from this host

```
adb devices
List of devices attached
emulator-5554          device product:sdk_gphone64_x86_64 model:sdk_gphone64_x86_64 device:emu64xa

adb -s emulator-5554 shell dumpsys package com.nadim.bikepart | grep versionName
    versionName=1.0
```

Only a development emulator is attached; no physical shop phone is connected, so the installed
build of the live shop device cannot be read from here. The Phase-A build (`L1`) does not exist
yet either, so "every shop phone runs the Phase-A build" is necessarily unsatisfied at this
moment. That is a *shipping* precondition, not a code-deletion one: Phase B must not be installed
on the shop phone until Phase A is built, installed and verified there, and that installation is a
separate operator decision (see the card's gating section).

## Decision

`Phase B authorized: yes`

Basis: the card's stated gate — `shops/bikepart-shop/sync/live` is `state: active`,
`schemaVersion: 2`, `minimumClientProtocol: 2`, with `legacyWriters: blocked` — is satisfied, and
the read-only inventory is clean (`mismatches: []`, `binding.decision: bindable`, 0 unsettled
legacy intents).

Scope of this authorization: implementation and commits on `refactor/legacy-sync-removal` only.
Deploying `firestore.rules`/functions, installing an APK on the shop phone, merging to `main`, and
changing the marker remain separate operator decisions and are **not** authorized by this record.
