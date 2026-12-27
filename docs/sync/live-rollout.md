# Automatic live sync rollout and rollback

> The v1 catalog/price cutover procedure described in earlier revisions is retired; see [ADR 0010](../adr/0010-remove-legacy-sync-protocol.md).

**Planned procedure; no production activation, deployment or billing approval is
recorded by this document.** [ADR 0009](../adr/0009-automatic-live-sync.md) is a
design decision, not operational signoff. Follow the
[protocol](live-protocol.md) and [console editing boundary](console-editing.md).

## Authorization and evidence gates

Before production work, obtain explicit authorization for the exact Firebase
project/shop/dataset, region, Cloud Functions deployment and IAM, Blaze billing
and cost ownership, rules/indexes, migration data writes, client release and
activation/rollback window. Do not guess a project ID or run default
`firebase deploy`. No live shop install, destructive reset, membership change or
production console edit is authorized by implementation work alone.

Record an operator-owned rollout manifest with:

- Exact project, shop, dataset and epoch; current marker and minimum protocol.
- Approved client build/protocol/schema and backend/rules/index deployment
  versions; region, IAM and billing approvals, operator and recovery owner.
- Each source inventory/export digest and count, device origin mapping, migration
  operation IDs, pending/rejected/waiting work and parity report.
- Verified recovery checkpoints/backups, restore rehearsal, cutover time, actual
  validation reports and the decision to advance or stop.

Reports/backups can contain shop data and belong in protected recovery storage,
not Git. Never include tokens, installation secrets or customer data in a PR.

## 1. Establish the source inventory without writing

Read [setup](../../SETUP.md), [schema history](../../app/schemas/README.md), the
[existing emulator guide](../../tools/firestore/README.md) and actual tool help
before running anything. J1–J5 of the implementation plan propose
`tools/firestore/live-sync-migrate.mjs` and its tests. Their existence, supported
flags, dry-run behavior and output must be checked before use; this document
does not invent an activation command. The v1 cutover tooling no longer exists;
v2 migration is only the read-only inventory, seed-plan and activation commands
below.

A proven read-only `--dry-run` must inventory both phones' Room-approved dataset
IDs, remote active generation, catalog IDs/SKUs/QRs,
stock and immutable sale/operation identities, private photo manifests, unfinished
carts, origins, allocation designations and pending checkout/review state.
Verify the dry-run makes no writes. Protect complete backups from both phones
and verify them as restore points before any authorized write freeze.

**Stop conditions:** independent nonempty datasets, unmatched identities,
conflicting barcode assignments, unresolved receipts/holds/reviews, absent origin
provenance, unknown timestamp ordering, missing private data/access, incomplete
source inventory or an unverified recovery point. Do not choose the larger
revision, merge by title, replace another phone's dataset, or empty Room to make
binding succeed. Resolve identity/ownership explicitly with the Admin.

## 2. Prepare an inactive generation and rehearse

Under separately authorized migration writes, retain shop/dataset/product/cart/
sale/operation identities. Use one stable migration epoch and deterministic
migration operation IDs across resumptions. A backend marker may be `preparing`;
it must not advertise active readiness before the entire validated seed exists.
A `blocked` marker fails closed; changing it is not a shortcut around parity.

Seed accepted heads, version/tombstone evidence, complete commit chunks/manifests,
authorized history and cart origins. Keep audiences separate. Existing stock
opening/receipt/movement history is confirmed history, not commands to repeat
stock additions or deductions. Preserve financial receipt and operation identities.

Conversion of pre-v2 intent is out of scope: the v1 protocol and its queue
were removed ([ADR 0010](../adr/0010-remove-legacy-sync-protocol.md)).
Preserve existing operation, receipt and identity values, keep upload/resume
checkpoints recoverable, and never restamp an aged local edit with
migration-time now. Signed-out local data must not attach to the next
arbitrary account.

For schema 24 verify additive upgrades from actual supported schemas (including
1–7 and 17–20), unchanged IDs/history/stock, FK/integrity checks, `deleted`
separate from `archived`, and origin-aware cart-number uniqueness. Test portable
backups against source schema versions. Preserve portable business version and
tombstone evidence; exclude device queues, inboxes, checkpoints, clock/errors,
receipt authority, credentials and allocation proofs. Excluded portable queues
must not cause unconfirmed restored business values to disappear: reconcile those
values rather than calling the snapshot a fresh edit or stock command.

