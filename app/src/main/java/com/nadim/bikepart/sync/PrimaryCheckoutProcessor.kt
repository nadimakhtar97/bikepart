package com.nadim.bikepart.sync

import com.nadim.bikepart.shop.PrimaryLocalAuthorityRow
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.sameGrantIdentity
import com.nadim.bikepart.shop.SecondaryCheckoutRequestRow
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
) : PrimaryCheckoutDrainRunner {
    private val scope = client.scope
    private val installationId get() = device?.publicIdentity?.installationId

    init {
        require(client.actorUid == member.uid && requests.actorUid == member.uid &&
            requests.scope == scope && member.role != ShopRole.PendingApproval)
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
            if (local.blocked || installationId != local.installationId || status.state != "active")
                return PrimaryCheckoutDrain("blocked", blockedReason = "authority-not-ready")
            // The server response may precede an acknowledgement from a
            // concurrent publication. Retry rather than retiring a valid grant.
            if (confirmed < local.lastConfirmedSequence) {
                Timber.d("step=primary_drain outcome=retry reason=stale_status")
                return PrimaryCheckoutDrain("retry", retry = true)
            }
            return drainPrimary(shop, local, requireNotNull(device), current)
        }
        // Do not treat a selected installation that lacks its verified Room
        // baseline as a secondary. Explicit activation/recovery is required.
        if (status.state != "active" || status.primaryInstallationId == installationId)
            return PrimaryCheckoutDrain("not-ready", blockedReason = "authority-not-ready")
        return drainFollower(shop, requireNotNull(status.authorityEpoch), current)
    }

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
        if (local.size == 20) return PrimaryCheckoutDrain("primary", retry = true, catchUp = true)
        val queue = requests.list(signer, epoch)
        for (request in queue) {
            ensureCurrent(current)
            if (journalBudget == 0) return PrimaryCheckoutDrain("primary", retry = true, blockedReason = blocked, catchUp = true)
            val existing = shop.secondaryCheckoutRequest(request.requestId)
            if (existing != null && existing.actorUid != member.uid) {
                blocked = "original-actor-required"
                continue
            }
            val claimed = try {
                shop.claimSecondaryCheckoutRequest(request, requests, signer, member, current)
            } catch (error: PrimaryCheckoutFailure) {
                // A revoked cashier or a concurrently cancelled still-pending
                // request cannot be claimed. A claimed local result is never
                // discarded; the server will resolve/retire these separately.
                if (error.reason == "request-permission-revoked") continue
                if (error.reason !in setOf("authority-denied", "authority-session-changed")) throw error
                blocked = "request-unavailable"
                continue
            }
            if (!complete(claimed)) return PrimaryCheckoutDrain("primary", retry = blocked == null, blockedReason = blocked, catchUp = blocked == null)
        }
        Timber.d("step=primary_drain outcome=processed")
        return PrimaryCheckoutDrain("primary", retry = queue.size == 20 && blocked == null, blockedReason = blocked, catchUp = queue.size == 20 && blocked == null)
    }

    private suspend fun drainFollower(shop: Shop, epoch: Long, current: () -> Boolean): PrimaryCheckoutDrain {
        var retry = false
        var catchUp = false
        val signer = device
        if (signer != null && member.allows(ShopPermission.Checkout)) {
            val local = shop.pendingActorSecondaryCheckoutRequests("outgoing", scope, epoch,
                signer.publicIdentity.installationId, member.uid)
            for (row in local) {
                ensureCurrent(current)
                val result = shop.refreshSecondaryCheckoutRequest(row.requestId, requests, signer, member, current)
                when {
                    result.state == "confirmed" -> shop.applyConfirmedSecondaryReceipt(result.requestId, scope, signer, member, current)
                    result.state == "rejected" && result.rejectionReason == "cart-already-sold" ->
                        shop.closeSecondaryAlreadySoldCart(result.requestId, scope, signer, member, current)
                    result.state in setOf("unsent", "submit-pending", "pending", "claimed") -> retry = true
                }
            }
            if (local.size == 20) retry = true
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
        if (!retry && !catchUp) {
            ensureCurrent(current)
            val after = shop.primaryHistorySequence(scope, epoch, member)
            val audience = primaryHistoryAudience(member)
            val page = client.historyPage(epoch, after, if (after == 0L) null else audience)
            val next = shop.applyPrimaryHistoryPage(page, member, current)
            catchUp = next < page.lastConfirmedSequence
        }
        Timber.d("step=primary_follower_drain outcome=processed")
        return PrimaryCheckoutDrain("follower", retry = retry || catchUp, catchUp = catchUp)
    }

    private fun ensureCurrent(current: () -> Boolean) {
        if (!current()) throw CancellationException("Primary checkout session changed")
    }
}
