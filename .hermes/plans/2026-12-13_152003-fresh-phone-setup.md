# #156 — Set up a fresh phone on the existing BikePart shop

Plan for issue <https://github.com/nadimakhtar97/bikepart/issues/156> ("Set up a fresh
phone on the existing BikePart shop"). Written so an implementer with zero codebase
context can execute it top to bottom without guessing. Where a decision is genuinely
open, the task says **STOP** instead of inventing behaviour.

---

## Goal (one sentence)

After sign-in with an approved account, a fresh install (or a phone whose local shop
holds only the auto-created seed) must load the one configured shop's verified
`sync/live` dataset into separate staging, activate it atomically, and only then open
the shop for use — never minting a second local dataset, never showing a shop picker,
and never discarding a different dataset that holds local work.

## Current context / assumptions (verified in source on `develop` @ 9a9edd2)

- **Single configured shop already exists.** `app/src/main/java/com/nadim/bikepart/sync/SharedShop.kt:15-23`
  hard-codes `SHOP_ID = "bikepart-shop"`; `SharedShop.shop()` returns
  `shops/bikepart-shop`. There is no shop chooser anywhere. Do **not** add one.
- **Root cause of the bug.** `app/src/main/java/com/nadim/bikepart/shop/Shop.kt:144-154`
  (`initialize()`): on a fresh Room DB it inserts 4 seed categories
  (`R.string.brake_pads`, `nuts`, `bolts`, `sealed_oil_bottles`), seeds attributes, and
  writes `StateRow(datasetId = UUID.randomUUID().toString())` (`Shop.kt:151`). Every
  install therefore mints a **different random** `shop_state.datasetId`. The server
  marker `shops/{shopId}/sync/live` carries the one true `datasetId`; every gate
  requires equality, so a fresh phone can never sync:
  - `ActiveShopProtocol.currentSession(datasetId, …)` returns null unless
    `readLiveCheckoutFence(marker.data, datasetId)` matches
    (`sync/ActiveShopProtocol.kt:24`, `sync/LiveCheckoutFence.kt:37`).
  - `LiveShopSync.listen(...)` (`sync/LiveShopSync.kt:36-39`) and
    `LiveProductOutboxDrain.enrollActiveSession` (`sync/LiveProductOutboxDrain.kt:29-35`)
    both require it.
  - Firestore rules require `body.datasetId == liveMarker().datasetId` for live writes
    (`firestore.rules:711`) and `matchingLiveDataset` for prices/stock (`firestore.rules:110`).
  - Enrollment (`live_sync_enrollments`, keyed `(datasetId, actorUid)`) is created only
    *after* dataset match (`LiveSyncWrites.kt:247-253`, `LiveProductOutbox.kt:125-150`),
    so a mismatched phone stays unenrolled forever while the UI still says "Admin" and
    "live sync active". That is the misleading state in the issue.
- **The app open path is unconditional.** `ShopRepository.currentShop()`
  (`ShopRepository.kt:91-113`) opens Room immediately; `ShopApp` gates only on
  `onboardingGate(access, ownRole)` (`ui/ShopApp.kt:184`, `ui/account/OnboardingGate.kt:8-16`):
  `Authorized` whenever `access.membership != null`. Nothing checks "is this phone
  actually set up on the verified dataset?" — hence staff can write locally into a shop
  that will never sync.
- **Room schema is 26** (`SHOP_SCHEMA_VERSION = 26`, `shop/ShopDatabase.kt:484`).
  `shop_state(id=1, datasetId, revision, appearance, normalizerVersion, labelMedia,
  labelCopies)` at `ShopDatabase.kt:35`. Migrations are explicit vals in `Shop.kt`
  (see the `addMigrations(...)` list at `Shop.kt:1906-1908`); the exported schema JSON
  lives in `app/schemas/com.nadim.bikepart.shop.ShopDatabase/26.json` and is generated
  by Room KSP — **never hand-author it** (`app/schemas/README.md:57`).
- **Staged, journaled activation already exists and must be reused.**
  `ShopStorage.activate(...)` (`shop/RestoreActivation.kt:70-128`) writes a new
  generation root (`shop-activations/<sha256(dbName)>/<generation>/shop.db` + `blobs/`)
  and flips one `AtomicFile` journal (`active.json`) atomically; before the flip the old
  shop is untouched, after it the new shop is complete. `Shop.open(context, name)`
  (`Shop.kt:1893-1903`) resolves the active generation through `ShopStorage.active`.
  `Shop.activateRestore(staged, confirmed)` (`Shop.kt:81-88`) is the public entry and
  already pauses remote submissions. **Setup must reuse this machinery, not invent a
  parallel switch.** Caveat: today's `ShopStorage.activate` first captures a safety
  copy of the *current* shop and re-validates it (`RestoreActivation.kt:73-80`) — correct
  for restore, wrong/deadweight for a fresh phone. Task 7 generalises it.
- **Validated staging already exists.** `RestoreValidation.prepare(context, archive,
  parent)` (`shop/RestoreValidation.kt:51`) imports a portable ZIP into a disposable
  DB, runs trusted migrations + full business validation (stock walk, receipts, FKs,
  balances), and returns a `ValidatedRestore` with `snapshot`/`history`. `Shop` exposes
  `validateLocalRestore(file)` (`Shop.kt:95-96`) and `staged(...)` (`Shop.kt:1911-1912`).
  **Setup reuses this validation path:** the download produces a portable-format
  capture, `RestoreValidation.prepare` validates it in isolation, activation flips the
  journal. Missing/unverified records therefore fail validation instead of being read
  as zero stock (issue requirement).
- **What the server can supply a signed-in member today** (rules in `firestore.rules`):
  `sync/live` get for active members (`:662-664`); `publicHeads`/`publicCommits` read
  for active members (`:747-748`); `privateHeads`/`privateCommits`/`privateRecords`
  Admin-only (`:749-751`); `stockBalances` read for active members (`:569`);
  `stockOperations` get for Admin or the actor, **list Admin-only** (`:626-629`);
  `sales` read with `readSales` (or own-actor with `checkout`) (`:645-647`); cart
  streams denied (`:756`). `LiveShopSync` already replays `publicCommits` in revision
  order with checkpointing (`sync/LiveShopSync.kt:48-98`), and `StockSync` already
  listens to `stockBalances`/`sales`/`stockOperations` (`sync/StockSync.kt:284-397`).
  **Gap:** there is no "download everything for a fresh phone" reader. Setup must build
  one (Task 8) and **STOP** on anything it cannot read — see Risks.
