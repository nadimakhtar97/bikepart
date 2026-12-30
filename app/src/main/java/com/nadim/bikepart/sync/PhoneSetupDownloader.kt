package com.nadim.bikepart.sync

import android.content.Context
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import com.nadim.bikepart.shop.CartSequenceRow
import com.nadim.bikepart.shop.ConfirmedStockUpdate
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.readDraftNumber
import com.nadim.bikepart.shop.receiptLabel
import timber.log.Timber
import com.nadim.bikepart.shop.StateRow
import com.nadim.bikepart.shop.canonicalLiveJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.nadim.bikepart.shop.ShopStorage
import org.json.JSONObject

/** Confirmed sale as read from Firestore (internal mirror of StockSync's private type). */
internal data class SetupRemoteSale(
    val datasetId: String, val actorUid: String, val payload: String,
    val stockLines: Map<String, Map<String, Any>>,
)

/** Confirmed arrival/correction receipt as read from Firestore. */
internal data class SetupRemoteOperation(
    val datasetId: String, val actorUid: String, val kind: String,
    val productId: String, val payloadJson: String, val beforeBalance: Long, val resultBalance: Long,
    /** Remote stock revision this receipt produced (`resultRevision`; null when the doc predates it). */
    val resultRevision: Long? = null,
)

/** Outcome of a setup attempt. Failure never activates anything. */
internal sealed interface SetupResult {
    data object Ready : SetupResult
    data class Failed(val failure: SetupFailure, val detail: String = "") : SetupResult
}

/**
 * Builds the initial Room shop from the signed-in member's readable records. Setup
 * excludes unfinished carts because downloading the catalog does not transfer checkout
 * authority from another phone. Ongoing changes belong to live sync.
 */
