# Automatic live sync — how it works

**Status: v2 is implemented in bounded form and emulator-verified; the backend is
deployed but NOT activated.** The backend (rules, indexes, five Cloud Functions) is
live in `bikepart-e0528`, but no `shops/bikepart-shop/sync/live` marker exists, so
v2 is inert and the shop still runs the legacy sync paths. The live artifact is
the `b63780e` deployment; later working-tree coverage changes are not redeployed.
Read this page to understand the mechanism; it is not an activation approval.

- Design decision: [ADR 0009](../adr/0009-automatic-live-sync.md)
- Wire contract: [live-protocol.md](live-protocol.md)
- Activation and rollback procedure: [live-rollout.md](live-rollout.md)
- What was deployed and what is still missing: [deployment-record-2026-12-10.md](deployment-record-2026-12-10.md)

## Contents

1. [What problem this solves](#1-what-problem-this-solves)
2. [The model in one picture](#2-the-model-in-one-picture)
3. [The pieces](#3-the-pieces)
4. [Vocabulary](#4-vocabulary)
5. [Lifecycle of one save](#5-lifecycle-of-one-save)
6. [Conflicts and awkward cases](#6-conflicts-and-awkward-cases)
7. [Trying it safely on emulators](#7-trying-it-safely-on-emulators)
8. [Production rollout](#8-production-rollout)
9. [Using it day to day](#9-using-it-day-to-day)
10. [Safety rules](#10-safety-rules)
11. [Current state](#11-current-state)

## 1. What problem this solves

A shop runs on more than one phone. Each phone has its own local database, and
today each kind of data syncs through a different mechanism: a catalog
publication, a selling-price listener, a stock outbox, a photo sync. Staff have
to visit a sync screen, and two people editing the same product need a human to
pick the winner.

Automatic live sync replaces that with one protocol for every shop business
record — products, categories, stock, sales, carts, photos — and no buttons.
Ordinary conflicts resolve by a fixed rule instead of a prompt. The rest of this
page describes the activated v2 behavior; the banner and Section 11 record what
is actually live today.

One design rule explains almost everything else:

> **Room is the only thing the UI reads. Firestore is only the wire.**

Every screen reads the local Room database, never the cloud. The cloud carries
changes between phones, so screens stay fast, work offline, and converge without
anyone pressing anything.

## 2. The model in one picture

```
  Phone A                      Cloud                        Phone B
  ┌──────────────┐      ┌────────────────────┐      ┌──────────────┐
  │   Compose    │      │  Cloud Functions    │      │   Compose    │
  │     UI       │      │  validate / decide  │      │     UI       │
  └──────┬───────┘      └─────────┬──────────┘      └──────┬───────┘
         │ reads/writes           │                        │
  ┌──────▼───────┐   requests     │   commits      ┌──────▼───────┐
  │     Room     │───────────────►│◄───────────────│     Room     │
  │ + outbox     │                │                │ + inbox      │
  └──────────────┘                ▼                └──────────────┘
                          Firestore documents
                     heads · commits · results · cursors
```

An edit becomes a durable intent in the local outbox, travels to a Cloud
Function, comes back as an immutable numbered commit, and is applied to the other
phone's Room in one transaction. Nothing else is a source of truth.

## 3. The pieces

| Piece | Role |
| --- | --- |
| **Room** (device) | The shop's ledger. The only read source for the UI and domain. |
| **Firestore** (cloud) | Shared document store: accepted records plus durable mailboxes for pending work. Not read by the UI. |
| **Cloud Functions** (5) | `liveRequestCreated` (validate an app request), `livePublicRecordWritten` / `livePrivateRecordWritten` / `liveDependencyCommitted` (console and dependency events), `liveReconcile` (scheduled every 5 minutes). Together they validate, normalize, publish and retry waiting work. |
| **Google Drive** | Private product photos only, in the Admin's own Drive folder via the `drive.file` scope. |
| **WorkManager** | Durable catch-up when the app is killed, backgrounded or restarted. Not a second protocol. |

The function tier exists because a phone must not be trusted to overwrite stock or
money, and because a raw Firestore console delete has no client to normalize it
into a durable tombstone.

## 4. Vocabulary

| Term | Meaning |
| --- | --- |
| **dataset** (`datasetId`) | Identity of a shop's data lineage. Two phones are the same shop only when their dataset ids match. The existing remote `roomCatalog/active` retains `9e827612-1173-4ded-95fd-baa611e80a89`; the phone export must match it before activation. |
| **epoch** | UUID for one migration/activation era, constant for the life of that activation. Derived from that dataset as `da6e5901-152d-555b-88ba-92dcccc0ae5f`. |
| **operationId** | Stable UUID for one save attempt. A retry reuses it so the server can answer "already applied" instead of charging stock twice. |
| **outbox** | Local table of changes saved but not yet confirmed remotely. Survives process death. |
| **inbox** | Staging for downloaded commits that are not yet fully applicable, for example while a parent record is missing. |
| **cursor / checkpoint** | "Everything up to revision N is applied." Prevents replay. |
| **head** | The current accepted value of one record, under `publicHeads`, `privateHeads` or `cartHeads` inside the generation, keyed by record key or cart id. |
| **commit** | Immutable numbered bundle of accepted changes with a digest, under `publicCommits`, `privateCommits` or `cartCommits`. History, not current state. |
| **result** | The server's terminal answer for one operationId: `applied`, `superseded`, `rejected`, or a waiting status. |
| **revision** | Monotonically increasing commit counter. |
| **audience** | Which stream a record belongs to: `public` (staff-visible), `private` (Admin-only, e.g. buying price), `cart` (draft carts). Separate documents, because Firestore rules cannot hide a field inside a readable document. |
| **LWW** | Last-writer-wins: the later recorded edit wins for ordinary descriptive fields. |
| **edit stamp** | `(editedAtMillis, counter, actorId, operationId)`. Stamped once, at local commit, never restamped on retry. |
| **tombstone / `deleted`** | A durable deletion marker, distinct from `archived` (zero-stock hide). Keeps id, stock baseline, cart references, receipts and history. |
| **digest** | SHA-256 of a payload. Same operationId with a different digest is rejected, not merged. |
| **idempotent** | Safe to repeat. A lost acknowledgement returns the original result. |
| **waiting-dependency** | The request references a record the backend has not accepted yet. Held and retried, with no business effect. |
| **origin device** | The phone that created a cart. Only that phone may complete its checkout. |
| **checkout fence** | Shop-wide counter advanced by a product deletion, forcing in-flight checkouts to review instead of selling a stale cart. |
| **marker** | `shops/{shopId}/sync/live`. The single on-switch: `state: active` means v2; absent means legacy; `blocked` fails closed. |

## 5. Lifecycle of one save

### Outbound (the phone that made the edit)

1. The user saves. A single Room transaction writes the business row, computes the
   changed fields, stamps `editedAtMillis`/`counter`, mints the `operationId`, and
   inserts an immutable outbox body. All or nothing.
2. Only after that transaction commits does the app signal the network layer. No
   network call ever runs inside a Room transaction.
3. The foreground coordinator, or WorkManager when nobody is watching, uploads the
   body to `liveGenerations/{epoch}/requests/{operationId}`.

### In the cloud

4. The Firestore trigger validates the envelope, the operation identity and the
   payload, and reads the marker plus **current** server membership — cached
   grants do not authorize anything.
5. A result already stored for the same digest is returned as-is. Same operationId
   with a different body is rejected.
6. The function reads the affected heads and dependency heads, applies per-field
   LWW, and validates the resulting record graph and numeric bounds.
7. In one transaction it writes the new heads, a new commit and revision, and the
   terminal result, then mirrors the accepted public values to the console-editable
   documents.
8. A missing parent produces a waiting result with no stock or business effect,
   retried when the parent lands.

### Inbound (every other phone)

9. The listener requests commits after its cursor, paged at 50, re-verifying
   dataset, epoch and membership on each pass.
10. The whole manifest is applied in one Room transaction — parents before
    children, tombstones included — and the cursor advances in that same
    transaction.

Foreground convergence is a matter of seconds. Background catch-up is
opportunistic: Doze or a force-stop delays it, and no continuous guarantee is
promised.

## 6. Conflicts and awkward cases

| Case | Behaviour |
| --- | --- |
| Two people edit the same price | Later edit stamp wins; no Admin prompt. |
| They edit different fields of the same product | Both survive; LWW is per field. |
| A device clock is far in the future | Rejected as skew, work retained; it never wins forever. |
| An old offline edit arrives after a delete | The tombstone wins; stale drafts cannot resurrect it. |
| Stock, sales, allocations, receipts | Never LWW. Only the transactional stock engine, with holds and immutable receipts. |
| Two phones check out the same cart | Only the origin phone may complete it; the server re-checks cart version and origin. |
| A console document is hard-deleted | Normalized to a tombstone using the source event's time, not function run time. |
| A product in an unfinished cart is deleted | Checkout is blocked until the line is removed; the line stays visible and explainable. |

Category attributes, ordered photos, fitment/location sets and complete cart lines
are coherent groups: one stamp per group, never merged entry by entry.

## 7. Trying it safely on emulators

Everything below uses the isolated `demo-bikepart-permissions` project and never
touches live data.

```sh
# terminal 1 — local Firebase
npx -y firebase-tools@latest emulators:start --only auth,firestore --project demo-bikepart-permissions

# terminal 2 — connect the device
adb devices
adb -s emulator-5554 reverse tcp:9099 tcp:9099
adb -s emulator-5554 reverse tcp:8080 tcp:8080

# terminal 3 — two-phone scenarios (two Room databases, one device)
./gradlew :app:connectedDebugAndroidTest \
  "-Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.RoomCatalogEmulatorTest#competingOnlineCheckoutsLeaveOneReceiptAndOneStockDeductionInRoom" \
  "-Pandroid.testInstrumentationRunnerArguments.catalogAuthPort=9099" \
  "-Pandroid.testInstrumentationRunnerArguments.catalogFirestorePort=8080"
```

The two port arguments are mandatory; without them the instrumentation tests are
skipped rather than failed. See [tools/firestore/README.md](../../tools/firestore/README.md)
for the full list of two-phone scenarios. These existing emulator checks exercise
the legacy two-phone flows; the protocol notes that they do not by themselves
verify v2.

## 8. Production rollout

Activation is one atomic marker written only after every gate passes. The order is
fixed by [live-rollout.md](live-rollout.md).

| # | Step | State for `bikepart-shop` |
| --- | --- | --- |
| 1 | Authorize project, billing, region, IAM, artifact | Done — Blaze, `asia-south2`, operator-owned ceiling |
| 2 | Deploy rules, indexes, functions | Done — see the [deployment record](deployment-record-2026-12-10.md) |
| 3 | Read-only inventory (`--dry-run`) from both phones' export JSON | Blocked — no export file available |
| 4 | Read-only seed plan (`--seed-plan`) and legacy-intent settlement (`--legacy-intents`) | Blocked — one unsettled legacy intent, and the pre-v2 app keeps producing more |
| 5 | Verified backup plus restore rehearsal | Not done |
| 6 | Parity report and `BIKEPART_ACTIVATION_PREFLIGHT` with all ten checklist keys literally `true` | Blocked — parity needs step 3 |
| 7 | Publish the single `sync/live` marker (`--activation`) | Gated on steps 3–6 |
| 8 | Both phones re-verify product, SKU, stock, carts, then resume trading | Not started |

The migration tool has four modes and **all four are GET-only**:

```sh
FIRESTORE_EMULATOR_HOST=127.0.0.1:PORT \
  node tools/firestore/live-sync-migrate.mjs --dry-run PROJECT SHOP \
  selected-phone.json other-phone.json
# modes: --dry-run | --seed-plan | --legacy-intents | --activation
```

`--dry-run`, `--seed-plan` and `--legacy-intents` print a deterministic JSON plan
with `writes: 0`. Exit status is `0` when clean, `1` when mismatches or blocking
codes exist, `2` for usage or input errors. Only the `--activation` plan can emit
a write operation, and only when every gate passes; the tool itself never writes.

**The missing input only the shop can produce:** on each phone, run
**More → Google Account → Export catalog for cutover** and keep the JSON. That
export is the input to steps 3–6. The control is present at commit `ea3ad6c` and on
installed pre-v2 builds.

## 9. Using it day to day

After activation, the day-to-day experience is:

- **Nothing to press.** The status screen reads: "Sync runs automatically for every
  save. You never need this screen to keep working."
- **More → Sync status** becomes a diagnostic: pending count, last successful sync,
  stock conflicts, photo consent state, and the offline-checkout designation and
  retirement controls.
- **Manual catalog publication retires.** Legacy collections stay read-only for
  audit and rollback; they do not remain a second source of truth.
- **Setup is once per shop:** the Admin signs in, membership is active, the dataset
  matches, photo consent is requested during Admin account setup, and every reconnect
  re-verifies dataset, epoch and membership. Silent already-authorized startup
  remains a verification gate.
- **Offline still works.** Carts, arrivals and corrections queue locally. An
  offline sale requires the designated phone's allocation and proof.

## 10. Safety rules

1. Stock, sales, allocations and receipts are never last-writer-wins.
2. Never clear Room, never run a destructive migration, never restore an old backup
   to "fix" sync, never replay historic sales. Restore is a staged, validated
   recovery, not a rollback primitive.
3. A delete is a tombstone, not a `DELETE`: identity, stock baseline, cart
   references and receipts survive.
4. Retries reuse ids. Same operation and digest returns the original result, which
   is why a lost response cannot double-sell.
5. Audiences are separate documents. Staff never receive costs, customer text,
   photo ids or tokens.
6. Activation is one atomic marker, not a UI toggle, and it is effectively one-way:
   after activation a rollback is a reconciled recovery plan.

## 11. Current state

| Item | Value |
| --- | --- |
| Branch | `feature/automatic-live-sync` |
| Deployed backend | ruleset `4204096e-…`, five functions `ACTIVE` in `asia-south2`, one `sync` collection-group index `READY`; artifact `b63780e` |
| v2 marker | `shops/bikepart-shop/sync/live` → HTTP 404 |
| Effect | Backend inert; the shop continues on legacy sync |
| Outstanding | Room export from each phone, legacy-intent settlement, backup and restore rehearsal, parity, ten checklist attestations, activation approval |

The live functions, rules and index are the `b63780e` artifact; the later
working-tree coverage changes (carts, photos, table coverage and enrollment) are
not redeployed.

The full blocker list and its evidence live in
[deployment-record-2026-12-10.md](deployment-record-2026-12-10.md) and
[implementation-status.md](implementation-status.md).