- **"Has local work" is decidable from Room alone.** Held local work = any row in
  `stock_sync_outbox`, `live_sync_outbox` with state `awaiting-enrollment`/`pending`,
  `offline_sale_queue`, or a product/cart/sale beyond the auto-seed. Existing helpers:
  `Shop.stockSyncOutbox()` / `observeStockSyncOutbox()` (`Shop.kt:1354-1356`),
  `Shop.liveSyncOutbox` filtering (`Shop.kt:300-304`), `observeHeldLiveProductIntents()`
  (`Shop.kt:289-292`), DAO queries at `ShopDatabase.kt:133,196-198`. The fresh-install
  seed (revision 0, only the 4 seed categories + seed attributes, no products) must be
  detected as **empty**, not as "different dataset with work".
- **Approved-account / offline access.** `ShopAccess` (`sync/ShopAccess.kt:23-30`) has
  `Status { Checking, Verified, Offline, Missing, Failed }`; `ShopAccessObserver`
  (`:49-136`) caches membership to SharedPreferences so an already-set-up phone keeps
  working offline. Setup must require `Status.Verified` (server-confirmed) — an
  `Offline` cached grant must never trigger a download or an activation.
- **UI conventions.** Material 3 only (`docs/ui-guidelines.md`); gate screens live in
  `ui/account/` (`GoogleAccountRoute.kt`, `PendingApprovalRoute.kt`,
  `OnboardingRoute.kt`); shared components `ShopRouteAppBar`, `ShopRouteColumn`,
  `ShopSecondaryButton` (`ui/components/`); all user text via `R.string.*` in
  `app/src/main/res/values/strings.xml`; business rules stay out of composables.
- **Tests.** JVM unit tests in `app/src/test/` (e.g. `ui/account/OnboardingGateTest.kt`,
  `sync/ActiveShopProtocolTest.kt`); instrumentation/real-Room tests in
  `app/src/androidTest/` (e.g. `HiltShopTest.kt` provides `TestShopSession` with
  `setTestAccess(...)`, `RestoreValidationTest.kt`, `RestoreWorkflowTest.kt`,
  `LiveShopSyncEmulatorTest.kt` which reads `liveAuthPort`/`liveFirestorePort`
  instrumentation arguments). Emulator tests need both ports or they skip — a skip is
  **not** a pass (`tools/firestore/README.md`, `LIVE-SYNC` guide §7).
- **Non-goals (from the issue, do not implement):** multi-shop/chooser, merging two
  datasets, replaying local edits onto the existing shop, relabelling a dataset ID,
  any production Firebase change, destructive reset in the release app, automatic
  offline-checkout allocation, Drive backup-writer designation. This plan authorises
  no reset, deploy, or production data change.

## Architecture / proposed approach (2–3 sentences)

Insert a **setup gate** between `ShopAccess.Verified` and the authorized app: on every
start (and on sign-in / account change), classify the phone as `Ready` (local dataset
== marker dataset), `NeedsSetup` (no local shop data beyond the auto-seed), or
`BlockedDifferentDataset` (different dataset **with** local work). `NeedsSetup` runs a
server-verified download (marker + membership transaction, then `publicCommits` replay
+ `stockBalances` + permitted `sales`/`stockOperations` into a **staged** portable
capture), validates it with the existing `RestoreValidation`, activates it through the
existing `ShopStorage` journal flip, and only then lets enrollment/listeners start.
`BlockedDifferentDataset` and every failure state stay on a dedicated setup screen with
retry / sign-out; checkout and stock/product writes are unreachable because
`AuthorizedShopApp` is never composed until setup reports `Ready`.

---

## Step-by-step tasks

Branch first (per `AGENTS.md`): `git checkout develop && git pull && git checkout -b
feature/fresh-phone-setup`. Every task ends with its verification command; do not skip
the failing-test step. Commit after each task (`feat(setup): …` / `test(setup): …`).
No device/emulator verification is claimed from JVM tests alone — emulator tasks say so.

### Task 1 — Pure setup classifier + failing tests (no Android, no Firestore)

Goal: one pure function decides the phone's fate from three inputs. Everything later
hangs off it.

1. Create `app/src/main/java/com/nadim/bikepart/sync/PhoneSetup.kt`:

```kotlin
package com.nadim.bikepart.sync

/** Verified server identity for the one configured shop. */
internal data class VerifiedShop(val datasetId: String, val epoch: String)

/** What this installation must do before the shop may open. */
internal sealed interface PhoneSetup {
    /** Local dataset already equals the verified dataset. Open normally (offline OK). */
    data object Ready : PhoneSetup
    /** No local shop data beyond the auto-seed. Download the verified shop, then open. */
    data object NeedsSetup : PhoneSetup
    /** Different dataset WITH local work. Never replace, relabel, replay, or discard. */
    data object BlockedDifferentDataset : PhoneSetup
}

/**
 * [localDatasetId] is `shop_state.datasetId` (`ShopDao.datasetId()`), or null when no
 * shop_state row exists. [verified] is the server-confirmed `sync/live` marker read
 * for the signed-in account, or null when unverifiable (offline / denied / absent).
 * [hasLocalWork] must be true when the local shop contains anything beyond the
 * fresh-install auto-seed (see Task 2 for how it is computed).
 */
internal fun classifyPhoneSetup(
    localDatasetId: String?,
    hasLocalWork: Boolean,
    verified: VerifiedShop?,
): PhoneSetup {
    if (verified == null) {
        // Cannot prove the configured shop: never activate, never guess.
        // A matching already-set-up phone is handled by the caller via ReadyOffline
        // (Task 5) — this pure function only classifies the verified paths.
        return if (localDatasetId != null && !hasLocalWork) PhoneSetup.NeedsSetup
               else PhoneSetup.BlockedDifferentDataset
    }
    return when {
        localDatasetId == verified.datasetId -> PhoneSetup.Ready
        localDatasetId == null || !hasLocalWork -> PhoneSetup.NeedsSetup
        else -> PhoneSetup.BlockedDifferentDataset
    }
}
```

Wait — the `verified == null` branch above is wrong for the already-set-up offline
phone (issue: "An already-set-up phone retains today's offline behavior"). Fix it
properly in the file you write: when `verified == null` and the local shop **has** any
prior enrollment/checkpoint for its own dataset, the caller (Task 5) treats it as
`Ready` offline. To keep the pure function honest, add the parameter instead of
smuggling behaviour:

