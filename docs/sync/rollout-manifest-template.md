# v2 live-sync activation manifest — template

Copy this file, fill it in, and keep the filled copy in protected recovery storage
(see [handling](#handling)). It records the operator-owned activation identity and
evidence described in [the live rollout plan](live-rollout.md#authorization-and-evidence-gates)
and [the protocol](live-protocol.md#1-dataset-activation-and-paths).

Nothing here authorizes a write. A completed manifest is the input to authorization;
it is not the authorization.

## Handling

- **A filled manifest is shop data.** It contains dataset/epoch/epc identifiers,
  counts and digests. Store it with the backups, never in Git, a PR or an issue
  ([live-rollout.md](live-rollout.md) notes this explicitly).
- Keep this template free of real identifiers, tokens, installation secrets,
  customer data and file paths that reveal a home directory.
- Placeholders are written `<like-this>`. Replace every one; an unreplaced
  placeholder is an incomplete manifest.
- Every *actual* value below must be copied from a command's output, not typed from
  memory. Record the command next to the value.

## 1. Identity (the part that must be named, not defaulted)

| Field | Value | Where it comes from |
| --- | --- | --- |
| Firebase project | `bikepart-e0528` | operator-declared |
| Shop (Firestore doc id) | `<shop-id>` | the real shop document under `shops/` |
| Dataset id | `<dataset-uuid>` | `datasetId` in the shop phone's Room export; must equal `roomCatalog/active.datasetId` |
| Migration epoch | `<epoch-uuid>` | **derived**, see §2 — never invented |
| Activation id | `<activation-uuid>` | **derived**, see §2 |
| Room export revision | `<revision>` | `revision` in the Room export |
| `schemaVersion` | `2` | fixed for v2 |
| `minimumClientProtocol` | `2` | fixed for v2; this is what blocks legacy writers |
| Marker state at start | `<absent \| preparing \| blocked>` | `shops/<shop-id>/sync/live` read-only check |
| Cutover time | `<UTC timestamp>` | decided at authorization |

Identity invariants the migration tool enforces — a manifest that violates any of
these is rejected before a write:

- `datasetId` is a lowercase UUID and matches every remote dataset reference
  (`roomCatalog/active`, `roomCatalog/cutover`, `offlineCheckout/current`).
- `epoch` equals `migrationOperationId(datasetId, 'epoch', datasetId)` when no
  marker exists, or the existing `sync/live.epoch` when one does.
- A `preparing` marker may only be advanced when its `datasetId` **and** `epoch`
  already match; otherwise the run fails with `marker-identity-mismatch`.
- An `active` marker with different values fails with
  `already-activated-different-marker`. Re-running with identical values is a
  no-op, not a second activation.

## 2. Derived identifiers

Compute these; do not choose them. Both are UUIDv5-shaped hashes
(`migrationOperationId`, `tools/firestore/live-sync-migrate.mjs`):

```
epoch        = UUID(first 16 bytes of sha256("bikepart-migration:v1|<datasetId>|epoch|<datasetId>"))
activationId = UUID(first 16 bytes of sha256("bikepart-migration:v1|<datasetId>|activation|<epoch>"))
```

From the repository root, with the exported `datasetId`:

```sh
node -e "import('./tools/firestore/live-sync-migrate.mjs').then(m => {
  const d = '<dataset-uuid>'
  const e = m.migrationOperationId(d, 'epoch', d)
  console.log(JSON.stringify({ datasetId: d, epoch: e,
    activationId: m.migrationOperationId(d, 'activation', e) }, null, 2))
})"
```

Record the printed values. Do not paste a default or a fixture value: a default is
not an activation identity and cannot be verified against `roomCatalog/active`.

## 3. Approvals

| Approval | Detail | Granted by | Date (UTC) |
| --- | --- | --- | --- |
| Firebase project / shop / dataset / epoch | `<exact identifiers>` | `<owner>` | `<date>` |
| Region | `asia-south2` | | |
| Cloud Functions deployment + IAM | `<five functions, scheduler job>` | | |
| Blaze billing / cost owner | `<cost owner>` | | |
| Rules + indexes | `<ruleset id>`, `<index id>` | | |
| Migration data writes | `<seed/legacy-intent scope>` | | |
| Client release | `<versionCode/versionName>` | | |
| Activation + rollback window | `<window>` | | |
| Operator | `<name>` | | |
| Recovery owner | `<name>` | | |

Deployment identifiers for the currently deployed backend are recorded in
[deployment-record-2026-12-10.md](deployment-record-2026-12-10.md#deployed-versions);
copy the exact values into the filled manifest rather than re-deriving them.

## 4. Read-only evidence (all required before any migration write)

Run each command read-only, against the real project, with a read token
(`BIKEPART_CUTOVER_TOKEN`). Attach the actual JSON output; a summary is not evidence.

| Report | Command | Required result | Digest(s) |
| --- | --- | --- | --- |
| Inventory / dry run | `node tools/firestore/live-sync-migrate.mjs --dry-run bikepart-e0528 <shop-id> <room-export.json>` | `writes: 0`, `mismatches: []`, `binding.decision != "blocked"` | `<none>` |
| Seed plan | `... --seed-plan ...` | `writes: 0`, `blocking: []` | `seedDigest`, `pendingDigest` |
| Legacy intents | `... --legacy-intents ...` | `writes: 0`, `blocking: []`, `operations: []` | `convertedDigest`, `pendingDigest` |
| Activation plan | `... --activation ...` (after §5) | `writes: 0`, `blocking: []`, all gates `ok` | `parityDigest` |

Commands are exactly `node tools/firestore/live-sync-migrate.mjs <flag> PROJECT SHOP
SOURCE_JSON [OTHER_JSON ...]`; there is no `--epoch` flag — the epoch is derived.

| Exported inventory | Count | Digest |
| --- | --- | --- |
| Room export (shop phone) | `<n>` products | `<export digest>` |
| Room export (second phone, if any) | `<n>` products | `<export digest>` |
| Device origin mapping | `<deviceId -> originLabel>` | `<n>` |
| Migration operation IDs | `<ids>` | |

Preserved and must be recorded, not re-created: sale ids, stock operation ids,
committed results, legacy queue/edit-generation identities, private photo manifests.
Their counts come back under `preserved` in the seed and legacy-intent plans.

## 5. Preflight evidence (`BIKEPART_ACTIVATION_PREFLIGHT`)

The activation plan fails closed without this. It must be inline JSON or a path to a
JSON file, and `parityDigest` must match the current activation plan exactly —
otherwise the run fails with `preflight-digest-stale`.

```json
{
  "rulesVersion": "<released ruleset id or release timestamp>",
  "functionsVersion": "<function revisions / deploy timestamp>",
  "indexesVersion": "<index id or index state timestamp>",
  "rulesSha256": "<64 hex chars>",
  "functionsSha256": "<64 hex chars>",
  "indexesSha256": "<64 hex chars>",
  "parityDigest": "<digest printed by the activation plan>",
  "checklist": {
    "wire-backend-rules": false,
    "lww-normalization": false,
    "durable-deletion": false,
    "dependencies-atomicity": false,
    "table-coverage": false,
    "financial-regression": false,
    "carts": false,
    "privacy-photos": false,
    "lifecycle-restore": false,
    "ui-end-to-end": false
  }
}
```

Set a checklist key to `true` only when the matching acceptance evidence in
[live-rollout.md](live-rollout.md) has actually been produced —
the tool cannot hear `false` as "not yet": any key that is not `true` blocks with
`preflight-checklist-incomplete`. The ten keys are fixed by the tool; do not
rename, add or omit one.

| Checklist key | Acceptance evidence (see live-rollout.md) | Verified on | Evidence location |
| --- | --- | --- | --- |
| `wire-backend-rules` | allowlists, result/manifest schemas, chunk addressing, trigger exports | | |
| `lww-normalization` | convergence, ordering, source timestamps, mirror guard | | |
| `durable-deletion` | console hard delete survives restart, no resurrection | | |
| `dependencies-atomicity` | parents wait/resume, manifests before heads, FK-safe snapshot | | |
| `table-coverage` | every table classified, unclassified fails, both directions | | |
| `financial-regression` | holds, allocations, last-unit races, lost ack, receipt recovery | | |
| `carts` | origin/number disambiguation, stale drafts, terminal states, preflight | | |
| `privacy-photos` | no private data in public queries; consent grant/deny/revoke/resume | | |
| `lifecycle-restore` | kill-after-commit, mutex, reconnect, permission change, sign-out | 2026-12-11 (emulator, active v2 marker; isolated Auth/Firestore/Functions) | [deployment record, K5 section](deployment-record-2026-12-11.md#k5-lifecycle-restore-evidence-2026-12-11) — 12/12 cases (`LiveSyncWorkerTest`, `RestoreActivationTest`, `LiveShopSyncEmulatorTest`, `LiveProductOutboundTest`): kill-after-commit before/after enqueue, photo-drain mutex, Drive restore of the private `productPhotos-<id>` head + blob + applied version, listener/outbound reconnect, permission change, sign-out, durable-cursor restart |
| `ui-end-to-end` | two instances update Room-backed screens; light/dark; large text | 2026-12-11 (emulator, two Firebase clients + two Room DBs; isolated Auth/Firestore/Functions stack) | [deployment record, K6 section](deployment-record-2026-12-11.md#k6-two-instance-end-to-end-evidence-2026-12-11) — `LiveProductOutboundTest#twoInstancesPropagateThroughRoomBackedScreens` (`OK (1 test)`, `INSTRUMENTATION_STATUS_CODE: 0`, 0 skips; two consecutive runs): instance A's real `Shop.writeCatalog` edit drained through the Functions emulator into instance B's Room, B's shipped `MainActivity` Stock screen showed the new title, and B queued no outbound echo. Light/dark + 200% text cited from `SyncStatusAccessibilityTest` / `ProductMetadataVisibilityTest`. |

`lifecycle-restore` is attested only for the emulator scope above. It is **not** attested
for a physical shop phone, two-device convergence on real hardware, a real Google Drive
account (the restore case uses the `MemoryDrive` transport in the production
`DriveBackup`/`LocalBackup` path), or process death caused by the OS rather than a
`Shop` close/reopen. A `true` for this key does not attest any other row.

`ui-end-to-end` is attested only for the emulator scope above: one outbound intent from
instance A through the Functions emulator into instance B's Room and B's shipped Stock screen,
with two independent Firebase clients and two independent Room databases on `emulator-5554`.
It is **not** attested for physical phones, two-device convergence on real hardware, real
network loss, or any production marker/data. Light/dark and 200% text are the existing
`SyncStatusAccessibilityTest` / `ProductMetadataVisibilityTest` evidence, not a new
parameterized run. A `true` for this key does not attest any other row.

## 6. Marker to be written

Exactly this document at `shops/<shop-id>/sync/live`, no extra fields:

```json
{
  "schemaVersion": 2,
  "minimumClientProtocol": 2,
  "datasetId": "<dataset-uuid>",
  "epoch": "<epoch-uuid>",
  "state": "<preparing | active>",
  "activationId": "<activation-uuid>",
  "seedDigest": "<seed digest>",
  "convertedDigest": "<converted digest>",
  "parityDigest": "<parity digest>",
  "legacyWriters": "blocked",
  "legacyCollections": "read-only",
  "counts": {
    "publicHeads": "<n>",
    "privateHeads": "<n>",
    "stockBalances": "<n>",
    "stockHistory": "<n>",
    "sales": "<n>",
    "carts": "<n>"
  }
}
```

A `preparing` marker must not advertise readiness before the entire validated seed
exists; a `blocked` marker fails closed and editing it is not a parity shortcut.

## 7. Recovery checkpoint and restore rehearsal

| Item | Value |
| --- | --- |
| Backup (phone A) taken at | `<UTC timestamp>` |
| Backup (phone A) digest / size | `<digest>` / `<bytes>` |
| Backup (phone B) taken at | `<UTC timestamp>` |
| Backup (phone B) digest / size | `<digest>` / `<bytes>` |
| Export snapshot digest | `<digest>` |
| Restore rehearsed | `<yes/no>` — if no, activation is blocked |
| Rehearsal result / restore point | `<result>` |
| Pre-activation rollback targets | see [deployment-record](deployment-record-2026-12-10.md#rollback-targets-pre-activation) |

## 8. Post-activation verification

- [ ] Re-read `shops/<shop-id>/sync/live` and confirm every field equals §6.
- [ ] Each phone binds the recorded epoch and a complete baseline.
- [ ] `roomCatalog/active`, `roomCatalog/cutover` and `offlineCheckout/current`
      still reference the recorded `datasetId`.
- [ ] Legacy publication/price/catalog writers are blocked; legacy collections are
      read-only, not a second source of truth.
- [ ] Stock search, printed product identity/SKU, details, cart origins and
      permitted history work on both phones.
- [ ] No `marker-identity-mismatch`, `already-activated-different-marker`,
      `preflight-digest-stale` or gate blocking codes in the final plan.

## 9. Decision

| Field | Value |
| --- | --- |
| Decision | `<advance | stop>` |
| Decided by | `<owner>` |
| Decided at | `<UTC timestamp>` |
| Scope actually activated | `<dataset/epoch/activation id>` |
| Open blockers | `<list, or "none">` |
| Rollback owner notified | `<yes/no>` |

If the decision is **stop**, record what was *not* done: no marker write, no seed or
legacy-intent conversion, no v2 business writes accepted, and preserve an evidence
snapshot of the marker, staging, inventories and results.