internal class PhoneSetupDownloader(
    private val context: Context,
    private val remoteShop: DocumentReference,
    private val auth: FirebaseAuth,
    private val reader: VerifiedShopReader = VerifiedShopReader(remoteShop, auth),
    private val protocol: ActiveShopProtocol = ActiveShopProtocol(remoteShop, auth),
    private val stagingPhotoCache: (suspend (Shop, LiveSyncSession, List<LiveRecord>, () -> Boolean) -> SetupFailure?)? = null,
    private val primaryProjectionFactory: (suspend (VerifiedShop, ShopMembership, () -> Boolean) -> PrimaryFreshSetupProjection?)? = null,
) {
    private fun current(uid: String, sessionCurrent: () -> Boolean) =
        sessionCurrent() && auth.currentUser?.uid == uid

    /**
     * Stage the configured shop separately so an interrupted download can be retried without
     * replacing local data. Strict setup owns a durable exact-grant stage and
     * proves stock independently of hidden history. The inactive legacy path
     * needs readable history and uses the supplied staging/activation callbacks.
     */
    suspend fun setup(
        target: Shop,
        member: ShopMembership,
        sessionCurrent: () -> Boolean,
        stagedShopFactory: suspend (datasetId: String) -> Shop,
        expected: VerifiedShop,
        onStage: (SetupStage) -> Unit = {},
        onReadFailure: (SetupReadReason) -> Unit = {},
        validateAndActivate: suspend (staged: Shop, verified: VerifiedShop) -> Unit,
    ): SetupResult {
        val uid = member.uid
        fun ok() = current(uid, sessionCurrent)

        // (a) Verify approved account + configured shop before touching anything.
        onStage(SetupStage.Verification)
        val verified = try {
            reader.verifiedShop(member) { ok() }
        } catch (e: FirebaseFirestoreException) {
            return SetupResult.Failed(setupFailureFor(e), e.code.name)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return SetupResult.Failed(SetupFailure.LoadFailed, "verify-failed")
        } ?: return SetupResult.Failed(SetupFailure.NoShopAccess, "unverified")
        if (!ok() || expected != verified) {
            return SetupResult.Failed(SetupFailure.SessionChanged, "after-verify")
        }

        val session = LiveSyncSession(verified.datasetId, verified.epoch, member)
        val isAdmin = member.role == ShopRole.Admin
        val canReadAllSales = member.allows(ShopPermission.ReadSales)
        val primary = if (primaryProjectionFactory != null) {
            try {
                primaryProjectionFactory.invoke(verified, member, ::ok)
            } catch (e: CancellationException) {
                throw e
            } catch (e: FirebaseFirestoreException) {
                return SetupResult.Failed(setupFailureFor(e), "primary-setup-proof:" + e.code.name)
            } catch (_: Exception) {
                return SetupResult.Failed(SetupFailure.LoadFailed, "primary-setup-proof-failed")
            } ?: return SetupResult.Failed(SetupFailure.NotReady, "primary-setup-proof-missing")
        } else null
        suspend fun catalogRevision(): Long? = if (primary == null) protocol.stockBaseline(session, ::ok)
            else protocol.primarySetupCatalogBaseline(session, ::ok)

        // Head revision under the verified marker. 0 with activation evidence is a
        // legitimate seeded shop (stockBaseline accepts it); null is not-ready.
        onStage(SetupStage.Baseline)
        val publicTarget = try {
            catalogRevision()
        } catch (e: FirebaseFirestoreException) {
            return SetupResult.Failed(setupFailureFor(e), "baseline:" + e.code.name)
        } ?: return SetupResult.Failed(SetupFailure.NotReady, "no-baseline")
        if (!ok()) return SetupResult.Failed(SetupFailure.SessionChanged, "after-baseline")

        // Fetch everything first (no staged writes until the feed is complete).
        val base = remoteShop.collection("liveGenerations").document(verified.epoch)
        val privateTarget = if (isAdmin) {
            onStage(SetupStage.PrivateRevision)
            readAudienceRevision(base, "private", onReadFailure)
                ?: return SetupResult.Failed(SetupFailure.LoadFailed, "private-revision")
        } else 0L
        if (primary != null) return setupPrimary(target, member, verified, session, primary, base,
            publicTarget, privateTarget, ::ok, sessionCurrent, onStage, onReadFailure)
        onStage(SetupStage.PublicHeads)
        val publicHeads = readHeads(base, "public", uid, sessionCurrent, onReadFailure)
            ?: return SetupResult.Failed(SetupFailure.LoadFailed, "public-heads")
        val privateHeads = if (isAdmin) {
            onStage(SetupStage.PrivateHeads)
            readHeads(base, "private", uid, sessionCurrent, onReadFailure)
                ?: return SetupResult.Failed(SetupFailure.LoadFailed, "private-heads")
        } else emptyList()
        onStage(SetupStage.PublicCommits)
        val publicCommits = readCommits(base, "public", publicTarget, verified, uid, sessionCurrent)
            ?: return SetupResult.Failed(SetupFailure.LoadFailed, "public-commits")
        val privateCommits = if (isAdmin) {
            onStage(SetupStage.PrivateCommits)
            readCommits(base, "private", privateTarget, verified, uid, sessionCurrent)
                ?: return SetupResult.Failed(SetupFailure.LoadFailed, "private-commits")
        } else emptyList()
        if (!ok()) return SetupResult.Failed(SetupFailure.SessionChanged, "after-commits")

        onStage(SetupStage.StockBalances)
        val balances = readBalances(verified.datasetId, uid, sessionCurrent)
            ?: return SetupResult.Failed(SetupFailure.LoadFailed, "balances")
        onStage(SetupStage.Sales)
        val sales = try {
            readSales(member, canReadAllSales, verified.datasetId, uid, sessionCurrent)
        } catch (e: FirebaseFirestoreException) {
            if (!isAdmin && e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                // Staff without readSales/checkout can't even list sales under
                // unchanged rules: history is unprovable, not empty. Honest stop.
                return SetupResult.Failed(SetupFailure.AdminRequired, "sales-denied:" + e.code.name)
            }
            throw e
        } ?: return SetupResult.Failed(
            if (!isAdmin) SetupFailure.AdminRequired else SetupFailure.LoadFailed, "sales")
        // Operations: Admins list everything. Non-Admins cannot list (rules:
        // stockOperations allow list: admin only), so their history comes from
        // fetching each balance head's latest operation by ID — the rules allow
        // that get for the actor holding the relevant stock permission — and
        // verifying it against the head (see readOwnHeadOperations). Whether
        // that proves a complete baseline is decided AFTER staging
        // (head-coverage check below) — never by assuming unreadable history
        // is empty.
        onStage(SetupStage.Operations)
        val operations = if (isAdmin) {
            readOperations(verified.datasetId, uid, sessionCurrent)
                ?: return SetupResult.Failed(SetupFailure.LoadFailed, "operations")
        } else when (val own = readOwnHeadOperations(member, balances.values, sales, verified.datasetId, uid, sessionCurrent)) {
            is OwnHeadOperations.Verified -> own.operations
            is OwnHeadOperations.Unavailable -> return SetupResult.Failed(
                own.failure, "own-head-operations:${own.detail}")
        }
        if (!ok()) return SetupResult.Failed(SetupFailure.SessionChanged, "after-stock")

        // (b) Materialize seeded records before replay. Commits carry full
        // accepted versions for changed records, but omit untouched seed data.
        onStage(SetupStage.Staging)
        val staged = stagedShopFactory(verified.datasetId)
        try {
            onStage(SetupStage.PublicApply)
            staged.applySetupCatalogBaseline("public", catalogBaseline(publicHeads, publicCommits), session)
            for (commit in publicCommits) {
                if (!ok()) return SetupResult.Failed(SetupFailure.SessionChanged, "mid-public")
                staged.stageLiveCommit(commit.payloadJson, session) { ok() }
            }
            if (staged.liveSyncAppliedRevision(session) != publicTarget) {
                return SetupResult.Failed(SetupFailure.LoadFailed, "public-apply-incomplete")
            }
            if (isAdmin) {
                onStage(SetupStage.PrivateApply)
                val baseline = catalogBaseline(privateHeads, privateCommits)
                // Preserve the existing proof and replay. Connected Staging must first cache
                // every referenced historical/current blob inside the isolated staged shop.
                val photoFailure = stagingPhotoCache?.invoke(staged, session,
                    baseline + privateCommits.flatMap { it.records }, ::ok)
                if (photoFailure != null) return SetupResult.Failed(photoFailure, "private-photo-preflight")
                if (!ok()) return SetupResult.Failed(SetupFailure.SessionChanged, "after-photo-cache")
                staged.applySetupCatalogBaseline("private", baseline, session)
                for (commit in privateCommits) {
                    if (!ok()) return SetupResult.Failed(SetupFailure.SessionChanged, "mid-private")
                    staged.stageLiveCommit(commit.payloadJson, session) { ok() }
                }
                if (staged.liveSyncAppliedRevision(session, "private") != privateTarget) {
                    return SetupResult.Failed(SetupFailure.LoadFailed, "private-apply-incomplete")
                }
            }
            if (!ok()) return SetupResult.Failed(SetupFailure.SessionChanged, "after-catalog")

            // STOP rule: every catalog product must have a balance head or an
            // opening initialization. Missing data is never invented as zero.
            // (Checked against the fetched feed here; balances are APPLIED last,
            // after sales/operations, because applyConfirmedSale/Operation each
            // snapshot-and-restore the current balance while recording history —
            // applying heads first would leave history revisions out of order
            // and restore validation's balance walk would end mid-history.)
            onStage(SetupStage.StockBalances)
            val updates = balances.values.toList()
            val snapshot = staged.snapshot()
            val missing = snapshot.products.filter { p ->
                !p.deleted && updates.none { it.productId == p.id } && p.id !in snapshot.openings
            }
            if (missing.isNotEmpty()) {
                return SetupResult.Failed(SetupFailure.LoadFailed, "missing-balance:${missing.size}")
            }

            // Apply confirmed history in recorded-time order so staged event
            // revisions ascend chronologically (restore validation walks by
            // revision and adopts each event's `before`).
            onStage(SetupStage.History)
            val historyEvents: List<Triple<Long, Int, Pair<SetupRemoteSale?, Pair<String, SetupRemoteOperation>?>>> = (
                sales.map { sale ->
                    Triple(
                        runCatching { JSONObject(sale.payload).getLong("recordedAt") }.getOrDefault(0L),
                        0, sale to null as Pair<String, SetupRemoteOperation>?)
                } +
                operations.entries.map { (id, op) ->
                    Triple(
                        runCatching { JSONObject(op.payloadJson).getLong("recordedAt") }.getOrDefault(0L),
                        1, null as SetupRemoteSale? to (id to op))
                }
            ).sortedWith(compareBy({ it.first }, { it.second }))
            for ((_, _, pair) in historyEvents) {
                if (!ok()) return SetupResult.Failed(SetupFailure.SessionChanged, "mid-history")
                pair.first?.let { sale ->
                    staged.applyConfirmedSale(
                        verified.datasetId, sale.payload, sale.stockLines, { ok() },
                        settleStock = sale.stockLines.values.all { it.containsKey("allocationDesignationAfter") },
                        acknowledgeQueuedSale = false, confirmedActorUid = sale.actorUid,
                    )
                }
                pair.second?.let { (id, op) ->
                    staged.applyConfirmedStockOperation(
                        verified.datasetId, id, op.actorUid, op.kind, op.productId,
                        op.payloadJson, op.beforeBalance, op.resultBalance, { ok() },
                    )
                }
            }
            // Balance heads are the final word on current stock.
            onStage(SetupStage.StockBalances)
            staged.applyConfirmedStockUpdates(updates, { ok() }, atomic = true)

            // Staff completeness proof (#156): for non-Admins the operation feed
            // is only their own verified head receipts (by-ID gets; see
            // readOwnHeadOperations). Every balance head must be accounted for
            // by a record this account may read (a sale in the readable set, a
            // verified own arrival/correction, or a product covered by an
            // opening initialization in the replayed commits) — otherwise some
            // other actor's movement is unprovable and we must NOT guess.
            // Admins listed everything, so only the non-Admin case can fail
            // here. Restore validation then re-proves the walk independently;
            // this check only decides which failure copy is honest.
            if (!isAdmin) {
                val covered = coveredHeadOperationIds(sales, operations, snapshot.openings.keys, updates)
                val uncovered = updates.filter { it.operationId.isNotBlank() && it.operationId !in covered }
                if (uncovered.isNotEmpty()) {
                    return SetupResult.Failed(
                        SetupFailure.AdminRequired,
                        "unproven-heads:${uncovered.size}")
                }
                if (!canReadAllSales && sales.any { it.actorUid != uid }) {
                    return SetupResult.Failed(SetupFailure.AdminRequired, "unreadable-sales")
                }
            }

            // Restore-validation fixups on the staged DB only:
            // - sales inserted without originDeviceId get the staged device's id
            //   from insertSale's DAO default; the payload's true origin must win,
            //   and cartSequence must cover numbers minted on this (staged) device.
            onStage(SetupStage.Sales)
            fixupStagedSaleOrigins(staged, sales)
            if (member.allows(ShopPermission.Checkout)) {
                val contacts = CustomerContactSync(remoteShop, auth).read(session) { ok() }
                    ?: return SetupResult.Failed(SetupFailure.LoadFailed, "customer-contacts")
                if (!staged.applyCustomerContacts(contacts, session) { ok() })
                    return SetupResult.Failed(SetupFailure.SessionChanged, "customer-contacts")
            }

            // (c) Recheck access + dataset + epoch after staging, then hand off to
            // validateAndActivate, which captures and validates the staged shop.
            // The downloader cannot recheck inside the caller's activation closure,
            // so validateAndActivate MUST re-verify immediately before flipping
            // (see ShopViewModel.runPhoneSetup).
            onStage(SetupStage.Recheck)
            val rechecked = try {
                reader.verifiedShop(member) { ok() }
            } catch (e: FirebaseFirestoreException) {
                return SetupResult.Failed(setupFailureFor(e), "recheck:" + e.code.name)
            } ?: return SetupResult.Failed(SetupFailure.SessionChanged, "recheck-unverified")
            if (rechecked != verified) {
                return SetupResult.Failed(SetupFailure.SessionChanged, "recheck-changed")
            }
            if (!ok()) return SetupResult.Failed(SetupFailure.SessionChanged, "before-activate")
            if (catalogRevision() != publicTarget ||
                (isAdmin && readAudienceRevision(base, "private") != privateTarget)
            ) {
                return SetupResult.Failed(SetupFailure.LoadFailed, "catalog-changed-during-setup")
            }
            if (!target.isUnsetLocalSeed()) {
                return SetupResult.Failed(SetupFailure.SessionChanged, "target-changed")
            }

            validateAndActivate(staged, verified)
            return SetupResult.Ready
        } catch (e: CancellationException) {
            throw e
        } catch (e: FirebaseFirestoreException) {
            return SetupResult.Failed(setupFailureFor(e), "fetch:" + e.code.name)
        } catch (e: Exception) {
            // Validation/apply rejections (wire, restore validation,
            // SaleStockNotReady, ...) are LoadFailed: Retry + recovery guidance,
            // never a partial shop.
            return SetupResult.Failed(SetupFailure.LoadFailed, e.message ?: e.javaClass.simpleName)
        } finally {
            staged.close()
        }
    }

    /** The strict fresh setup does not replay each catalog edit into the
     * complete Room graph. Stage each audience once after its complete proof. */
    private suspend fun setupPrimary(target: Shop, member: ShopMembership, verified: VerifiedShop,
        session: LiveSyncSession, primary: PrimaryFreshSetupProjection, base: DocumentReference,
        publicTarget: Long, privateTarget: Long, ok: () -> Boolean, sessionCurrent: () -> Boolean,
        onStage: (SetupStage) -> Unit, onReadFailure: (SetupReadReason) -> Unit): SetupResult {
        val identity = try { primary.stageIdentity(publicTarget, privateTarget, ok) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { return SetupResult.Failed(SetupFailure.NotReady, "primary-setup-identity") }
        val name = identity.name()
        return primaryStageLocks.computeIfAbsent(name) { Mutex() }.withLock {
            if (!ok()) return@withLock SetupResult.Failed(SetupFailure.SessionChanged, "before-stage")
            discardObsoletePrimaryStages(name)
            setupPrimaryInStage(target, member, verified, session, primary, base, identity, ok, sessionCurrent, onStage, onReadFailure)
        }
    }

    private suspend fun setupPrimaryInStage(target: Shop, member: ShopMembership, verified: VerifiedShop,
        session: LiveSyncSession, primary: PrimaryFreshSetupProjection, base: DocumentReference,
        identity: PrimarySetupStageIdentity, ok: () -> Boolean, sessionCurrent: () -> Boolean,
        onStage: (SetupStage) -> Unit, onReadFailure: (SetupReadReason) -> Unit): SetupResult {
        val isAdmin = member.role == ShopRole.Admin
        val publicTarget = identity.publicRevision
        val privateTarget = identity.privateRevision
        onStage(SetupStage.Staging)
        val storage = ShopStorage(context, identity.name())
        if (storage.active != null) return SetupResult.Failed(SetupFailure.LoadFailed, "setup-stage-selected")
        val staged = try { Shop.open(context, identity.name(), primarySharedRuntime = true) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            discardPrimaryStage(storage)
            return SetupResult.Failed(SetupFailure.LoadFailed, "setup-stage-open")
        }
        var discard = false
        var activated = false
        try {
            // New blank stage receives its verified dataset once; an existing
            // stage keeps the exact durable catalog and stock/history cursors.
            try {
                if (staged.datasetId() != identity.scope.datasetId) staged.retargetDatasetForSetup(identity.scope.datasetId)
                staged.requirePrimarySetupStageIdentity(identity, session)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                discard = true
                return SetupResult.Failed(SetupFailure.LoadFailed, "setup-stage-invalid")
            }
            readAndApplyPrimaryCatalog(staged, base, "public", publicTarget, verified, session, ok, sessionCurrent,
                onStage, onReadFailure)?.let { return it }
            if (isAdmin) readAndApplyPrimaryCatalog(staged, base, "private", privateTarget, verified, session, ok,
                sessionCurrent, onStage, onReadFailure)?.let { return it }
            if (!ok()) return SetupResult.Failed(SetupFailure.SessionChanged, "after-catalog")
            onStage(SetupStage.StockBalances)
            val proof = primary.load(staged, identity, ok)
            if (member.allows(ShopPermission.Checkout)) {
                val contacts = CustomerContactSync(remoteShop, auth).read(session, ok)
                    ?: return SetupResult.Failed(SetupFailure.LoadFailed, "customer-contacts")
                if (!staged.applyCustomerContacts(contacts, session, ok))
                    return SetupResult.Failed(SetupFailure.SessionChanged, "customer-contacts")
            }
            if (!ok()) return SetupResult.Failed(SetupFailure.SessionChanged, "before-primary-activation")
            onStage(SetupStage.StagedValidation)
            target.activateTrustedPrimarySetup(staged, proof, member, publicTarget, privateTarget,
                verifyImmediatelyBeforeFlip = {
                    onStage(SetupStage.Recheck)
                    check(ok() && reader.verifiedShop(member, ok) == verified) { "setup-session-changed" }
                    check(protocol.primarySetupCatalogBaseline(session, ok) == publicTarget && (!isAdmin ||
                        readAudienceRevision(base, "private") == privateTarget)) { "catalog-changed-during-setup" }
                    primary.recheck(staged, proof, ok)
                    check(ok()) { "setup-session-changed" }
                    onStage(SetupStage.Activation)
                })
            activated = true
            return SetupResult.Ready
        } catch (e: CancellationException) {
            throw e
        } catch (e: FirebaseFirestoreException) {
            return SetupResult.Failed(setupFailureFor(e), "fetch:" + e.code.name)
        } catch (e: Exception) {
            return SetupResult.Failed(SetupFailure.LoadFailed, e.message ?: e.javaClass.simpleName)
        } finally {
            staged.close()
            if (activated || discard) discardPrimaryStage(storage)
            if (activated) discardObsoletePrimaryStages(identity.name())
        }
    }

    private suspend fun readAndApplyPrimaryCatalog(staged: Shop, base: DocumentReference, audience: String, revision: Long,
        verified: VerifiedShop, session: LiveSyncSession, ok: () -> Boolean, sessionCurrent: () -> Boolean,
        onStage: (SetupStage) -> Unit, onReadFailure: (SetupReadReason) -> Unit): SetupResult.Failed? {
        val public = audience == "public"
        if (staged.hasExactSetupCatalogCheckpoint(session, audience, revision)) {
            Timber.d("step=primary_setup_catalog outcome=resumed")
            return null
        }
        val evidence = PrimarySetupCatalogEvidence(session, audience, revision)
        onStage(if (public) SetupStage.PublicCommits else SetupStage.PrivateCommits)
        readCommits(base, audience, revision, verified, session.member.uid, sessionCurrent, evidence::accept)
            ?: return SetupResult.Failed(SetupFailure.LoadFailed, "$audience-commits")
        onStage(if (public) SetupStage.PublicHeads else SetupStage.PrivateHeads)
        readHeads(base, audience, session.member.uid, sessionCurrent, onReadFailure, evidence::acceptHead)
            ?: return SetupResult.Failed(SetupFailure.LoadFailed, "$audience-heads")
        val proof = evidence.finish()
        if (!ok()) return SetupResult.Failed(SetupFailure.SessionChanged, "before-catalog")
        onStage(if (public) SetupStage.PublicApply else SetupStage.PrivateApply)
        if (!public) {
            val photoFailure = stagingPhotoCache?.invoke(staged, session, proof.records.map { it.record }, ok)
            if (photoFailure != null) return SetupResult.Failed(photoFailure, "private-photo-preflight")
        }
        staged.applyTrustedPrimarySetupCatalog(proof, ok)
        if (staged.liveSyncAppliedRevision(session, audience) != revision)
            return SetupResult.Failed(SetupFailure.LoadFailed, "$audience-apply-incomplete")
        return null
    }

    private fun discardPrimaryStage(storage: ShopStorage) {
        runCatching { storage.discardPrimarySetupStage() }.onFailure {
            Timber.w("step=primary_setup_stage outcome=cleanup_failed")
        }
    }

    private fun discardObsoletePrimaryStages(keep: String) {
        for (name in context.databaseList().filter { it != keep && PrimarySetupStageIdentity.ownedName.matches(it) }) {
            val lock = primaryStageLocks.computeIfAbsent(name) { Mutex() }
            if (!lock.tryLock()) continue
            try { discardPrimaryStage(ShopStorage(context, name)) }
            finally { lock.unlock() }
        }
    }

    private companion object {
        val primaryStageLocks = java.util.concurrent.ConcurrentHashMap<String, Mutex>()
    }

    /** Production staging factory: fresh Room DB file whose state carries the verified dataset. */
    suspend fun productionStagedShop(datasetId: String): Shop {
        val name = "phone-setup-stage-${java.util.UUID.randomUUID()}.db"
        val shop = Shop.open(context, name, primarySharedRuntime = primaryProjectionFactory != null)
        // initialize() minted a random placeholder dataset; swap it for the verified
        // identity before any apply (stageLiveCommit/applyConfirmed* require equality).
        shop.retargetDatasetForSetup(datasetId)
        return shop
    }


    /**
     * Operation ids a non-Admin account can account for from evidence it may
     * read: readable sales (by sale id == operation id), verified own
     * arrivals/corrections, plus the balance-head operation ids of products
     * covered by an opening initialization in the replayed commits (the head
     * carries the creation operation id that the commit replay already proved
     * and applied; see applyLiveStockInitializations).
     */
    private fun coveredHeadOperationIds(
        sales: List<SetupRemoteSale>,
        operations: Map<String, SetupRemoteOperation>,
        openingProductIds: Set<String>,
        updates: List<ConfirmedStockUpdate>,
    ): Set<String> =
        (sales.map { saleIdOf(it.payload) } +
            operations.keys.toList() +
            updates.filter { it.productId in openingProductIds }.map { it.operationId }).toSet()
    // Note: opening heads created by applyConfirmedStockUpdates use operationId
    // "" (see StagedStockCheckout.initializeStockHead), so a blank head
    // operationId is covered by construction and excluded by the caller check.

    private fun saleIdOf(payloadJson: String): String =
        runCatching { JSONObject(payloadJson).getString("saleId") }.getOrDefault("")

    /** Applies one accepted head directly (seeded shops have no commits to replay). */

    /** An absent document is the valid seeded revision zero. Only an existing document
     * can be missing its revision field. Preserve liveHeadRevision's validation and throws. */
    private suspend fun readAudienceRevision(
        base: DocumentReference,
        audience: String,
        rejected: (SetupReadReason) -> Unit = {},
    ): Long? {
        val document = try {
            base.collection("head").document(audience).get(Source.SERVER).awaitResult()
        } catch (error: FirebaseFirestoreException) {
            rejected(error.setupReadReason())
            return null
        }
        return try {
            liveHeadRevision(document).also { if (it == null) rejected(SetupReadReason.Unverified) }
        } catch (invalid: IllegalArgumentException) {
            rejected(if (document.contains("revision")) SetupReadReason.Malformed else SetupReadReason.Missing)
            throw invalid
        }
    }

    /**
     * Migrated products may have no creation commit. Keep untouched records and start edited
     * ones at their first accepted version so later dependencies are introduced in order.
     * Leave products created by live commits to replay so their opening stock is applied once.
     */
    private fun catalogBaseline(heads: List<SetupCatalogHead>, commits: List<LiveCommit>): List<LiveRecord> {
        val first = mutableMapOf<String, LiveRecord>()
        val last = mutableMapOf<String, LiveRecord>()
        for (commit in commits) for (record in commit.records) {
            first.putIfAbsent(record.recordKey, record)
            last[record.recordKey] = record
        }
        val opened = commits.flatMap { it.stockInitializations }.mapTo(mutableSetOf()) { "products-${it.productId}" }
        val byKey = heads.associateBy { it.record.recordKey }
        require(byKey.size == heads.size && last.keys.all { it in byKey }) { "missing-catalog-head" }
        return heads.mapNotNull { (record, seeded) ->
            val edited = last[record.recordKey]
            if (edited != null) {
                require(record.stamps == edited.stamps && record.deleted == edited.deleted &&
                    record.dependencies == edited.dependencies &&
                    canonicalLiveJson(record.fields) == canonicalLiveJson(edited.fields)) { "stale-catalog-head" }
            }
            // A seeded head keeps its migration metadata when edited. Its old
            // fields are not in the feed, so use the first complete accepted
            // version, not a future edit that may depend on a new identity.
            require(!seeded || record.recordKey !in opened) { "conflicting-catalog-create-evidence" }
            require(seeded || edited != null || commits.isEmpty()) { "catalog-head-without-commit" }
            if (seeded || edited == null) first[record.recordKey] ?: record else null
        }
    }

    /** Reads `${audience}Heads` (member-readable for public; Admin-only private). */
    private suspend fun readHeads(
        base: DocumentReference, audience: String,
        uid: String, sessionCurrent: () -> Boolean,
        rejected: (SetupReadReason) -> Unit, consume: ((SetupCatalogHead) -> Unit)? = null,
    ): List<SetupCatalogHead>? {
        fun reject(reason: SetupReadReason): Nothing? {
            rejected(reason)
            return null
        }
        if (!current(uid, sessionCurrent)) return reject(SetupReadReason.SessionChanged)
        val collection = base.collection("${audience}Heads")
        val out = mutableListOf<SetupCatalogHead>()
        var lastId: String? = null
        while (true) {
            if (!current(uid, sessionCurrent)) return reject(SetupReadReason.SessionChanged)
            val ordered = collection.orderBy(com.google.firebase.firestore.FieldPath.documentId()).limit(200)
            val query = lastId?.let { ordered.startAfter(it) } ?: ordered
            val snap = try {
                query.get(Source.SERVER).awaitResult()
            } catch (e: FirebaseFirestoreException) {
                rejected(e.setupReadReason())
                if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED || e.isRetryableOutboxError()) return null
                throw e
            }
            for (doc in snap.documents) {
                if (lastId?.let { doc.id <= it } == true) return reject(SetupReadReason.InvalidKey)
                lastId = doc.id
                if (!current(uid, sessionCurrent)) return reject(SetupReadReason.SessionChanged)
                val record = try {
                    readHeadRecord(doc, rejected)
                } catch (_: Exception) {
                    return null
                } ?: return null
                val kind = record.recordKey.substringBefore('-')
                val privateRecord = kind == "productCosts" || kind == "openingCosts" || kind == "productPhotos"
                if (kind == "carts" || privateRecord != (audience == "private")) {
                    return reject(SetupReadReason.WrongAudience)
                }
                val seeded = doc.get("recordedAtMillis") is Long || doc.getBoolean("legacyUnversioned") == true
                val head = SetupCatalogHead(record, seeded)
                if (consume == null) out += head else consume(head)
            }
            if (snap.documents.size < 200) break
        }
        return out
    }

    /**
     * live-sync-migrate copies Room metadata into public fields and encodes integers
     * as Firestore numbers. Check duplicate identities before removing their stamps.
     * Never infer missing business fields or convert arbitrary numeric values.
     */
    private fun normalizeMigrationFields(change: JSONObject, head: JSONObject, unversioned: Boolean) {
        val fields = change.getJSONObject("fields")
        val stamps = change.getJSONObject("stamps")
        val key = change.getString("recordKey")
        if (unversioned) {
            require(!head.has("recordedAtMillis") && stamps.length() == 0 && change.get("deleted") == false)
        }
        if (fields.has("id")) {
            require(fields.remove("id") == key.substringAfter('-'))
            if (!unversioned) stamps.getJSONObject("id").liveStamp()
            stamps.remove("id")
            if (unversioned) normalizeExportedCatalogFields(key.substringBefore('-'), fields)
        }
        if (fields.has("recordedAtMillis")) {
            val time = fields.remove("recordedAtMillis")
            require(if (unversioned) time == JSONObject.NULL else time == head.get("recordedAtMillis"))
            if (!unversioned) stamps.getJSONObject("recordedAtMillis").liveStamp()
            stamps.remove("recordedAtMillis")
        }
        for (name in listOf("position", "priceRupees", "threshold", "buyingPrice")) {
            val value = fields.opt(name)
            if (value is Long) fields.put(name, value.toString())
        }
    }

    /**
     * Some unversioned heads contain the original export inside the active generation.
     * Accept only complete source shapes so mixed fields cannot overwrite live values.
     * LiveRecordWire still validates the converted record before any Room writes.
     */
    private fun normalizeExportedCatalogFields(kind: String, fields: JSONObject) {
        when (kind) {
            "attributes" -> if (fields.has("category")) {
                fields.liveShape(setOf("category", "product", "name", "type", "required", "unit", "retired"))
                fields.put("owner", JSONObject().put("categoryId", fields.remove("category"))
                    .put("productId", fields.remove("product")))
            }
            "options" -> if (fields.has("definition")) {
                fields.liveShape(setOf("definition", "name", "retired"))
                fields.put("definitionId", fields.remove("definition"))
            }
            "models" -> if (fields.has("make")) {
                fields.liveShape(setOf("make", "name", "retired"))
                fields.put("makeId", fields.remove("make"))
            }
            "products" -> if (fields.has("details")) {
                fields.liveShape(setOf("sku", "price", "priceVersion", "priceOperationId", "details",
                    "locations", "threshold", "archived"))
                // The export's price revision is not a live edit stamp or a stock operation.
                val version = fields.remove("priceVersion")
                val operation = fields.remove("priceOperationId")
                require(version is Long && version >= 0 && operation is String)
                val price = fields.remove("price")
                require(price is Long)
                fields.put("priceRupees", price.toString())
                val encoded = fields.remove("details")
                require(encoded is String)
                val details = JSONObject(encoded)
                details.liveShape(setOf("version", "title", "description", "category", "fields",
                    "values", "history", "models"))
                // Product definitions belong to separate attribute heads. Never drop embedded ones.
                require(details.get("version") == 1 && details.getJSONArray("fields").length() == 0)
                val history = details.getJSONArray("history")
                for (index in 0 until history.length()) {
                    val item = history.getJSONObject(index)
                    item.liveShape(setOf("id", "definition", "value"))
                    item.put("definitionId", item.remove("definition"))
                }
                fields.put("title", details.get("title")).put("description", details.get("description"))
                    .put("fitments", details.getJSONArray("models"))
                    .put("categoryAttributes", JSONObject().put("categoryId", details.get("category"))
                        .put("attributes", details.getJSONObject("values"))
                        .put("historicalAttributes", history))
            }
        }
    }

    private fun readHeadRecord(document: DocumentSnapshot, rejected: (SetupReadReason) -> Unit): LiveRecord? {
        if (!document.liveServerConfirmed()) {
            rejected(SetupReadReason.Unverified)
            return null
        }
        val recordKey = document.get("recordKey") as? String
        if (recordKey == null || recordKey != document.id) {
            rejected(SetupReadReason.InvalidKey)
            return null
        }
        val json = JSONObject(requireNotNull(document.data))
        return try {
            val change = JSONObject().put("recordKey", recordKey)
            for (name in listOf("fields", "stamps", "deleted", "dependencies")) {
                change.put(name, json.get(name))
            }
            val unversioned = json.opt("legacyUnversioned") == true
            if (unversioned || json.opt("recordedAtMillis") is Long) {
                normalizeMigrationFields(change, json, unversioned)
            }
            LiveRecordWire.readRecord(change, allowUnversioned = unversioned)
        } catch (invalid: Exception) {
            // Reuse the wire validator only on failure to separate invalid identities
            // from other malformed fields without inspecting exception messages.
            val reason = try {
                requireLiveRecordKey(recordKey)
                when (invalid) {
                    is IllegalArgumentException, is org.json.JSONException -> SetupReadReason.InvalidWire
                    else -> SetupReadReason.Unknown
                }
            } catch (_: IllegalArgumentException) {
                SetupReadReason.InvalidKey
            }
            rejected(reason)
            null
        }
    }

    /** Reads every commit through the pinned audience revision, without gaps. */
    private suspend fun readCommits(
        base: DocumentReference, audience: String, target: Long,
        verified: VerifiedShop, uid: String, sessionCurrent: () -> Boolean,
        consume: ((LiveCommit) -> Unit)? = null,
    ): List<LiveCommit>? {
        val col = base.collection("${audience}Commits")
        val out = mutableListOf<LiveCommit>()
        var cursor = 0L
        while (cursor < target) {
            if (!current(uid, sessionCurrent)) return null
            val query = col.whereGreaterThan("revision", cursor)
                .whereLessThanOrEqualTo("revision", target).orderBy("revision").limit(50)
            val snap = try {
                query.get(Source.SERVER).awaitResult()
            } catch (e: FirebaseFirestoreException) {
                if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED ||
                    e.isRetryableOutboxError()) return null
                throw e
            }
            if (snap.documents.isEmpty()) break
            for (doc in snap.documents) {
                if (!current(uid, sessionCurrent)) return null
                val payload = JSONObject(requireNotNull(doc.data)).toString()
                val commit = try {
                    LiveRecordWire.read(payload)
                } catch (_: Exception) {
                    return null
                }
                if (doc.id.toLongOrNull() != commit.revision || commit.audience != audience ||
                    commit.datasetId != verified.datasetId || commit.epoch != verified.epoch) return null
                if (commit.revision != cursor + 1 || commit.revision > target) return null
                if (consume == null) out += commit else consume(commit)
                cursor = commit.revision
            }
            if (snap.documents.size < 50) break
        }
        return out.takeIf { cursor == target }
    }

    private suspend fun readBalances(
        datasetId: String, uid: String, sessionCurrent: () -> Boolean,
    ): Map<String, ConfirmedStockUpdate>? {
        if (!current(uid, sessionCurrent)) return null
        val snap = try {
            remoteShop.collection("stockBalances").get(Source.SERVER).awaitResult()
        } catch (e: FirebaseFirestoreException) {
            if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED ||
                e.isRetryableOutboxError()) return null
            throw e
        }
        val out = mutableMapOf<String, ConfirmedStockUpdate>()
        for (doc in snap.documents) {
            if (!current(uid, sessionCurrent)) return null
            val update = readBalanceDoc(doc) ?: continue
            if (update.datasetId != datasetId) continue
            out[update.productId] = update
        }
        return out
    }

    private suspend fun readSales(
        member: ShopMembership, canReadAll: Boolean, datasetId: String,
        uid: String, sessionCurrent: () -> Boolean,
    ): List<SetupRemoteSale>? {
        if (!current(uid, sessionCurrent)) return null
        val query = if (canReadAll) remoteShop.collection("sales")
            else remoteShop.collection("sales").whereEqualTo("actorUid", uid)
        val snap = try {
            query.get(Source.SERVER).awaitResult()
        } catch (e: FirebaseFirestoreException) {
            if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED ||
                e.isRetryableOutboxError()) return null
            throw e
        }
        val out = mutableListOf<SetupRemoteSale>()
        for (doc in snap.documents) {
            if (!current(uid, sessionCurrent)) return null
            if (doc.getString("datasetId") != datasetId || doc.getString("outcome") != "confirmed") continue
            val sale = readSaleDoc(doc) ?: return null
            if (!current(uid, sessionCurrent)) return null
            val verifiedSale = if (doc.contains("receipt")) {
                val attempt = try {
                    remoteShop.collection("stockCheckoutAttempts").document(doc.id).get(Source.SERVER).awaitResult()
                } catch (e: FirebaseFirestoreException) {
                    if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED || e.isRetryableOutboxError()) return null
                    throw e
                }
                if (!current(uid, sessionCurrent)) return null
                val payload = verifiedSetupSalePayload(doc, attempt, sale.payload)
                if (payload == null) {
                    Timber.w("step=sales outcome=failed reason=unverified_sale_origin")
                    return null
                }
                sale.copy(payload = payload)
            } else sale
            out += verifiedSale
        }
        out.sortBy { runCatching { JSONObject(it.payload).getLong("recordedAt") }.getOrDefault(0L) }
        return out
    }

    private suspend fun readOperations(
        datasetId: String, uid: String, sessionCurrent: () -> Boolean,
    ): Map<String, SetupRemoteOperation>? {
        if (!current(uid, sessionCurrent)) return null
        // stockOperations list is Admin-only in firestore.rules (unchanged);
        // this path is only ever used by Admins.
        val snap = try {
            remoteShop.collection("stockOperations").get(Source.SERVER).awaitResult()
        } catch (e: FirebaseFirestoreException) {
            if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED ||
                e.isRetryableOutboxError()) return null
            throw e
        }
        val out = mutableMapOf<String, SetupRemoteOperation>()
        for (doc in snap.documents) {
            if (!current(uid, sessionCurrent)) return null
            val op = readOperationDoc(doc) ?: continue
            if (op.datasetId != datasetId) continue
            out[doc.id] = op
        }
        return out
    }

    /** Outcome of the non-Admin by-ID head-operation fetch. */
    private sealed interface OwnHeadOperations {
        data class Verified(val operations: Map<String, SetupRemoteOperation>) : OwnHeadOperations
        data class Unavailable(val failure: SetupFailure, val detail: String) : OwnHeadOperations
    }

    /**
     * Non-Admin head evidence (#156 follow-up): for every balance whose latest
     * operation is not already accounted for by a readable sale, fetch that
     * exact `stockOperations/{operationId}` with the signed-in session. The
     * rules already permit that get for the actor holding the relevant stock
     * permission (receiveStock for arrivals, correctStock for corrections);
     * listing stays Admin-only and unchanged.
     *
     * A receipt joins the normal staging feed only when it verifies against
     * its head: confirmed arrival/correction, signed-in actor, verified
     * dataset, product, operation id, and the balance's revision and quantity
     * (resultRevision/resultBalance). This proves THIS head, not unreadable
     * earlier history — the coverage check after staging still decides
     * whether the baseline is provable.
     *
     * Denied/absent/unverifiable evidence fails closed with AdminRequired
     * (nothing is activated on a guess); retryable network failures surface
     * as Offline so the Admin-help path is not shown for a transient outage.
     */
    private suspend fun readOwnHeadOperations(
        member: ShopMembership,
        heads: Collection<ConfirmedStockUpdate>,
        sales: List<SetupRemoteSale>,
        datasetId: String,
        uid: String,
        sessionCurrent: () -> Boolean,
    ): OwnHeadOperations {
        // Heads already accounted for by a readable sale never reach the
        // operations collection (a sale's own receipt lives in `sales`, and
        // the coverage check accounts for it from the sales feed). Remaining
        // heads are fetched by operation ID below.
        val saleOperationIds = sales.map { saleIdOf(it.payload) }.toSet()
        val pending = heads
            .filter { it.operationId.isNotBlank() && it.operationId !in saleOperationIds }
            .distinctBy { it.operationId }
        if (pending.isEmpty()) return OwnHeadOperations.Verified(emptyMap())
        val operations = remoteShop.collection("stockOperations")
        val out = mutableMapOf<String, SetupRemoteOperation>()
        for (head in pending) {
            if (!current(uid, sessionCurrent)) {
                return OwnHeadOperations.Unavailable(SetupFailure.SessionChanged, "session")
            }
            val operationId = head.operationId
            val document = try {
                operations.document(operationId).get(Source.SERVER).awaitResult()
            } catch (e: FirebaseFirestoreException) {
                return when {
                    e.isRetryableOutboxError() ->
                        OwnHeadOperations.Unavailable(SetupFailure.Offline, e.code.name)
                    e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED ||
                        e.code == FirebaseFirestoreException.Code.NOT_FOUND ->
                        OwnHeadOperations.Unavailable(SetupFailure.AdminRequired, "denied:$operationId")
                    else -> OwnHeadOperations.Unavailable(
                        SetupFailure.LoadFailed, "fetch:$operationId:${e.code.name}")
                }
            }
            if (!document.exists() || document.metadata.isFromCache ||
                document.metadata.hasPendingWrites()) {
                return OwnHeadOperations.Unavailable(SetupFailure.AdminRequired, "absent:$operationId")
            }
            val op = readOperationDoc(document)
            val verified = op != null && op.datasetId == datasetId && op.actorUid == uid &&
                op.productId == head.productId &&
                document.getString("operationId") == operationId &&
                op.resultRevision == head.revision && op.resultBalance == head.quantity &&
                member.allows(
                    if (op.kind == "arrival") ShopPermission.ReceiveStock
                    else ShopPermission.CorrectStock)
            if (!verified) {
                return OwnHeadOperations.Unavailable(SetupFailure.AdminRequired, "unverified:$operationId")
            }
            out[operationId] = requireNotNull(op)
        }
        return OwnHeadOperations.Verified(out)
    }

    /**
     * Restore validation requires every numbered sale/cart to name its numbering
     * origin device, and numbers minted on the capture's own numbering origin to
     * be covered by `cart_sequence`. `applyConfirmedSale` inserts SaleRow without
     * an origin (the DAO then stamps the staged device). Patch from the verified
     * sale payload's `originDeviceId`, and raise the staged cart sequence to cover
     * any sale whose origin is the staged device.
     */
    private suspend fun fixupStagedSaleOrigins(staged: Shop, sales: List<SetupRemoteSale>) {
        val stagedDevice = staged.snapshot().localOriginDeviceId
        var maxStagedNumber = 0L
        for (sale in sales) {
            val payload = JSONObject(sale.payload)
            val origin = payload.optString("originDeviceId")
            val cartNumber = payload.optLong("cartNumber", 0)
            if (origin.isBlank() || cartNumber <= 0) {
                throw IllegalArgumentException("sale-origin-missing")
            }
            staged.retargetSaleOrigin(payload.getString("saleId"), origin)
            if (origin == stagedDevice && cartNumber > maxStagedNumber) maxStagedNumber = cartNumber
        }
        if (maxStagedNumber > 0) staged.raiseCartSequence(maxStagedNumber)
    }

    // --- Document parsers (mirrors of StockSync's private readers; kept in sync
    // with those by the emulator test, which exercises real Admin SDK docs). ---

    private fun readSaleDoc(document: DocumentSnapshot): SetupRemoteSale? {
        if (!document.exists() || document.getString("outcome") != "confirmed") return null
        if (document.contains("receipt") && document.get("receipt") !is Map<*, *>) return null
        val payload = document.checkoutReceiptPayload() ?: return null
        val datasetId = document.getString("datasetId") ?: return null
        if (JSONObject(payload).optString("saleId") != document.id ||
            document.getString("operationId") != document.id) return null
        val lines = readStockLinesDoc(document.get("stockLines"))
        if (lines.isEmpty()) return null
        val actorUid = document.getString("actorUid") ?: return null
        return SetupRemoteSale(datasetId, actorUid, payload, lines)
    }

    /**
     * The structured receipt is the only source of money, line details and stock.
     * Numbering metadata lives in payloadJson, whose hash is sealed by the
     * committed checkout attempt. Recheck that proof before importing only the
     * origin and optional recognized display label into the staged shop.
     */
    private fun verifiedSetupSalePayload(
        sale: DocumentSnapshot, attempt: DocumentSnapshot, structuredPayload: String,
    ): String? {
        if (!attempt.exists() || attempt.metadata.isFromCache || attempt.metadata.hasPendingWrites() ||
            sale.metadata.isFromCache || sale.metadata.hasPendingWrites()) return null
        val source = sale.getString("payloadJson") ?: return null
        if (attempt.getString("state") != "committed" ||
            attempt.getString("saleId") != sale.id ||
            attempt.getString("actorUid") != sale.getString("actorUid") ||
            attempt.getString("datasetId") != sale.getString("datasetId") ||
            attempt.getString("fingerprint") != LocalBackup.hash(source.toByteArray(Charsets.UTF_8)) ||
            attempt.get("lines") != sale.get("stockLines")) return null
        val original = runCatching { JSONObject(source) }.getOrNull() ?: return null
        val decoded = JSONObject(structuredPayload)
        val origin = original.opt("originDeviceId") as? String ?: return null
        if (!origin.matches(Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")) ||
            origin != attempt.getString("originDeviceId") ||
            original.opt("saleId") != sale.id ||
            original.opt("cartId") != decoded.opt("cartId") ||
            original.optLong("cartNumber", 0) != decoded.optLong("cartNumber", -1)) return null
        decoded.put("originDeviceId", origin)
        readDraftNumber(original, decoded.getString("cartId"))?.let { decoded.put("draftDisplay", it.receiptLabel()) }
        return decoded.toString()
    }

    private fun readOperationDoc(document: DocumentSnapshot): SetupRemoteOperation? {
        if (!document.exists() || document.getString("outcome") != "confirmed") return null
        val kind = document.getString("kind")?.takeIf { it in setOf("arrival", "correction") } ?: return null
        val payload = document.getString("payloadJson") ?: return null
        val productId = document.getString("productId") ?: return null
        val actorUid = document.getString("actorUid") ?: return null
        val datasetId = document.getString("datasetId") ?: return null
        val before = document.getLong("beforeBalance")?.takeIf { it >= 0 } ?: return null
        val after = document.getLong("resultBalance")?.takeIf { it >= 0 } ?: return null
        val resultRevision = document.getLong("resultRevision")?.takeIf { it >= 0 }
        return SetupRemoteOperation(datasetId, actorUid, kind, productId, payload, before, after, resultRevision)
    }

    private fun readStockLinesDoc(value: Any?): Map<String, Map<String, Any>> {
        val raw = value as? Map<*, *> ?: return emptyMap()
        return raw.mapNotNull { (productId, fields) ->
            val id = productId as? String ?: return@mapNotNull null
            val map = fields as? Map<*, *> ?: return@mapNotNull null
            val normalized = map.entries.mapNotNull { (key, item) ->
                val name = key as? String ?: return@mapNotNull null
                if (item is Number || (name == "allocationDesignationAfter" && item is String)) name to item
                else null
            }.toMap()
            if (normalized.keys.containsAll(setOf("quantity", "beforeBalance", "resultBalance", "resultRevision"))) {
                id to normalized
            } else null
        }.toMap()
    }

    private fun readBalanceDoc(document: DocumentSnapshot): ConfirmedStockUpdate? {
        if (!document.exists()) return null
        val dataset = document.getString("datasetId") ?: return null
        val quantity = document.getLong("onHand")?.takeIf { it >= 0 } ?: return null
        val revision = document.getLong("revision")?.takeIf { it >= 0 } ?: return null
        val operationId = document.getString("operationId") ?: return null
        val designationId = document.getString("allocationDesignationId")
        val allocated = document.getLong("allocatedQuantity")
        if ((designationId == null) != (allocated == null) ||
            (allocated != null && (allocated < 0 || allocated > quantity)) ||
            (allocated != null && allocated > 0 && designationId.isNullOrBlank())) return null
        return ConfirmedStockUpdate(dataset, document.id, quantity, revision, operationId, designationId, allocated)
    }
}

internal fun setupFailureFor(e: FirebaseFirestoreException): SetupFailure = when (e.code) {
    FirebaseFirestoreException.Code.PERMISSION_DENIED,
    FirebaseFirestoreException.Code.UNAUTHENTICATED,
    FirebaseFirestoreException.Code.NOT_FOUND -> SetupFailure.NoShopAccess
    FirebaseFirestoreException.Code.UNAVAILABLE,
    FirebaseFirestoreException.Code.DEADLINE_EXCEEDED,
    FirebaseFirestoreException.Code.INTERNAL -> SetupFailure.Offline
    else -> SetupFailure.LoadFailed
}