```kotlin
/** True when this phone previously completed setup (enrollment or applied checkpoint
 *  exists for [localDatasetId]). Computed in Task 2 from Room. */
internal fun classifyPhoneSetup(
    localDatasetId: String?,
    hasLocalWork: Boolean,
    previouslySetUp: Boolean,
    verified: VerifiedShop?,
): PhoneSetup = when {
    verified != null && localDatasetId == verified.datasetId -> PhoneSetup.Ready
    verified == null && previouslySetUp -> PhoneSetup.Ready // offline resume, no download
    localDatasetId == null || !hasLocalWork -> PhoneSetup.NeedsSetup
    else -> PhoneSetup.BlockedDifferentDataset
}
```

`Ready` when offline + previously set up; `NeedsSetup` when empty regardless of
connectivity (the UI then says setup needs a connection — Task 6); mismatched + work
is always blocked. Write exactly this version.

2. Create `app/src/test/java/com/nadim/bikepart/sync/PhoneSetupTest.kt` — **before**
   trusting the implementation, run it against a stub that returns `Ready` always and
   watch it fail, then implement:

```kotlin
package com.nadim.bikepart.sync

import org.junit.Assert.assertEquals
import org.junit.Test

class PhoneSetupTest {
    private val verified = VerifiedShop("dataset-A", "epoch-1")

    @Test fun matchingDatasetIsReady() =
        assertEquals(PhoneSetup.Ready, classifyPhoneSetup("dataset-A", true, true, verified))

    @Test fun matchingDatasetIsReadyEvenWithoutLocalWorkFlag() =
        assertEquals(PhoneSetup.Ready, classifyPhoneSetup("dataset-A", false, false, verified))

    @Test fun freshInstallSeedNeedsSetup() =
        assertEquals(PhoneSetup.NeedsSetup, classifyPhoneSetup("dataset-B", false, false, verified))

    @Test fun noLocalShopNeedsSetup() =
        assertEquals(PhoneSetup.NeedsSetup, classifyPhoneSetup(null, false, false, verified))

    @Test fun differentDatasetWithWorkIsBlocked() =
        assertEquals(PhoneSetup.BlockedDifferentDataset, classifyPhoneSetup("dataset-B", true, false, verified))

    @Test fun offlinePreviouslySetUpPhoneIsReady() =
        assertEquals(PhoneSetup.Ready, classifyPhoneSetup("dataset-A", true, true, null))

    @Test fun offlineNeverSetUpPhoneNeedsSetupNotReady() =
        assertEquals(PhoneSetup.NeedsSetup, classifyPhoneSetup("dataset-B", false, false, null))

    @Test fun offlineMismatchedPhoneWithWorkIsBlocked() =
        assertEquals(PhoneSetup.BlockedDifferentDataset, classifyPhoneSetup("dataset-B", true, false, null))
}
```

3. Verify RED then GREEN:

```sh
./gradlew :app:testDebugUnitTest --tests '*PhoneSetupTest'
# RED (stub): 8 tests, failures on every NeedsSetup/Blocked case.
# GREEN (real impl): BUILD SUCCESSFUL, PhoneSetupTest tests=8 failures=0.
git add app/src/main/java/com/nadim/bikepart/sync/PhoneSetup.kt app/src/test/java/com/nadim/bikepart/sync/PhoneSetupTest.kt
git commit -m "feat(setup): pure phone-setup classifier with RED/GREEN tests"
```

### Task 2 — Compute `hasLocalWork` / `previouslySetUp` from Room (instrumentation test)

Goal: honest inputs for the classifier. "Empty" must mean *exactly* the auto-seed, so
an accidental classification drops nothing.

1. Add to `app/src/main/java/com/nadim/bikepart/shop/Shop.kt` (next to
   `datasetId()` at `:1355` and `stockSyncOutbox()` at `:1356`):

```kotlin
/**
 * True only for the untouched fresh-install seed written by `initialize()`:
 * revision 0, no products/carts/sales/stock history/barcode history, and no
 * queued work of any kind. Anything else is real local work that setup must
 * never replace silently.
 */
internal suspend fun isUnsetLocalSeed(): Boolean = activeTransaction {
    val state = dao.state() ?: return@activeTransaction true
    val queued = dao.stockSyncOutbox().isNotEmpty() ||
        dao.liveSyncOutbox().any { it.state in setOf("pending", "awaiting-result", "awaiting-enrollment") }
    val snapshot = snapshot()
    state.revision == 0L && !queued &&
        snapshot.products.isEmpty() && snapshot.carts.isEmpty() &&
        snapshot.sales.isEmpty() &&
        dao.openings().isEmpty() && dao.arrivals().isEmpty() &&
        dao.corrections().isEmpty() && dao.barcodeAssignments().isEmpty() &&
        dao.offlineAllocations().isEmpty()
}
```

Check the exact DAO getter names against `ShopDatabase.kt` (`openings`, `arrivals`,
`corrections`, `barcodeAssignments`, `offlineAllocations` queries) and `ShopSnapshot`
fields (`sales`, `carts`, `products`) before compiling — use what exists, do not invent
queries. If a getter does not exist, add the minimal `@Query` to `ShopDao` in
`ShopDatabase.kt` and say so in the commit body.

2. `previouslySetUp` = an enrollment row **or** an applied live checkpoint exists for
   the local dataset. Reuse `hasLiveSyncEnrollment(datasetId)` (`ShopDatabase.kt:122-123`)
   and the checkpoint DAO used by `Shop.liveSyncAppliedRevision` (`Shop.kt:190-193`):

```kotlin
internal suspend fun wasPreviouslySetUp(): Boolean = activeTransaction {
    val dataset = dao.datasetId() ?: return@activeTransaction false
    dao.hasLiveSyncEnrollment(dataset) || dao.liveSyncCheckpoints().isNotEmpty()
}
```

