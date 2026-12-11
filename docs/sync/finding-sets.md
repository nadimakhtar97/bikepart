# Makes, models, locations and product sets

This E3 slice extends the **inactive** automatic live protocol. It does not enable
production enrollment/listeners, replace stock or remove the existing manual controls.
See [implementation status](implementation-status.md) and [ADR 0009](../adr/0009-automatic-live-sync.md).

## Public wire contract

| Record | Fields |
| --- | --- |
| `makes-{uuid}` | `name`, `retired` |
| `models-{uuid}` | immutable `makeId`, `name`, `retired` |
| `locations-{uuid}` | `name`, `retired` |
| `products-{uuid}.fitments` | Complete UUID-sorted array of model IDs; one LWW stamp |
| `products-{uuid}.locations` | Complete UUID-sorted array of location IDs; a separate LWW stamp |

Explicit `[]` clears a set. An omitted patch field is unchanged. Older complete
heads without either set remain compatible and do not erase installed join rows.
There is no member-by-member union: the winning complete set replaces all its joins.
Duplicate/unsorted IDs, invalid types and references fail validation, not repair.

The existing bounded protocol still limits requests to 16 changes, record/commit
manifests to 16 distinct dependencies, requests to 100 KiB and complete commits to
400 KiB. Individual arrays validate at most 100 members, but that is **not** a
promise that 100 referenced lookups fit the aggregate dependency budget. Unsupported
oversized captures remain durable/held or receive an explicit backend rejection;
no member or private field is silently stripped to make a request fit.

## Mutation and projection boundaries

- Existing `ShopViewModel.write` / `Shop.writeCatalog` transaction boundaries now
  capture make/model/location creation and retirement as well as product set edits.
  No new repository or direct network mutation path was introduced. Normal UI has
  creation/retirement actions; lookup rename is exercised through console CRUD, not
  a newly invented Android rename UI.
- Normalized make/location names are globally unique; model names are unique within
  their make. Retired/deleted rows reserve names. Backend normalization uses the
  same pinned ICU/Unicode contract as categories. A model cannot change make.
- Inferred dependencies include model → make and product sets → models/locations.
  Reversed delivery waits durably. Both complete accepted and optimistic graphs
  are planned/validated before SQL; writes insert makes before models and all parents
  before join replacement, without `REPLACE`.
- Local retirement and console hard-deletion retain parent rows and existing sets.
  New assignments to retired model/make/location identities are rejected; retained
  assignments remain readable. Prior accepted sets establish retention, not a newer
  optimistic join set. Incompatible pending selection stages accepted retirement
  until its authoritative result permits safe reprojection.
- New product creation can include its category, make/model/location graph and sets
  in the existing bounded create-once opening-stock command. Replayed requests retain
  original operation/body/stamps and cannot issue another opening effect.
- Remote application and matching acknowledgment reprojection never enqueue an echo,
  alter product/SKU/dataset identity, rewrite receipts or treat stock as an editable set.
- Existing `CatalogDraft.selectable` already filters retired makes/models when copying
  or prefilling; it needed no implementation change. Existing local finding validation
  already permits retaining, but not reselecting, retired assignments.

## Executed verification

Actual synthetic Android target: `emulator-5554`. Actual isolated services:
Auth 9330 / Firestore 8330 / Functions 5330; later fresh rules verification used
9340 / 8340 / 5340. No production activation, physical phone, commit, push or deployment.

- Behavioral RED → GREEN: lookup business rows existed with zero intents; finding-only
  edit had zero intents; enrolled standalone lookup remained held; reversed inbound
  graph failed materialization; empty tombstones failed retirement; duplicate name hit
  SQLite instead of preflight; model changed make; optimistic selection falsely justified
  accepted retired selection; incompatible pending selection failed to stage retirement.
  Backend REDs additionally covered lookup/set admission, normalization, immutable make,
  hard deletion, retirement admission and aggregate creation.
- Four local-capture, twelve real Room-apply and four real exported-trigger/two-Room
  tests pass. Supplemental rollback, LWW, acknowledgment, omitted-field, offline/reopen,
  aggregate opening replay and bounds cases are post-change coverage, not retroactive REDs.
- The existing finding-domain cases and real application retirement/details workflow
  pass. The workflow's old Back and retirement-text selectors were corrected to the
  current accessible back control and clickable lookup row; production UI was unchanged.
- Current JVM gate: 51 tests, no failures/errors/skips. Debug APK, lint and test APK
  assembly succeeded. Parent-run Node unit / existing permissions / exported backend /
  live rules suites: 36 / 15 / 72 / 21 passes, no skips. A fresh 21-case live rules run
  followed exact loaded-rule byte comparison. All selected Android source method names
  and declared run totals were machine-checked.
- Across the selected Android runs, latest unique outcomes are **120 passed / 1 failed**
  across 121 cases. The remaining failure is
  `LiveSyncLocalWriteTest.receivingPricePersistsIntentWithArrivalAndRepricesOnlyDrafts`:
  expected a public price intent after receiving, actual zero. `Shop.receiveStock` queues
  stock only. This is recorded on existing E6 card `t_4cb0af94`, not fixed or hidden by E3.
  The 59-case transport/schema batch and 28-case financial/backup batch both passed.

Evidence in active-profile scratch: `e3-verification.json`, `e3-feature-final.log`,
`e3-feature-repeat.log`, `e3-transport-regressions.log`, `e3-engine-regressions.log`,
`e3-ui-final2.log`, `e3-final-build.log`, `e3-{unit-final,permissions,backend,rules}.log`
and `e3-fresh-rules-verification2.log`. The inspected synthetic screenshot
`e3-finding-retired.png` shows retained shelf retirement and opening stock of 12 pieces;
the long model label is visually ellipsized, so it does not prove unrestricted label
readability or Light/Dark/large-text accessibility. Full F5/UI rollout gates remain.

Preserve failed-run evidence: initial E2E fixture lacked a source listener and tried
an unauthorized Staff stock-opening read. Both were corrected in tests, not rules.
An accumulated ruleCoverage response exceeded its 100 MiB gRPC budget (HTTP 429); the
fresh comparison then initially normalized CRLF incorrectly. Exact-byte comparison
and the subsequent fresh rules suite passed. Neither failure is a security pass.

## Local service cleanup limitation

The bounded fresh `emulators:exec` services shut down; their configured ports were
read back with no listeners. The earlier E3 background launch survived termination
of its tracked shell. Owned endpoint listeners remain on 9330/8330/5330/4430/4530/
9230/9430 (Node PID 26152, Java PID 28076 at inspection). Force cleanup was approval-
blocked in this headless run; no workaround or unrelated process termination was
attempted. The pre-existing C14 instance was left untouched. An operator should stop
only the verified E3 tree before reusing those ports.