Retain existing server history for audit/rollback, not destructive clearing. Verify
restart/resume at each staging boundary produces the same seed and no duplicate
sale, assignment history, opening stock or converted intent.

## 3. Validation before activation

Run against isolated synthetic fixtures, never concurrent resetters of the same
emulator project. Existing legacy permissions tests reset their demo database;
run them before other fixtures. Missing prerequisites, assumptions that skip
integration cases, or missing classes are blockers, not passes.

Required evidence:

| Gate | Acceptance evidence |
| --- | --- |
| Wire/backend/rules | Frozen per-record allowlists, result/manifest schemas and chunk addressing; actual trigger exports load; unknown fields/types, future skew, reused IDs and audience spoofing rejected |
| LWW and normalization | Same-field/disjoint-field edits converge; older offline uploads lose correctly; source-event timestamps survive delayed/reordered functions; mirror loop guard and conditional mirroring tested |
| Durable deletion | Console hard delete with all phones offline survives restart; old edits/backups do not resurrect; malformed console data cannot invalidate Room screens |
| Dependencies/atomicity | Missing parents wait/resume; complete manifests precede heads; incomplete chunks cannot advance cursors; FK-safe Room transaction emits a coherent snapshot without echo intent |
| Table coverage | All 41 current schema-1 tables explicitly classified; future unclassified table fails; both app and console directions tested for each editable family |
| Financial regression | Existing staged holds, allocation proofs, last-unit races, lost acknowledgment, stable receipt recovery, revocation/review and immutable history exercised through real entry points |
| Carts | Origin/number disambiguation, stale buffered drafts, complete line groups, terminal discard/completion, origin-only online/offline checkout and version/digest preflight verified |
| Privacy/photos | Public queries cannot fetch private costs/customer/photos/proofs/history; Admin Drive consent grant/deny/revoke/account-switch, resume and missing/corrupt blobs tested |
| Lifecycle/restore | Kill-after-commit recovery, worker/foreground mutex, KEEP race, listener reconnection, permission changes, sign-out and same-dataset storage-generation replacement tested |
| UI/end-to-end | Two real emulator instances update open Room-backed screens without sync/settings visits; manual sync controls retire only when replacement works; light/dark and large-text status/recovery remain usable |

Build/unit/lint commands from repository root, after applicable source exists:

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug :app:assembleDebugAndroidTest --console=plain
git diff --check
```

The planned v2 backend gates, **only after the named implementation and scripts
exist and have been inspected**, are:

```sh
npm --prefix functions ci
npm --prefix functions run test:unit
node --test tools/firestore/live-sync-migrate.test.mjs
npx --yes firebase-tools emulators:exec --only auth,firestore,functions --project demo-bikepart-permissions \
  'node --test tools/firestore/permissions.test.mjs && npm --prefix functions run test:emulator && node --test tools/firestore/live-sync.test.mjs'