(Adjust to the real DAO names; `liveSyncCheckpoints()` may need to be added as a
`SELECT * FROM live_sync_checkpoints WHERE datasetId = :datasetId`-style query — the
checkpoint table is keyed `(epoch, audience)` per `live-protocol.md` §6, so filter by
the dataset's epoch via `liveSyncEnrollment` if needed. Keep it read-only.)

3. Write `app/src/androidTest/java/com/nadim/bikepart/PhoneSetupClassificationTest.kt`
   (real Room, following `RestoreValidationTest.kt` / `HiltShopTest.kt` patterns —
   `Shop.open` on a temp DB name, not the production `shop.db`):

   - fresh open → `isUnsetLocalSeed() == true`, `wasPreviouslySetUp() == false`;
   - after creating one product → `isUnsetLocalSeed() == false`;
   - after only a stock correction → `false`;
   - after inserting a `live_sync_enrollments` row for the dataset →
     `wasPreviouslySetUp() == true`;
   - classification glue: fresh seed + verified marker for a *different* dataset →
     `PhoneSetup.NeedsSetup`; product created + different marker →
     `BlockedDifferentDataset`; matching marker → `Ready`.

4. Verify:

```sh
./gradlew :app:testDebugUnitTest
adb devices   # must list the test device/emulator; if none, STOP and report BLOCKED
./gradlew :app:connectedDebugAndroidTest \
  "-Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.PhoneSetupClassificationTest"
# Expected: PhoneSetupClassificationTest — all cases pass, 0 failures, 0 skipped.
git add -A && git commit -m "feat(setup): detect untouched seed and prior setup from Room"
```

### Task 3 — Stop minting-as-truth: label the auto-seed, keep the migration-safe path

Goal: a fresh phone's random dataset ID must be visibly *unverified* inside the app so
no later code treats it as the shop identity. Do **not** change existing installs'
`shop_state` rows; do **not** delete the seed categories (existing tests/backups depend
on them).

1. Add a device-local marker table? **No** — YAGNI. The seed is already identifiable
   exactly (`isUnsetLocalSeed()` + no enrollment + revision 0). Instead, record the
   distinction where it is consumed: `Shop.initialize()` stays as-is, and Task 5's gate
   is the only place allowed to call a shop "ready". Add a KDoc guard at `Shop.kt:144`:

```kotlin
// NOTE (#156): the dataset minted here is an UNVERIFIED local placeholder.
// It is never the configured shop's identity until phone setup (PhoneSetup)
// has verified and activated the server dataset. Do not sync, enroll, or
// present this shop as ready while `isUnsetLocalSeed()` is true.
```

2. Regression test in `PhoneSetupClassificationTest`: open fresh, assert
   `snapshot().datasetId` is a UUID, `isUnsetLocalSeed()` true, and
   `Shop.liveProductEnrollment(uid)` is null and `hasLiveProductEnrollment()` false —
   proving nothing enrolled the placeholder.

3. Verify + commit:

```sh
./gradlew :app:testDebugUnitTest --tests '*PhoneSetupTest' \
  && ./gradlew :app:connectedDebugAndroidTest \
  "-Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.PhoneSetupClassificationTest"
git commit -am "docs(setup): mark auto-minted dataset as unverified placeholder"
```

### Task 4 — Server resolution: verified shop reader (marker + membership, one transaction)

Goal: `VerifiedShop` from the server, fetched exactly like `ActiveShopProtocol.verify`
already does: `Source.SERVER`, `liveServerConfirmed()`, marker + membership in one
read-only transaction. Never from cache, never while signed out.

1. Create `app/src/main/java/com/nadim/bikepart/sync/VerifiedShopReader.kt`:

```kotlin
package com.nadim.bikepart.sync

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source

/**
 * Resolves the one configured shop's active dataset for [member].
 * Server-confirmed only: cache/pending-writes reads return null so setup can
 * never activate on unverified data. Null also covers revoked access.
 */
internal class VerifiedShopReader(
    private val remoteShop: DocumentReference,
    private val auth: FirebaseAuth,
) {
    suspend fun verifiedShop(member: ShopMembership, sessionCurrent: () -> Boolean): VerifiedShop? {
        fun current() = sessionCurrent() && auth.currentUser?.uid == member.uid
        if (!current()) return null
        val live = remoteShop.collection("sync").document("live")
        val memberRef = remoteShop.collection("members").document(member.uid)
        val verified = try {
            remoteShop.firestore.runTransaction { tx ->
                val marker = tx.get(live)
                val membership = tx.get(memberRef)
                if (!marker.liveServerConfirmed() || !membership.liveServerConfirmed()) return@runTransaction null
                val fence = runCatching { readLiveCheckoutFence(marker.data, null) }.getOrNull()
                // readLiveCheckoutFence requires a datasetId; read datasetId first:
                val datasetId = marker.getString("datasetId") ?: return@runTransaction null
                val checked = runCatching { readLiveCheckoutFence(marker.data, datasetId) }.getOrNull()
                    ?: return@runTransaction null
                if (!ActiveShopProtocol(remoteShop, auth).membershipMatches(membership, LiveSyncSession(datasetId, checked.epoch, member))) {
                    return@runTransaction null
                }
                VerifiedShop(datasetId, checked.epoch)
            }.awaitResult()
        } catch (e: FirebaseFirestoreException) {
            when (e.code) {
                FirebaseFirestoreException.Code.PERMISSION_DENIED,
                FirebaseFirestoreException.Code.UNAUTHENTICATED,
                FirebaseFirestoreException.Code.NOT_FOUND -> null
                else -> throw e // caller maps retryable vs fatal; never swallow silently
            }
        }
        return verified.takeIf { current() }
    }
}
```

Notes for the implementer: `LiveSyncSession` is the existing
`(datasetId, epoch, member)` type used across `sync/` — reuse it, do not redefine.
`membershipMatches` already checks `liveServerConfirmed`, uid, active, role,
permissions (`ActiveShopProtocol.kt:86-93`). If `readLiveCheckoutFence(marker, null)`
above bothers you, delete that line — only the dataset-scoped call is used; keep the
dataset read from the **transaction's** marker snapshot, never a second SDK read.

2. JVM-testable seam: extract the pure decision as
   `internal fun verifiedShopFrom(marker: Map<String, Any>?, memberDoc: Map<String, Any>?, member: ShopMembership): VerifiedShop?`
   in the same file (marker validation via `readLiveCheckoutFence` + the membership
   field checks mirrored from `membershipMatches`), and unit-test it in
   `app/src/test/java/com/nadim/bikepart/sync/VerifiedShopReaderTest.kt`:
   valid marker+member → `VerifiedShop`; `state != active` → null; wrong schema →
   null; inactive member → null; role mismatch → null; permission mismatch → null;
   missing datasetId → null. Follow `LiveCheckoutFenceTest.kt` /
   `ActiveShopProtocolTest.kt` fixture style.

3. Verify RED→GREEN, then commit:

```sh
./gradlew :app:testDebugUnitTest --tests '*VerifiedShopReaderTest'
# Expected after impl: tests pass, 0 failures.
git add app/src/main/java/com/nadim/bikepart/sync/VerifiedShopReader.kt \
        app/src/test/java/com/nadim/bikepart/sync/VerifiedShopReaderTest.kt
git commit -m "feat(setup): server-verified shop resolution in one transaction"
```

### Task 5 — Setup gate in the view-model/coordinator layer (no UI yet)

Goal: `Authorized` apps cannot compose until `PhoneSetup.Ready`. Put the gate next to
the existing onboarding gate so there is one place that decides what the user sees.

1. Extend `app/src/main/java/com/nadim/bikepart/ui/account/OnboardingGate.kt` — add a
   setup dimension without breaking the existing enum's tests:

```kotlin
internal enum class OnboardingGate { SignIn, Checking, Onboarding, PendingApproval, Authorized }

/** Shown inside Authorized instead of the shop until the phone is set up. */
internal enum class SetupGate { Ready, NeedsSetup, BlockedDifferentDataset, SetupFailed }

internal fun setupGate(setup: PhoneSetup, failure: SetupFailure?): SetupGate = when (setup) {
    PhoneSetup.Ready -> SetupGate.Ready
    PhoneSetup.NeedsSetup -> if (failure == null) SetupGate.NeedsSetup else SetupGate.SetupFailed
    PhoneSetup.BlockedDifferentDataset -> SetupGate.BlockedDifferentDataset
}
```

(Give `SetupFailure` the cases from Task 6: `NoShopAccess`, `NotReady`, `Offline`,
`LoadFailed`, `SessionChanged`.)

2. In `ShopViewModel` (`app/src/main/java/com/nadim/bikepart/ShopViewModel.kt`):
   - add `internal val phoneSetup = MutableStateFlow<PhoneSetup?>(null)` and
     `internal val setupFailure = MutableStateFlow<SetupFailure?>(null)`;
   - add `internal fun retryPhoneSetup()` that re-runs resolution (Task 4) +
     classification (Task 1/2) for the current verified membership;
   - recompute on: sign-in/account change (`updateAccess`, `:351`), access becoming
     `Verified`, and after a successful setup activation (Task 7) — never on a timer;
   - **hard rule:** while `phoneSetup != PhoneSetup.Ready`, do not start
     `ShopSyncCoordinator.observe(...)` listeners and do not call
     `OutboxSyncCoordinator.drain` enrollment paths. Today they start from
     `ShopSyncCoordinator.observe` (`ShopSyncCoordinator.kt:78-120`) on
     `readyShop` + verified access alone; gate the `liveReceiver`/`stockReceiver`
     launches and the outbox drain launch on `phoneSetup == Ready`. An already-set-up
     phone resolving `Ready` offline must be unaffected (classifier guarantees this).
   - checkout/stock/product writes are already unreachable when `AuthorizedShopApp`
     is not composed (Task 6), but defence-in-depth: `ShopRepository.checkout`
     (`ShopRepository.kt:142-164`) and catalog writes must not be called before Ready —
     the UI gate is the enforcement; do not add a second flag in `Shop`.

3. Update `app/src/test/java/com/nadim/bikepart/ui/account/OnboardingGateTest.kt`:
   add `setupGate(Ready, null) == Ready`, `setupGate(NeedsSetup, null) == NeedsSetup`,
   `setupGate(NeedsSetup, LoadFailed) == SetupFailed`,
   `setupGate(BlockedDifferentDataset, null) == BlockedDifferentDataset`, and confirm
   the existing 8 asserts still pass unchanged.

4. Verify:

```sh
./gradlew :app:testDebugUnitTest --tests '*OnboardingGateTest' --tests '*PhoneSetupTest'
# Expected: all pass. Existing onboarding behaviour regression-free.
git add -A && git commit -m "feat(setup): gate authorized app on verified phone setup"
```

### Task 6 — Setup screen UI (Material 3, strings, states from the issue verbatim)

Goal: the exact user-facing states the issue names. No shop picker, no "Create new
shop", no "Switch shop" — ever.

1. Create `app/src/main/java/com/nadim/bikepart/ui/account/PhoneSetupRoute.kt`,
   modelled on `PendingApprovalRoute.kt` (`Scaffold` + `ShopRouteAppBar(title =
   google_account, showBack=false)` + `ShopRouteColumn` + `ShopSecondaryButton`s):

```kotlin
@Composable
internal fun PhoneSetupRoute(model: ShopViewModel) {
    val setup by model.phoneSetup.collectAsStateWithLifecycle()
    val failure by model.setupFailure.collectAsStateWithLifecycle()
    // when (setupGate(setup ?: NeedsSetup, failure)) { ... }
}
```

States (title / body / actions — use these strings, add to `strings.xml`):
   - **NeedsSetup:** title `Set up this phone`; body explaining it loads the existing
     shop; primary button `Set up this phone` (disabled while running, shows progress);
     secondary `Sign out` (account correction — sign-out the way
     `PendingApprovalRoute.kt:67-86` does: `auth.signOut()` +
     `CredentialManager.clearCredentialState`). Offline: same screen, body adds
     "Setup needs a connection", button enabled (retry) but attempt fails fast to
     `SetupFailed(Offline)` copy.
   - **BlockedDifferentDataset:** title `This phone has unsynced changes`; body
     explaining checkout/stock/product writes are blocked and nothing will be replaced;
     actions: `Retry` (re-classify), `Sign out`. **No** destructive/replace/reconcile
     button (separate owner-approved action, out of scope).
   - **SetupFailed:** title per failure — `No shop access` / `Shop setup isn't ready` /
     `Couldn't load shop data`; body with the safe reason; primary `Retry setup`;
     secondary `Sign out`.
   - All states: `LiveRegionMode.Polite` on the title like `PendingApprovalRoute:49`.

2. Wire into `ShopApp` (`ui/ShopApp.kt:183-199`): inside `OnboardingGate.Authorized`,
   compose `PhoneSetupRoute` instead of `AuthorizedShopApp` unless
   `setupGate(...) == SetupGate.Ready`:

```kotlin
OnboardingGate.Authorized -> {
    val authorized = membership!!
    CompositionLocalProvider(LocalShopMembership provides authorized) {
        if (setupGate(model.phoneSetup..., model.setupFailure...) == SetupGate.Ready) {
            AuthorizedShopApp(...)
        } else {
            BikepartTheme { PhoneSetupRoute(model) }
        }
    }
}
```

(Use the collected flows; do not read view-model privates from the composable.)

3. Strings in `app/src/main/res/values/strings.xml` (exact names; the issue's wording):

```xml
<string name="phone_setup_title">Set up this phone</string>
<string name="phone_setup_body">This phone isn\'t set up yet. Set it up to load the existing shop. Checkout and stock or product changes stay unavailable until setup finishes.</string>
<string name="phone_setup_action">Set up this phone</string>
<string name="phone_setup_offline">Setup needs a connection. Reconnect and try again.</string>
<string name="phone_setup_blocked_title">This phone has unsynced changes</string>
<string name="phone_setup_blocked_body">This phone holds a different copy of the shop records with changes that have not synced. Nothing will be replaced or discarded. Ask the shop owner to review this phone before setting it up.</string>
<string name="phone_setup_no_access_title">No shop access</string>
<string name="phone_setup_not_ready_title">Shop setup isn\'t ready</string>
<string name="phone_setup_load_failed_title">Couldn\'t load shop data</string>
<string name="phone_setup_retry">Retry setup</string>
```

4. UI test `app/src/androidTest/java/com/nadim/bikepart/PhoneSetupWorkflowTest.kt`
   (Hilt + `TestShopSession`, following `ShopPermissionsWorkflowTest.kt`):
   verified admin + unset seed → `Set up this phone` visible, Home/Stock absent;
   tap `Sign out` → sign-in route; seeded product + different verified dataset →
   `This phone has unsynced changes`; `Ready` → normal app. Screenshot one state
   (light + dark) for the PR.

5. Verify:

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug
./gradlew :app:connectedDebugAndroidTest \
  "-Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.PhoneSetupWorkflowTest"
# Expected: pass; lint 0 errors (warnings pre-existing only).
git add -A && git commit -m "feat(setup): Set up this phone screen and blocked states"
```

### Task 7 — Generalise journaled activation for setup (no safety-copy round-trip)

Goal: setup activates a validated staged shop through the *same* `ShopStorage`
journal flip as restore, without pretending a fresh phone needs a "safety copy of
itself" re-validated as a restore point.

1. In `shop/RestoreActivation.kt`, extract the generation-staging + journal-flip half
   of `ShopStorage.activate` (`:88-125`) into:

```kotlin
/** Stage [validated] as a new generation and flip the journal atomically.
 *  [captureSafetyCopy] is restore-only; setup passes false (Task 2's seed check
 *  has already proven there is nothing to lose). */
suspend fun activateStaged(
    shop: Shop,
    validated: ValidatedRestore,
    generation: String?,
    captureSafetyCopy: Boolean,
    boundary: suspend (RestoreBoundary) -> Unit,
): LocalCapture? = exclusive {
    checkActive(generation)
    val safety = if (captureSafetyCopy) {
        shop.captureLocalBackup(File(base, "recovery")).also {
            shop.validateLocalRestore(it.file).use { restored ->
                check(restored.history == shop.restoreHistory() && restored.snapshot == shop.snapshot()) {
                    context.getString(R.string.recovery_copy_verification_failed)
                }
            }
        }
    } else null
    // ... existing staging/flip code, unchanged, starting from
    // RestoreValidation.prepare(...) re-validation of validated's archive ...
    safety
}
```

`ShopStorage.activate` (restore) must call `activateStaged(..., captureSafetyCopy =
true)` and return the non-null safety capture; behaviour for restore is byte-for-byte
the same (existing `RestoreActivationTest`/`RestoreWorkflowTest` prove it — run them).
Add `Shop.activateStagedRestore(staged, confirmed)` beside `activateRestore`
(`Shop.kt:81-88`) calling `activateStaged(..., captureSafetyCopy = false)` inside
`pauseRemoteSubmissions { driveBackup.exclusiveActivation { … } }`, identical fencing.

2. **Setup-specific guard (the load-bearing new invariant):** before staging, re-assert
   inside the same `exclusive` lock:
   `check(shop.isUnsetLocalSeed()) { "setup-target-changed" }` and
   `check(validated.snapshot.datasetId == verified.datasetId) { "setup-dataset-mismatch" }`.
   If either fails, abort — the staged root is never flipped and the old (seed) shop
   stays active. Retry re-runs the whole classification; never flip on a stale staging.

3. Verify no restore regression + new setup activation test
   (`app/src/androidTest/java/com/nadim/bikepart/PhoneSetupActivationTest.kt`):
   staged valid capture with marker dataset → journal flips, reopen shows that
   dataset, seed categories from the *capture* (not the placeholder) win;
   staged capture with wrong dataset → throws, active generation unchanged;
   shop gained a product between validation and activation → throws
   (`setup-target-changed`), unchanged.

```sh
./gradlew :app:connectedDebugAndroidTest \
  "-Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.RestoreActivationTest,com.nadim.bikepart.PhoneSetupActivationTest"
# Expected: both suites pass, 0 skipped. Restore suite proves no regression.
git add -A && git commit -m "feat(setup): journaled staged activation shared with restore"
```

### Task 8 — The download: server → staged portable capture → validation (**STOP gate inside**)

Goal: build the authoritative starting capture on the phone, in staging only. This is
the riskiest task; the STOP conditions are part of the deliverable.

1. Create `app/src/main/java/com/nadim/bikepart/sync/PhoneSetupDownloader.kt`.
   Inputs: `remoteShop`, `auth`, `verified: VerifiedShop`, member, `sessionCurrent`.
   Output: a portable-format capture `File` (or `SetupFailure`). Steps, strictly:

   a. Re-verify: `VerifiedShopReader.verifiedShop(member, sessionCurrent)` again;
      require it equals the `verified` captured at gate time, and
      `auth.currentUser?.uid == member.uid` — before **and after** every fetch batch.
      Any change → `SetupFailure.SessionChanged`, discard staging. (Issue: "check that
      setup still belongs to that account and dataset before applying anything";
      acceptance: changed setup session mid-download must not activate.)
   b. Read `head/public` revision (existing pattern: `ActiveShopProtocol.stockBaseline`,
      `ActiveShopProtocol.kt:56-77`). Record `targetRevision`.
   c. Replay `publicCommits` `1..targetRevision` in order through the existing wire
      reader (`LiveRecordWire.read`, `sync/LiveRecordWire.kt`), exactly as
      `LiveShopSync.listenAudience` does (`LiveShopSync.kt:58-76`), into a **staged**
      in-memory/DAO projection — never into the active `Shop`. Duplicate/out-of-order
      delivery must be idempotent (revision-keyed application, same as the listener).
   d. Fetch `stockBalances` (Admin or member-readable per rules `:569`) filtered to
      `datasetId == verified.datasetId`; every product in the catalog must have a
      balance or an opening proof (`stockInitializations` in commits). A product with
      neither → `SetupFailure` (never zero-fill).
   e. Fetch `sales` permitted for this member (`readSales` → all; else own-actor only,
      rules `:645-647`) and `stockOperations` where readable (Admin list; non-Admin:
      do **not** guess — see STOP). Convert to portable `sales`/`sale_lines`/
      `stock_arrivals`/`stock_corrections` rows via the existing payload parsers
      (`StockSync.readSale`/`readOperation`, `StockSync.kt:263-269,384-389`).
      **Carts:** the cart stream is denied to clients today (`firestore.rules:756`) —
      unfinished carts are **not** part of the download; the staged capture carries
      none, and setup documentation must say so (see Risks).
   f. Private audience (Admin only): `privateHeads`/`privateCommits`
      (`firestore.rules:750-751`) for buying costs/photo manifests, via the same commit
      reader. Non-Admin members skip private — their staged shop simply has ₹0 buying
      prices/photo refs absent, consistent with `ShopSnapshot.visibleTo`
      (`sync/ShopAccess.kt:32-42`) which already zeroes them for non-Admins.
   g. Assemble a portable capture with the **existing exporter shape**
      (`LocalBackup` capture format: `manifest.json`, `schema.json`, table CSVs —
      inspect `shop/LocalBackup.kt` and `RestoreValidation.prepare` to match exactly).
      Set `datasetId = verified.datasetId`, revision = the local revision the replay
      implies, roomVersion = `SHOP_SCHEMA_VERSION`. Empty-catalog edge: if the shop
      legitimately has zero products/commits, the capture must still validate — seed
      categories come from the capture build (step h), not invented stock.
   h. Validate: `RestoreValidation.prepare(context, capture, stagingParent)` (the Task 7
      path). Any validation failure → `SetupFailure.LoadFailed`, delete staging,
      active shop untouched. Then `Shop.activateStagedRestore(validated, confirmed =
      true)` (Task 7 guards re-check seed + dataset). Only after the journal flips:
      reopen via `ShopRepository.currentShop()`, re-run classification → must be
      `Ready`, then let existing enrollment run (`OutboxSyncCoordinator.drain` →
      `LiveProductOutboxDrain.enrollActiveSession`, already wired at
      `OutboxSyncCoordinator.kt:69-75`). Do **not** create enrollment here.
   i. Interruptions: cancellation at any point deletes staging and leaves the seed
      active; retry restarts from (a). Never reuse a partial staging directory
      (`ValidatedRestore.close()` already deletes recursively).

2. **STOP conditions — if any is true, do not improvise; implement everything else,
   land `SetupFailure.LoadFailed` with the "ask the shop admin / use a verified
   recovery source" copy, and file the finding on #156:**
   - Member is not Admin and `stockOperations` history cannot be listed
     (rules `:629` Admin-only list) yet sale/stock history is required for a
     consistent balance walk in `RestoreValidation.validate` — without it the staged
     capture cannot be proven complete. (Admin path is unaffected.)
   - Any `publicCommits` revision in `1..targetRevision` is unreadable/denied.
   - `head/public` revision is 0 *and* the marker lacks activation evidence
     (`ActiveShopProtocol.stockBaseline` already treats this as not-ready,
     `ActiveShopProtocol.kt:68-73`).
   In all STOP cases the user copy is `Couldn't load shop data` + `Retry setup` +
   guidance to ask the shop admin; the phone must **not** open a partial shop.

3. Emulator test `app/src/androidTest/java/com/nadim/bikepart/PhoneSetupEmulatorTest.kt`
   (model on `LiveShopSyncEmulatorTest.kt`; seed a synthetic shop in the isolated
   `demo-bikepart-permissions` project only — see `tools/firestore/README.md`):
   - seed marker + 2 products + balances + 1 sale via Admin SDK/emulator writes;
   - phone B (fresh DB): setup → snapshot datasetId == marker, product title + stock
     count match the seed, sale readable with `readSales`;
   - kill connectivity mid-replay (cancel) → seed still active, retry succeeds once,
     no duplicate products/receipts;
   - revoke member mid-download → `SessionChanged`/no activation;
   - delete one `stockBalances` row → `LoadFailed`, nothing activated.

```sh
# Emulator (terminal 1):
npx -y firebase-tools@latest emulators:start --only auth,firestore --project demo-bikepart-permissions
adb devices
adb -s emulator-5554 reverse tcp:9099 tcp:9099
adb -s emulator-5554 reverse tcp:8080 tcp:8080
./gradlew :app:connectedDebugAndroidTest \
  "-Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.PhoneSetupEmulatorTest" \
  "-Pandroid.testInstrumentationRunnerArguments.liveAuthPort=9099" \
  "-Pandroid.testInstrumentationRunnerArguments.liveFirestorePort=8080"
# Expected: all cases pass, 0 skipped (missing ports = skipped = NOT a pass).
git add -A && git commit -m "feat(setup): verified download into staged capture, validated before activation"
```

### Task 9 — Already-set-up phone: prove zero behaviour change

Goal: the acceptance bullet "starts with an already-set-up, matching shop … still opens
offline and resumes normal sync".

1. Device/emulator test: phone with matching dataset + enrollment + checkpoint;
   airplane-mode launch → shop opens, catalog readable, queued edit stays local;
   reconnect → gates resolve `Ready`, listener/drain resume, edit syncs once.
   (Reuse `AutomaticLiveSyncTest` / `LiveShopSyncEmulatorTest` fixtures; assert no
   `PhoneSetupRoute` ever composed.)
2. Regression sweep (must stay green, report exact counts):

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
./gradlew :app:connectedDebugAndroidTest \
  "-Pandroid.testInstrumentationRunnerArguments.class=com.nadim.bikepart.OnboardingEmulatorTest,com.nadim.bikepart.RestoreWorkflowTest,com.nadim.bikepart.PhoneReplacementWorkflowTest,com.nadim.bikepart.AutomaticLiveSyncTest"
# Expected: BUILD SUCCESSFUL; lint 0 errors; listed suites pass, 0 skipped.
git commit -am "test(setup): already-set-up phone keeps offline behaviour"
```

### Task 10 — Docs + release-recovery rehearsal note (issue's pre-release section)

1. Update `docs/sync/live-sync-explainer.md` §9 (day-to-day) with the setup gate:
   fresh-install flow, blocked-different-dataset meaning, and "live sync is not a
   backup; reinstall recovery still uses a verified Drive restore point".
2. `docs/restore-preview.md` / `docs/active-phone-replacement.md`: one paragraph each —
   setup ≠ backup-writer designation; after setup a replacement phone still needs the
   separate active-phone activation before publishing backups; offline-checkout
   allocation is unchanged/separate.
3. Rehearsal checklist for the release (document only, do not run against production):
   spare device + sample data → backup → clear/reinstall → sign in → `Set up this
   phone` (or Drive restore if the download STOP fired) → verify stock/movement
   history, receipts, unfinished carts, photos → same datasetId → permitted sample
   edit syncs after enrollment. Record build SHA, restore point, what was **not**
   recovered (unfinished carts on other phones; anything only on a lost phone).
4. Verify docs-only rules per `AGENTS.md`: links/commands checked against `develop`,
   `git diff --check` clean. No APK build needed for this task alone.

```sh
git diff --check && git add docs && git commit -m "docs(setup): fresh-phone setup and release recovery rehearsal"
```

### Task 11 — Handoff / PR

1. PR to `develop` from `feature/fresh-phone-setup`, body: what changed and why,
   per-task test evidence with exact counts (distinguish passed vs skipped vs not
   run), STOP findings if any fired, synthetic screenshots of the three setup states,
   and the explicit not-verified list (physical device, real Google sign-in, TalkBack,
   production marker — none touched). Reference #156 plainly (develop is not default).
2. Do not merge, deploy rules/functions, or touch production Firebase — maintainer's
   call (`docs/agents/coding-handoff.md`).

---

## Tests / validation (acceptance mapping — every issue checkbox has an owner above)

| Issue acceptance check | Implemented/proven in |
|---|---|
| Clear data + reinstall, approved member → same shop/dataset, no picker, no 2nd dataset | Task 8 emulator test (fresh DB), Task 6 (no picker UI exists) |
| Sample product + known stock; known receipt readable; sample edit syncs only after enrollment | Task 8; enrollment order asserted (`OutboxSyncCoordinator` untouched) |
| Interrupt download / offline / retry → no partial writable shop, no duplicates | Task 8 (staging + journal flip, idempotent replay), Task 7 guard |
| Missing/incomplete server data, revoked access, sign-out, changed session → no stale activation | Task 4 + Task 8 STOP conditions + session re-verification |
| Different dataset with pending edit + stock change → mismatch explained, both sides unchanged | Task 1/2 classifier + Task 6 blocked screen; add explicit test: pending rows byte-identical before/after gate |
| Already-set-up matching shop opens offline, resumes sync, permissions/history/stock unchanged | Task 9 |

Full-suite gates before PR (from `AGENTS.md`): `:app:testDebugUnitTest`,
`:app:assembleDebug :app:lintDebug`, focused `:app:connectedDebugAndroidTest` suites,
emulator suites with **both** port args (skip ≠ pass), and `bash
tools/ci/test-functions.sh` **only if** `functions/` or `firestore.rules` changed
(only if a STOP requires a rules change — requires separate maintainer approval).

## Risks, tradeoffs, and open questions

1. **Recovery source is the crux (issue says "First agree on the supported recovery
   source").** The v2 feed (`publicCommits` + `stockBalances` + `sales`) covers
   catalog, balances, and receipts, but **not** unfinished carts (client-denied,
   `firestore.rules:756`) and possibly not full `stockOperations` history for
   non-Admins (Admin-only list, `:629`). If `RestoreValidation`'s stock walk needs
   that history, non-Admin setup cannot complete from the feed alone → STOP path
   (Task 8) guides to a verified Drive restore point / shop admin instead of
   declaring a partial shop ready. **Open question for maintainer:** is Drive-restore
   the agreed fallback, or should rules gain a narrow member-readable history grant?
   Do not change rules without approval.
2. **Zero-commit shops.** A marker with head revision 0 (seeded, never edited) is
   legitimate (`stockBaseline` accepts it with activation evidence,
   `ActiveShopProtocol.kt:70-73`). The downloader must handle "catalog exists only as
   heads, no commits" by materialising from `publicHeads` — or STOP if that cannot be
   done consistently. Decide in Task 8 step (c) from emulator evidence, not by guess.
3. **Schema 27?** This plan needs **no** new table (classification is derived from
   existing rows). If the implementer finds they need persisted setup state, that is a
   new Room version: bump `SHOP_SCHEMA_VERSION`, add an explicit migration in
   `Shop.kt`, let KSP export `27.json`, update `LiveTableCoverageTest` +
   `docs/sync/table-coverage.md` + `app/schemas/README.md`, and test upgrade from
   actual schema-26 installs. Treat as scope escalation — flag it, don't slip it in.
4. **Seed-category identity.** The placeholder shop's 4 categories have random UUIDs;
   the verified shop's categories have their own. Setup replaces the whole DB via the
   journal flip, so placeholder UUIDs vanish with the seed — correct, since nothing
   references them (no products). The Task 7 guard (`isUnsetLocalSeed`) is what makes
   this safe; weakening it reintroduces silent data loss.
5. **Enrollment timing.** Setup must complete *before* enrollment: enrollment binds
   held intents by dataset (`LiveProductOutbox.kt:136`). A fresh phone has none, but
   the ordering (activate → reopen → Ready → existing drain enrolls) must be preserved
   exactly; enrolling against the placeholder dataset is the original bug.
6. **Offline-cache trap.** `ShopAccessObserver` can report `Offline` with a cached
   membership (`ShopAccess.kt:80`). Setup/download/activation require `Verified`
   (server-confirmed) only. The classifier's `previouslySetUp` offline-`Ready` path
   must never be reachable for a never-set-up phone — Task 1 tests pin this.
7. **Test-reset policy (issue §Pre-release).** Development resets stay emulator/
   staging-only and coordinated (backend baseline + phone re-provisioned together,
   verified same dataset before writes). No reset affordance in the release app; the
   plan adds none. Never edit a marker's datasetId by hand to "fix" a phone.
8. **Performance/size.** Full commit replay on every fresh phone is O(shop history).
   Acceptable for a single-shop deployment; if it hurts, the follow-up is heads-based
   snapshot materialisation — out of scope here, noted as a tradeoff, not built.

## Explicitly not verified by this plan's tests

Physical-device behaviour, real Google sign-in/consent, TalkBack/Voice Access,
production `bikepart-e0528` data, power-loss during the journal flip (the existing
restore interruption tests simulate boundaries; they do not prove a given device's
fsync), and two-physical-phone convergence. Emulator + JVM results must be reported
as exactly that.
