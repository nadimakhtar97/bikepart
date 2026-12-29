package com.nadim.bikepart.sync

import com.nadim.bikepart.shop.PrimaryLocalAuthorityRow
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.sameGrantIdentity
import com.nadim.bikepart.shop.SecondaryCheckoutRequestRow
import com.nadim.bikepart.shop.SecondaryStockRequestRow
import kotlinx.coroutines.CancellationException
import timber.log.Timber

/** One bounded foreground/background pass. The caller serializes passes for
 * the active Room generation and supplies a current verified membership.
 * Never manufacture a local grant or re-sign an older actor's operation. */
internal data class PrimaryCheckoutDrain(
    val state: String,
    val retry: Boolean = false,
    val blockedReason: String? = null,
    val catchUp: Boolean = false,
)

internal fun interface PrimaryCheckoutDrainRunner {
    suspend fun drainOnce(shop: Shop, current: () -> Boolean): PrimaryCheckoutDrain
}

internal class PrimaryCheckoutProcessor(
    private val client: PrimaryCheckoutClient,
    private val requests: SecondaryCheckoutClient,
    private val device: PrimaryCheckoutDeviceSigner?,
    private val member: ShopMembership,
    private val stockRequests: SecondaryStockRequestClient? = null,
) : PrimaryCheckoutDrainRunner {
    private val scope = client.scope
    private val installationId get() = device?.publicIdentity?.installationId

    init {
        require(client.actorUid == member.uid && requests.actorUid == member.uid &&
            requests.scope == scope && member.role != ShopRole.PendingApproval &&
            (stockRequests == null || stockRequests.scope == scope && stockRequests.actorUid == member.uid))
    }

    /**
     * Reachable primary processes requests automatically; a secondary pass
     * can submit/recover its own intent but never exercises stock authority.
     */
    override suspend fun drainOnce(shop: Shop, current: () -> Boolean): PrimaryCheckoutDrain {
        ensureCurrent(current)
        check(shop.datasetId() == scope.datasetId)
        val initialLocal = shop.primaryLocalAuthority()
        val status = client.status()
        ensureCurrent(current)
        val local = shop.primaryLocalAuthority()
        if (!initialLocal.sameGrantIdentity(local)) return PrimaryCheckoutDrain("retry", retry = true)
        ensureCurrent(current)
        if (local != null) {
            val confirmed = status.lastConfirmedSequence
            if (status.state == "retired" && local.drainState == "sealed" && local.scope() == scope &&
                status.primaryInstallationId == local.installationId && status.authorityEpoch == local.authorityEpoch &&
                confirmed == local.lastConfirmedSequence) {
                shop.blockLocalPrimaryAuthority(local.scope(), local.authorityEpoch)
                return PrimaryCheckoutDrain("retired")
            }
            // A verified scope/epoch/installation replacement or impossible
            // cursor permanently invalidates this local authority. A transport
            // exception above never changes the local grant.
            if (local.scope() != scope || status.primaryInstallationId != local.installationId ||
                status.authorityEpoch != local.authorityEpoch || status.state in setOf("retired", "recovery-required", "unconfigured") ||
                confirmed == null || confirmed > local.lastLocalSequence) {
                shop.blockLocalPrimaryAuthority(local.scope(), local.authorityEpoch)
                Timber.w("step=primary_drain outcome=blocked reason=authority_changed")
                return PrimaryCheckoutDrain("blocked", blockedReason = "authority-changed")
            }
            if (local.blocked || installationId != local.installationId || status.state !in setOf("active", "draining"))
                return PrimaryCheckoutDrain("blocked", blockedReason = "authority-not-ready")
            if (status.state == "draining") {
                if (!shop.markLocalPrimaryDraining(scope, local.authorityEpoch, local.installationId))
                    return PrimaryCheckoutDrain("blocked", blockedReason = "authority-not-ready")
            } else if (local.drainState != "active") return PrimaryCheckoutDrain("retry", retry = true)
            // The server response may precede an acknowledgement from a
            // concurrent publication. Retry rather than retiring a valid grant.
            if (confirmed < local.lastConfirmedSequence) {
                Timber.d("step=primary_drain outcome=retry reason=stale_status")
                return PrimaryCheckoutDrain("retry", retry = true)
            }
            val grant = requireNotNull(shop.primaryLocalAuthority())
            if (!local.sameGrantIdentity(grant)) return PrimaryCheckoutDrain("retry", retry = true)
            val signer = requireNotNull(device)
            if (status.state == "draining") {
                if (grant.drainState != "sealed") {
                    val drained = drainPrimary(shop, grant, signer, current)
                    if (drained.retry || drained.blockedReason != null) return drained.copy(state = "draining")
                }
                return finishDraining(shop, signer, current)
            }
            return drainPrimary(shop, grant, signer, current)
        }
        // A selected replacement without its local grant is read-only until
        // the verified full baseline is available and activation succeeds.
        val replacement = (status.authorityEpoch ?: 0L) > 1L
        val canRead = status.state == "active" && (status.primaryInstallationId != installationId || replacement) ||
            status.state == "draining" && status.primaryInstallationId != installationId ||
            status.state == "preparing" && replacement
        if (!canRead) return PrimaryCheckoutDrain("not-ready", blockedReason = "authority-not-ready")
        return drainFollower(shop, status, current)
    }

    private suspend fun finishDraining(shop: Shop, signer: PrimaryCheckoutDeviceSigner, current: () -> Boolean): PrimaryCheckoutDrain {
        if (!member.allows(ShopPermission.Checkout)) return PrimaryCheckoutDrain("draining", blockedReason = "checkout-permission-required")
        return try {
            val challenge = client.beginSeal(signer)
            ensureCurrent(current)
            if (!shop.sealLocalPrimaryAuthority(challenge, current))
                return PrimaryCheckoutDrain("draining", retry = true, blockedReason = "local-drain-pending", catchUp = true)
            // A lost server response must not clear the durable local seal.
            client.finishSeal(signer, challenge)
            ensureCurrent(current)
            shop.blockLocalPrimaryAuthority(challenge.scope, challenge.authorityEpoch)
            PrimaryCheckoutDrain("retired")
        } catch (failure: PrimaryCheckoutFailure) {
            if (failure.reason == "authority-drain-pending") PrimaryCheckoutDrain("draining", retry = true,
                blockedReason = failure.reason, catchUp = true) else throw failure
        }
    }

    private fun canProcessStock(kind: String): Boolean = member.allowsStockRequest(kind)

    private fun canProcessStock(row: SecondaryStockRequestRow): Boolean = canProcessStock(row.kind) &&
        (member.role == ShopRole.Admin || SecondaryStockIntent.read(row.payload).privateUnitCost() == null)

    // A selected checkout user executes only durable, server-claimed requests.
    // The requester, not the executor, owns the stock permission.
    private fun canProcessDelegatedStock(kind: String): Boolean =
        member.allows(ShopPermission.Checkout) && (kind in setOf("arrival", "correction", "opening") || kind in catalogLifecycleRequestKinds)

    private suspend fun drainPrimary(shop: Shop, grant: PrimaryLocalAuthorityRow,
        signer: PrimaryCheckoutDeviceSigner, current: () -> Boolean): PrimaryCheckoutDrain {
        var journalBudget = 20
        var blocked: String? = null
        suspend fun publishFirst(): Boolean {
            while (true) {
                ensureCurrent(current)
                val row = shop.pendingPrimaryLedger(1).singleOrNull() ?: return true
                if (row.actorUid != member.uid) {
                    blocked = "original-actor-required"
                    return false
                }
                if (journalBudget == 0) return false
                check(shop.publishNextPrimaryStock(scope, client, current))
                journalBudget--
            }
        }
        if (!publishFirst()) return PrimaryCheckoutDrain("primary", retry = blocked == null, blockedReason = blocked, catchUp = blocked == null)
        if (!member.allows(ShopPermission.Checkout)) return PrimaryCheckoutDrain("primary")
        val epoch = grant.authorityEpoch
        val local = shop.pendingActorSecondaryCheckoutRequests("incoming", scope, epoch, grant.installationId, member.uid)
        suspend fun complete(row: SecondaryCheckoutRequestRow): Boolean {
            ensureCurrent(current)
            val finished = when (row.state) {
                "claimed" -> shop.executeClaimedSecondaryCheckout(row.requestId, scope, signer, member, current)
                else -> row
            }
            if (!publishFirst()) return false
            if (finished.state == "local-rejected") {
                shop.publishPrimaryCheckoutRejection(finished.requestId, requests, signer, member, current)
            }
            return true
        }
        // Recover existing durable claims before asking the server for more.
        for (row in local) if (!complete(row))
            return PrimaryCheckoutDrain("primary", retry = blocked == null, blockedReason = blocked, catchUp = blocked == null)
        val stock = stockRequests
        val localStock = if (stock == null) emptyList() else shop.pendingActorSecondaryStockRequests("incoming", scope,
            epoch, grant.installationId, member.uid)
        suspend fun completeStock(row: SecondaryStockRequestRow): Boolean {
            ensureCurrent(current)
            if (!canProcessDelegatedStock(row.kind)) {
                blocked = "stock-permission-required"
                return true
            }
            val finished = if (row.state == "claimed")
                shop.executeClaimedSecondaryStockRequest(row.requestId, scope, signer, member, current) else row
            if (!publishFirst()) return false
            if (finished.state == "local-rejected") shop.publishPrimaryStockRejection(finished.requestId,
                requireNotNull(stock), signer, member, current)
            return true
        }
        // Durable claims (both checkout and stock) take precedence over new work.
        for (row in localStock) if (!completeStock(row))
            return PrimaryCheckoutDrain("primary", retry = blocked == null, blockedReason = blocked, catchUp = blocked == null)
        if (local.size == 20 || localStock.size == 20) return PrimaryCheckoutDrain("primary", retry = blocked == null,
            blockedReason = blocked, catchUp = blocked == null)
        val queue = requests.list(signer, epoch)
        val stockQueue = stock?.list(signer, epoch).orEmpty()
        suspend fun completeCheckoutRequest(request: SecondaryCheckoutSummary): Boolean {
            ensureCurrent(current)
            val existing = shop.secondaryCheckoutRequest(request.requestId)
            if (existing != null && existing.actorUid != member.uid) {
                blocked = "original-actor-required"
                return true
            }
            val claimed = try {
                shop.claimSecondaryCheckoutRequest(request, requests, signer, member, current)
            } catch (error: PrimaryCheckoutFailure) {
                // Revocation cancels only unclaimed work; never release an uncertain claim.
                if (error.reason == "request-permission-revoked") return true
                if (error.reason !in setOf("authority-denied", "authority-session-changed")) throw error
                blocked = "request-unavailable"
                return true
            }
            return complete(claimed)
        }
        suspend fun completeStockRequest(request: SecondaryStockSummary): Boolean {
            ensureCurrent(current)
            val existing = shop.secondaryStockRequest(request.requestId)
            if (existing != null && existing.actorUid != member.uid) {
                blocked = "original-actor-required"
                return true
            }
            if (!canProcessDelegatedStock(request.kind)) {
                blocked = "stock-permission-required"
                return true
            }
            val claimed = try {
                shop.claimSecondaryStockRequest(request, requireNotNull(stock), signer, member, current)
            } catch (error: PrimaryCheckoutFailure) {
                if (error.reason == "request-permission-revoked") return true
                if (error.reason !in setOf("authority-denied", "authority-session-changed")) throw error
                blocked = "stock-request-unavailable"
                return true
            }
            return completeStock(claimed)
        }
        // Interleave new work so a constant checkout queue cannot starve stock.
        // All actual mutations still share one ordered journal and its budget.
        for (index in 0 until maxOf(queue.size, stockQueue.size)) {
            if (index < queue.size) {
                if (journalBudget == 0) return PrimaryCheckoutDrain("primary", retry = true, blockedReason = blocked, catchUp = true)
                if (!completeCheckoutRequest(queue[index])) return PrimaryCheckoutDrain("primary", retry = blocked == null,
                    blockedReason = blocked, catchUp = blocked == null)
            }
            if (index < stockQueue.size) {
                if (journalBudget == 0) return PrimaryCheckoutDrain("primary", retry = true, blockedReason = blocked, catchUp = true)
                if (!completeStockRequest(stockQueue[index])) return PrimaryCheckoutDrain("primary", retry = blocked == null,
                    blockedReason = blocked, catchUp = blocked == null)
            }
        }
        Timber.d("step=primary_drain outcome=processed")
        val more = (queue.size == 20 || stockQueue.size == 20) && blocked == null
        return PrimaryCheckoutDrain("primary", retry = more, blockedReason = blocked, catchUp = more)
    }

    private suspend fun drainFollower(shop: Shop, status: PrimaryAuthorityStatus, current: () -> Boolean): PrimaryCheckoutDrain {
        val epoch = requireNotNull(status.authorityEpoch)
        shop.rebindPrimaryFollower(scope, status, member, current)
        val submitCurrent = status.state == "active" && status.primaryInstallationId != installationId
        var retry = false
        var checkoutPending = false
        var blocked: String? = null
        var catchUp = false
        val signer = device
        if (signer != null && member.allows(ShopPermission.Checkout)) {
            val old = shop.pendingHistoricalCheckoutRequests(scope, epoch, signer.publicIdentity.installationId, member)
            for (row in old) {
                ensureCurrent(current)
                try {
                    val result = shop.recoverHistoricalCheckoutRequest(row.requestId, epoch, requests, signer, member, current)
                    when {
                        result.state == "confirmed" -> shop.applyConfirmedSecondaryReceipt(result.requestId, scope, signer, member, epoch, current)
                        result.state == "rejected" && result.rejectionReason == "cart-already-sold" ->
                            shop.closeSecondaryAlreadySoldCart(result.requestId, scope, signer, member, current)
                        result.state in setOf("unsent","submit-pending","pending","claimed") -> checkoutPending = true
                    }
                } catch (failure: PrimaryCheckoutFailure) {
                    checkoutPending = true
                    blocked = "historical-request-review"
                }
            }
            if (old.size == 20) checkoutPending = true
        }
        if ((submitCurrent || status.state == "draining") && signer != null && member.allows(ShopPermission.Checkout)) {
            val local = shop.pendingActorSecondaryCheckoutRequests("outgoing", scope, epoch,
                signer.publicIdentity.installationId, member.uid)
            for (row in local) {
                ensureCurrent(current)
                val result = if (submitCurrent) shop.refreshSecondaryCheckoutRequest(row.requestId, requests, signer, member, current)
                else shop.recoverHistoricalCheckoutRequest(row.requestId, epoch, requests, signer, member, current, drainingCurrent = true)
                when {
                    result.state == "confirmed" -> shop.applyConfirmedSecondaryReceipt(result.requestId, scope, signer, member, sessionCurrent = current)
                    result.state == "rejected" && result.rejectionReason == "cart-already-sold" ->
                        shop.closeSecondaryAlreadySoldCart(result.requestId, scope, signer, member, current)
                    result.state in setOf("unsent", "submit-pending", "pending", "claimed") -> checkoutPending = true
                }
            }
            if (local.size == 20) checkoutPending = true
        }
        retry = checkoutPending
        val stock = stockRequests
        if (stock != null && signer != null) {
            val old = shop.pendingHistoricalStockRequests(scope, epoch, signer.publicIdentity.installationId, member)
            for (row in old) {
                ensureCurrent(current)
                if (!canProcessStock(row)) { blocked = "stock-permission-required"; continue }
                try {
                    val result = shop.recoverHistoricalStockRequest(row.requestId, epoch, stock, signer, member, current)
                    if (result.state in setOf("unsent","submit-pending","pending","claimed")) retry = true
                } catch (failure: PrimaryCheckoutFailure) {
                    retry = true
                    blocked = "historical-request-review"
                }
            }
            if (old.size == 20) retry = true
        }
        if ((submitCurrent || status.state == "draining") && stock != null && signer != null) {
            val local = shop.pendingActorSecondaryStockRequests("outgoing", scope, epoch, signer.publicIdentity.installationId, member.uid)
            for (row in local) {
                ensureCurrent(current)
                if (!canProcessStock(row)) {
                    blocked = "stock-permission-required"
                    continue
                }
                val result = if (submitCurrent) shop.refreshSecondaryStockRequest(row.requestId, stock, signer, member, current)
                else shop.recoverHistoricalStockRequest(row.requestId, epoch, stock, signer, member, current, drainingCurrent = true)
                if (result.state in setOf("unsent", "submit-pending", "pending", "claimed")) retry = true
            }
            if (local.size == 20 && blocked == null) retry = true
        }
        // Stock projection is independent of history visibility. One page per
        // pass is bounded even for a 50k-SKU shop; durable progress resumes.
        ensureCurrent(current)
        val snapshot = shop.primaryStockSnapshotProgress(scope, epoch)
        if (snapshot?.finished == false || (snapshot == null && shop.primaryProjectionSequence(scope, epoch) == 0L)) {
            val page = client.stockSnapshotPage(epoch, snapshot?.snapshotSequence, snapshot?.lastProductId)
            val progress = shop.applyPrimaryStockSnapshotPage(page, current)
            catchUp = !progress.finished || page.lastConfirmedSequence > page.snapshotSequence
        } else {
            val after = shop.primaryProjectionSequence(scope, epoch)
            val page = client.projectionPage(epoch, after)
            val next = shop.applyPrimaryProjectionPage(page, current)
            catchUp = next < page.lastConfirmedSequence
        }
        // Settle checkout requests first. A still-frozen cart can otherwise
        // block the entire immutable history page and must not be closed by it.
        if (!checkoutPending && !catchUp) {
            ensureCurrent(current)
            val after = shop.primaryHistorySequence(scope, epoch, member)
            val audience = primaryHistoryAudience(member)
            val page = client.historyPage(epoch, after, if (after == 0L) null else audience)
            val next = shop.applyPrimaryHistoryPage(page, member, current)
            catchUp = next < page.lastConfirmedSequence
        }
        Timber.d("step=primary_follower_drain outcome=processed")
        return PrimaryCheckoutDrain("follower", retry = retry || catchUp, blockedReason = blocked, catchUp = catchUp)
    }

    private fun ensureCurrent(current: () -> Boolean) {
        if (!current()) throw CancellationException("Primary checkout session changed")
    }
}