```

These are future validation entry points, not commands run or passes claimed by
this documentation change. New Android integration tests must fail loudly without
required emulator arguments; use authorized synthetic targets, discover serials
with `adb devices`, build/install current test artifacts and inspect actual test
class/method output. Keep existing checkout, stock, photo, backup/restore,
permissions and catalog-upgrade regressions. An adb exit code alone is not a pass.

Record local commit, backend acceptance and Room application separately using
monotonic clocks. The controlled two-device demo targets convergence within
10 seconds **after backend acceptance**; this is a test timeout, not a production
latency SLA. Do not claim hardware printing/camera verification from emulators.

## 4. Parity and the activation boundary

Before activation compare complete source inventories with seeded heads,
histories, origins, counts and digests, including private streams and durable
pending work. Verify rules/functions/indexes, minimum-client enforcement and a
complete baseline on each phone. Compare identities and balances, not only counts.
Verify a new v2 product/stock/checkout can use v2 dependency readiness from the
accepted baseline.

Only after explicit activation approval publish one atomic backend-managed marker
at `shops/{shopId}/sync/live` with `schemaVersion: 2`, the verified `datasetId`,
stable migration `epoch`, `state: active`, `minimumClientProtocol: 2`. Required
seed chunks/manifests must exist and validate first. Re-read the exact marker and
verify each client binds that epoch and complete baseline. The active marker
blocks pre-v2 writer builds; they must not run beside v2. Retained v1
Firestore documents are read-only evidence, never a second source of truth.

Resume authorized business work only after both phones verify Stock search,
printed product identity/SKU, details, cart origins and permitted history through
Room. Observe pending/accepted/superseded/rejected/waiting counts and safe errors,
commit progress, function recursion/cost and stock/receipt parity. Near-real-time
foreground and opportunistic background expectations remain distinct.

## 5. Rollback before activation

1. Confirm no activation occurred and no v2 business writes were accepted;
   preserve an evidence snapshot of the marker, staging, results and inventories.
2. Stop preparation and verify no migration invocation remains in flight.
3. Under explicit scope approval, remove **only unactivated v2 preparation** for
   that epoch, or retain it blocked for diagnosis. Never broadly delete a shop,
   its histories, legacy collections or Room data.
4. Keep local financial recovery work intact. Release only preparation locks
   that have been verified safe to release; a previous client build may resume
   only after source parity and recovery checks show it is unchanged.
5. Retry with the same resumable identity where safe, or record why a new epoch
   is needed. Do not reuse operation IDs with different bodies.

## 6. Rollback/incident response after activation

Activation is a protocol boundary, not a reversible UI toggle. A new receipt,
stock operation, tombstone or draft may already exist only in v2.

1. Pause new unsafe submissions/console operations through an approved fail-closed
   mechanism and preserve in-flight outcomes, both phones' durable queues,
   accepted heads/results/commits, receipts, version evidence and recovery copies.
   Do not delete a marker or change epoch as an improvised rollback. Re-read the
   actual state and account for transactions already submitted before the pause.
2. Prefer a compatible v2 fix and resume after reconciliation. Retain original
   operation IDs/stamps; retries must resolve original results rather than create
   new stock/sale effects. Keep completed cash sales available for Admin review.
3. If a reversion to a previous client build is unavoidable, obtain a
   separately approved reconciled rollback plan. Inventory every accepted and
   pending post-cutover change, confirm financial/receipt/allocation parity,
   map only compatible changes and preserve terminal/deletion evidence.
   Unknown/lost edit times remain recovery issues, not invented migration-time
   stamps.
4. Prove a single writer boundary, compatible clients/read models and explicit
   minimum-protocol transition before re-enabling a previous client build's
   writers. Prevent old phones from replaying stale drafts or stock allowances.
   Do not blindly re-enable an old client build's writers, lower the minimum
   protocol or restore legacy copies.
5. Re-run parity and affected regressions, re-read the exact target marker/data,
   and record the recovery checkpoint and responsible operator before resuming.

**Never clear Room, use destructive migration, overwrite with an old backup,
replay historic sales, fabricate zero stock or discard queues to hide a sync bug.**
Restore is a validated staged recovery with storage-generation guards and version
reconciliation, not a financial rollback primitive. Raw IAM corruption of
internal financial documents requires explicit business reconciliation; the
console bridge cannot promise arbitrary privileged edits are reversible.

## Coordinated release of initial buying price and historical opening cost

An Admin product creation captures the existing public create-product command and
a separate private edit in one Room transaction. The private edit includes
`productCosts-<id>` (current buying price, including zero) and, only for positive
opening quantity, `openingCosts-<id>` (original buying price and original opening
operation ID). The opening cost is immutable and only accepted against the
original confirmed stock operation by the creating Admin. A later pricing edit
updates current price, not the historical opening price. Neither private amount
belongs in public product or opening-stock records. There is no additional
stock initialization, new Room table, Room version bump, or backup-format bump.

This is an additive **private** wire vocabulary change for protocol 2, not a
compatible mixed-version rollout. Old Admin apps reject an unknown openingCosts
record and cannot advance the private cursor past it (fail closed; no skipping or
rewriting history). Staff/public readers never receive this record. Never
automatically reconstruct historical cost from a mutable current price or an
older device's unverified local copy. Existing incomplete pre-change records
remain incomplete until separately authorized and verified recovery.

Before deploying to connected Staging, pause writes and confirm every Admin device
is available for the matching app update. Under separate deployment approval,
update Firebase Functions and rules first while writes remain paused, install
the matching Staging app on all Admin devices, verify their protocol/setup and
resume writes only after both match. Verify create with quantities zero and
positive, two Admin devices receiving the same current and original opening
cost, later price changes leaving history unchanged, Staff denial, offline
retry, fresh Admin setup and backup/restore consistency. Keep production
unchanged until separate promotion and release approval. Do not roll back to an
old Admin reader after a new private record exists; use a compatible fixed build
or keep that client blocked.
