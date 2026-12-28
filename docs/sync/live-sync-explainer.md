# How BikePart sync works

**Status: v2 is implemented in bounded form, emulator-verified, deployed and ACTIVE on `bikepart-e0528` / `bikepart-shop` (marker `sync/live` active, dataset `9e827612...`, epoch `1def7bbb...`, activation `7731e74c...`, shop phone enrolled). The pre-v2 catalog/price protocol and its cutover tooling have been removed ([ADR 0010](../adr/0010-remove-legacy-sync-protocol.md)), so v2 is the only catalog and price write protocol. Remaining gaps are listed in [implementation-status.md](implementation-status.md).**

- Design decision: [ADR 0009](../adr/0009-automatic-live-sync.md)
- Wire contract: [live-protocol.md](live-protocol.md)
- Activation and rollback procedure: [live-rollout.md](live-rollout.md)
- What was deployed and what is still missing: [deployment-record-2026-12-11.md](deployment-record-2026-12-11.md)

## Contents

1. [What problem this solves](#1-what-problem-this-solves)
2. [When it helps](#when-it-helps)
3. [Follow one edit](#follow-one-edit)
4. [What crosses between phones?](#what-crosses-between-phones)
5. [Small glossary](#small-glossary)
6. [Conflicts and awkward cases](#6-conflicts-and-awkward-cases)
7. [Trying it safely on emulators](#7-trying-it-safely-on-emulators)
8. [Production rollout](#8-production-rollout)
9. [Using it day to day](#9-using-it-day-to-day)
10. [What to improve before widening the rollout](#what-to-improve-before-widening-the-rollout)
    - [Safety rules](#10-safety-rules)
11. [Current state](#11-current-state)

## 1. What problem this solves

Staff can keep working from each phone's own shop records when the connection
drops. Supported product edits are sent automatically once the phone can reach
the shared shop. Stock, completed sales and photos have their own checks.
This does not make unfinished carts shared or turn a Drive backup into live sync.

One design rule explains almost everything else:

> **Room is the only thing the UI reads. Firestore is only the wire.**

Every screen reads the local Room database, never the cloud. The cloud carries
changes between phones, so screens stay fast, work offline, and converge without
anyone pressing anything.

**Short version:** BikePart saves changes to Room on the phone first. When it can
connect, it sends supported changes to Firebase and brings accepted changes back
into Room. The screens read Room, not Firestore. **Stock and receipts have their
own safeguards; they are not "whichever edit arrived last."**

This guide describes the code on `develop`. The
[December 11 activation record](deployment-record-2026-12-11.md#j8-activation--2026-12-11-in-place-no-wipe)
records one shop's in-place activation and an enrolled installation. It doesn't
verify a live product write or a two-physical-phone rollout. For detailed scope
and historical results, see [implementation status](implementation-status.md).

## When it helps

| In the shop | What BikePart does |
| --- | --- |
| You edit a part description while offline | The change is visible on this phone. For a supported edit, the phone keeps a durable copy to send once the right account, shop, and connection are available. Seeing it here does not mean another phone has received it yet. |
| Two authorized phones edit the same part | Different supported fields can both survive, such as a description and a low-stock threshold. If both change the same field, the later recorded edit wins, not the upload that arrived last. A group such as category and its attributes travels together. |
| You receive stock or take cash | Stock movements and completed receipts use the stock engine. An online shared checkout uses temporary holds and one confirmed sale record. A shared offline sale requires the designated installation and enough allocated units. A draft cart isn't a reservation. |
| A part is deleted | A deletion marker hides it from normal sale/search use without erasing its ID or history. Old edits can't bring it back. An authorized restore is a separate action. |
| The shop phone is replaced | Follow [phone replacement](../active-phone-replacement.md) and [safe restore](../safe-restore.md). A Drive backup is a recovery snapshot, not live inventory sync; restoring it does not transfer the old phone's enrollment or offline checkout authority. |

## Follow one edit

```text
Phone A                         Firebase                         Phone B
Save -> Room + outbox -------> validate -> commit ------------> inbox -> Room -> screen
           ^                      |
           +----- result ---------+
```

1. **Save locally.** A supported change and its outgoing record are saved in one
   Room transaction. The outgoing record keeps the same operation ID and edit
   stamp on retry. If the right shop/installation isn't enrolled yet, eligible
   edits can wait locally instead of being sent under a different account.
2. **Send when authorized.** The app checks the signed-in member and that the
   local dataset matches the active shop. The foreground coordinator tries to
   send; WorkManager helps the outbox catch up later. Background execution is
   subject to Android scheduling and connectivity, not a delivery deadline.
3. **Decide in Firebase.** A Cloud Function checks permissions, record shape,
   dependencies and edit order. It writes the accepted records, a numbered
   commit, and the result together. A missing dependency can leave the request
   waiting. An older edit may be marked superseded (the newer value stays).
   Repeating an already accepted request returns its saved result
   rather than applying it again; the same ID with a different body is rejected.
4. **Apply in Room.** Other authorized phones listen for accepted commits.
   They validate and stage them, then apply in order. A complete commit and its
   checkpoint are saved together so a restart can't report an unapplied change
   as done. Sending phones also reconcile accepted changes before clearing the
   outgoing record.

Developer entry points:
[local capture](../../app/src/main/java/com/nadim/bikepart/shop/LiveSyncWrites.kt),
[foreground coordination](../../app/src/main/java/com/nadim/bikepart/ShopSyncCoordinator.kt),
[background work](../../app/src/main/java/com/nadim/bikepart/OutboxSyncWorker.kt),
[cloud decision](../../functions/src/process-request.mjs),
[receive listener](../../app/src/main/java/com/nadim/bikepart/sync/LiveShopSync.kt),
and [Room apply and checkpoint](../../app/src/main/java/com/nadim/bikepart/shop/Shop.kt#L410-L454).

## What crosses between phones?

- **Catalog:** Supported product fields, categories, attributes/options, and
  make/model/location records use the shared catalog stream. A new product
  with opening stock uses an explicit create-once command: a retry doesn't
  add the same opening stock twice.
- **Admin data:** Buying costs and supported photo references use a separate
  Admin-only stream. Photo files are fetched through permitted Google Drive
  access; Firestore doesn't carry the image bytes. This is separate from Drive
  backups and doesn't imply cross-account access to private files.
- **Stock and completed sales:** [The stock engine](../../app/src/main/java/com/nadim/bikepart/sync/StockSync.kt)
  handles movements and confirmed receipts. In online shared checkout, the
  same sale ID reuses the confirmed receipt if the response was lost. Room
  saves the receipt and stock effects without deducting twice. A product
  deletion can invalidate pending online checkout attempts; review and retry
  rather than assuming the old attempt is still valid. See the
  [receipt boundary](receipt-boundary.md).
- **Unfinished carts:** Some draft and terminal-cart code exists, but the
  current foreground listener starts only public and Admin-private streams, and
  the checked-in rules don't grant cart stream reads. Don't promise that an
  unfinished draft on phone A will appear on phone B. A completed receipt
  uses a separate path.
- **On-device state:** Queues, checkpoints, preferences and local enrollment
  are not shared shop records. The [table map](table-coverage.md) says which
  path owns a table; classification is not proof that every case works.

## Small glossary

| Term | Plain meaning |
| --- | --- |
| **Room / Firestore** | The phone's working database / the shared cloud store that carries changes. |
| **Outbox / inbox** | Saved outgoing work / downloaded changes waiting to be applied. |
| **Dataset ID** (`datasetId`) | The ID of the set of shop records being synced. |
| **Epoch** (`epoch`) | The ID of the active sync generation for those records, not a counter that changes on every edit. |
| **Marker / enrollment** | The shop's switch for v2 / this installation's recorded binding to the verified shop and account. |
| **Operation ID / edit stamp** | The label reused on retries / the ordering label recorded when the edit was made. |
| **Last-writer-wins (LWW)** | For supported editable fields, keep the value with the later recorded edit stamp. It's deterministic, not proof that an offline device's clock was right. |
| **Head / commit / checkpoint** | The currently accepted record / a numbered batch of changes / the last batch this phone finished applying. |
| **Tombstone** | A deletion marker that keeps references and history intact. It isn't the same as archiving. |
| **Allocation / checkout fence** | Units set aside for the designated offline installation / the safety version checked before an online sale is finalized. |

Think of the dataset as the shop's sync notebook and the epoch as the ID on
the current volume. If you change a supported product description, the server
can accept it as a new numbered commit in the same volume: the commit revision
advances, but the dataset ID and epoch stay the same. If a new generation is
deliberately activated for the dataset, it gets a different epoch. An edit
already bound to the old epoch cannot be applied as-is to the new generation.
See the [wire contract](live-protocol.md) for the actual fields.

## 6. Conflicts and awkward cases

| When this happens | What BikePart does |
| --- | --- |
| Two people edit the same price | Later edit stamp wins; no Admin prompt. |
| They edit different fields of the same product | Both survive; LWW is per field. |
| A device clock is far in the future | Rejected as skew, work retained; it never wins forever. |
| An old offline edit arrives after a delete | The tombstone wins; stale drafts cannot resurrect it. |
| Stock, sales, allocations, receipts | Never LWW. Only the transactional stock engine, with holds and immutable receipts. |
| Two phones check out the same cart | Only the origin phone may complete it; the server re-checks cart version and origin. |
| A supported catalog document is deleted from the live generation's `publicRecords` | The console bridge records a deletion marker using the event's time. This does not apply to sales or stock records. |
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

`bikepart-shop` completed that order on 2026-12-11, in place and non-destructively; the record is [deployment-record-2026-12-11.md](deployment-record-2026-12-11.md). For a new shop, run the read-only `--dry-run`, `--seed-plan` and `--activation` modes of `tools/firestore/live-sync-migrate.mjs`; all three are GET-only, and only the `--activation` plan can emit the single `sync/live` marker write. Rollback is described in [live-rollout.md](live-rollout.md).

## 9. Using it day to day

Sync runs in the background. Open **More → Sync status**, if available to
your account, to see what this phone is waiting on. This screen is not a
“sync now” button and does not show a last-successful-sync time for all data.

| What you see | What to do |
| --- | --- |
| Stock changes or offline sales **waiting to sync** | Leave the original change or receipt in place. Reconnect using the normal shop account and give the phone time to send it. Don't ring up the same sale again just because the other phone can't see it yet. |
| A stock change **needs review** | Read the reason and compare the two stock counts. Ask the shop admin if you can't resolve it. Don't enter a second correction just to clear a warning. |
| **Saved here, not sent** (Product edits) | The edit is stored on this phone but has not been sent. If Product edit uploads are **Not set up**, ask the admin to check the account, membership and phone setup. Setup and a held edit are separate readings. |
| **Queued to send** or **Awaiting server result** | Give sync time after reconnecting. Do not repeat a saved edit just because it has not reached another phone. |
| **Rejected by server** | Ask an admin to compare the saved change with the shared shop before editing again. The rejected count does not include unrelated held or queued edits. |
| **Live sync: Not confirmed** | This phone has not confirmed the live-sync marker; this doesn't prove the shop is offline or that earlier edits failed. |
| **Photo access needed** or a photo account mismatch | Check photo access under **More → Google account** with the admin. Keep the photo folder private. This status is separate from shop backups and from the stock queue. |

Even when the visible counters are zero, confirm an important edit or receipt
on the other authorized phone before relying on it there. A draft cart isn't
a reservation, and shared offline checkout still needs allocated stock on the
designated phone. For a device replacement, follow the
[backup and restore guide](../restore-preview.md), not the live sync counters.

### Fresh or reset phone

A new phone (or one whose app data was cleared) shows **Set up this phone**
after sign-in: it loads the existing shop, never a second one. Setup restores
catalog, stock and permitted receipts — **not** unfinished carts — and ends
with “Shop ready. Unfinished carts were not restored.” A phone holding a
different copy with unsynced local work shows **This phone has unsynced
changes** and nothing is replaced silently. See
[fresh-phone setup](fresh-phone-setup.md).

## What to improve before widening the rollout

1. **Prove that the first edit works after activation.** The
   [seed planner](../../tools/firestore/live-sync-migrate.mjs#L1358) creates
   accepted heads. If an accepted live head has no corresponding editable
   console record, [the cloud handler](../../functions/src/process-request.mjs#L59-L64)
   treats the missing record as a possible delete and waits for evidence.
   Rehearse the exact seed-to-first-edit path in an isolated shop and verify
   the saved edit appears on a second Room database. If it stalls, distinguish
   a never-created projection from a real delete; don't bypass the deletion
   guard or invent a timestamp. The activation record verified enrollment,
   not this write.
2. **Prove backups still restore when stock edits are pending.** The
   [stock projection](../../app/src/main/java/com/nadim/bikepart/shop/Shop.kt#L1587-L1626)
   can display pending moves on top of a confirmed quantity, while
   [restore validation](../../app/src/main/java/com/nadim/bikepart/shop/RestoreValidation.kt#L293-L310)
   rebuilds the balance from saved history. Test a queued arrival or sale,
   an incoming balance, and a backup/restore before the queue drains. Reconcile
   any mismatch before calling the backup usable. This is a source-review
   risk, not a failure reproduced for this guide. See
   [issue #102](https://github.com/nadimakhtar97/bikepart/issues/102).
3. **Explain why work is stuck.** [Sync status](../../app/src/main/java/com/nadim/bikepart/ui/settings/SyncStatusRoute.kt)
   already shows enrollment and held work. Add a clear last successful sync
   time for the live stream and separate "waiting on another record," "edit
   rejected," and "Drive access needed" states. The
   [private listener](../../app/src/main/java/com/nadim/bikepart/sync/LiveShopSync.kt#L55-L90)
   waits or stops if required photo data can't be retrieved. Test whether
   later private cost changes catch up after access is restored; don't skip a
   commit just to advance the checkpoint.
4. **Test two real phones before advertising draft sharing or a broader rollout.**
   Start with synthetic data: edit offline, reconnect, retry a sale after a
   lost response, temporarily revoke access, and check one receipt and one
   deduction. For draft sharing, separately verify allowed readers, ownership,
   origin-only checkout, and that a stale draft can't reopen a sold cart.
   Run the [isolated emulator suites](../../tools/firestore/README.md) first;
   unit checks alone don't establish convergence across two devices.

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
| Branch | `refactor/legacy-sync-removal` |
| Deployed backend | rules, indexes and five functions recorded in [deployment-record-2026-12-11.md](deployment-record-2026-12-11.md) |
| v2 marker | `shops/bikepart-shop/sync/live` -> active since 2026-12-11 |
| Effect | v2 is the only catalog/price protocol; pre-v2 writers are blocked |
| Outstanding | multi-device convergence, Drive restore of v2 evidence, status-UI replacement, remaining family coverage |

The live functions, rules and index are the artifact recorded in the 2026-12-11 deployment record; the later working-tree changes on this legacy-removal branch are not deployed.

The full blocker list and its evidence live in
[deployment-record-2026-12-10.md](deployment-record-2026-12-10.md) and
[implementation-status.md](implementation-status.md).

For the exact contract and operator procedures, see the
[protocol](live-protocol.md), [rollout guide](live-rollout.md), and
[backend checks](../../functions/README.md). Never use a live shop to try the
examples in this guide.
