package com.nadim.bikepart.sync

import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.sameGrantIdentity
import kotlinx.coroutines.CancellationException
import timber.log.Timber

/** Local primary forms may also edit prices. A secondary intent cannot
 * silently discard a price change; price mediation is a separate contract. */
internal data class PrimaryStockCommand(val intent: SecondaryStockIntent, val localUnitCostRupees: Long? = null,
    val sellingPriceRupees: Long? = null) {
    init {
        require(intent == intent.withoutCostStamp() && intent !is SecondaryStockIntent.Opening)
        require(localUnitCostRupees == null || localUnitCostRupees >= 0)
        require(sellingPriceRupees == null || sellingPriceRupees >= 0)
        if (intent !is SecondaryStockIntent.Arrival) require(localUnitCostRupees == null && sellingPriceRupees == null)
        if (intent is SecondaryStockIntent.Arrival && intent.unitCostRupees != null && localUnitCostRupees != null)
            require(intent.unitCostRupees == localUnitCostRupees)
    }
    val permission: ShopPermission get() = stockRequestPermission(intent.kind)

    fun secondaryIntent(member: ShopMembership): SecondaryStockIntent = when (intent) {
        is SecondaryStockIntent.Correction, is SecondaryStockIntent.Lifecycle -> intent
        is SecondaryStockIntent.Opening -> error("Use the complete opening form route")
        is SecondaryStockIntent.Arrival -> {
            if (sellingPriceRupees != null) throw PrimaryCheckoutFailure("secondary-stock-price-edit-separate")
            val cost = intent.unitCostRupees ?: localUnitCostRupees
            if (member.role != ShopRole.Admin && (intent.unitCostRupees != null || (localUnitCostRupees ?: 0L) > 0L))
                throw PrimaryCheckoutFailure("secondary-stock-cost-unavailable")
            intent.copy(unitCostRupees = cost.takeIf { member.role == ShopRole.Admin })
        }
    }
}

internal sealed interface PrimaryStockOutcome {
    /** Actual local Room commit, not necessarily a server acknowledgement. */
    data class LocalCommitted(val operationId: String) : PrimaryStockOutcome
    /** The secondary never independently mutates stock for this request. */
    data class Requested(val requestId: String, val state: String, val rejectionReason: String? = null) : PrimaryStockOutcome
}

/** UI-only, actor-bound request state; never expose signed raw payloads. */
internal data class PrimaryStockNotice(val requestId: String, val productId: String, val kind: String, val state: String,
    val rejectionReason: String? = null) {
    val canCancel get() = state in setOf("unsent", "pending")
}

/** One stock writer under the same verified grant as checkout. A failed
 * online status call is never interpreted as permission for an offline write. */
internal class PrimaryStockRouter(private val device: PrimaryCheckoutDeviceSigner?,
    private val onlineConnection: suspend () -> PrimaryCheckoutConnection?) {
    suspend fun submit(shop: Shop, command: PrimaryStockCommand, member: ShopMembership, access: ShopAccess.Status,
        networkValidated: Boolean, current: () -> Boolean): PrimaryStockOutcome {
        ensureCurrent(current)
        if (!member.allowsStockRequest(command.intent.kind) || access !in setOf(ShopAccess.Status.Verified, ShopAccess.Status.Offline))
            throw PrimaryCheckoutFailure("authority-denied")
        val signer = device ?: throw PrimaryCheckoutFailure("authority-device-not-enrolled")
        val pending = shop.secondaryStockRequest(command.intent.operationId)
        if (pending != null) {
            // This is recovery of an existing intent, not a new offline write.
            val expected = command.secondaryIntent(member)
            val stored = runCatching { SecondaryStockIntent.read(pending.payload).withoutCostStamp() }.getOrNull()
            if (pending.direction != "outgoing" || pending.actorUid != member.uid || pending.requesterUid != member.uid ||
                pending.installationId != signer.publicIdentity.installationId || pending.originInstallationId != pending.installationId ||
                pending.datasetId != shop.datasetId() || stored != expected || pending.executionPayloadSha256 != null ||
                pending.payloadSha256 != secondaryPayloadHash(pending.payload))
                throw PrimaryCheckoutFailure("authority-session-changed")
            ensureCurrent(current)
            return PrimaryStockOutcome.Requested(pending.requestId, pending.state, pending.rejectionReason)
        }
        val initial = shop.primaryLocalAuthority()
        suspend fun local(scope: PrimaryCheckoutScope): PrimaryStockOutcome.LocalCommitted {
            when (val intent = command.intent) {
                is SecondaryStockIntent.Arrival -> shop.receiveStockAsPrimary(scope, signer, member, intent.operationId,
                    intent.productId, intent.quantity.toString(), (command.localUnitCostRupees ?: intent.unitCostRupees ?: 0L).toString(),
                    command.sellingPriceRupees?.toString(), current)
                is SecondaryStockIntent.Correction -> shop.correctStockAsPrimary(scope, signer, member, intent.operationId,
                    intent.productId, intent.correctionKind, intent.quantity.toString(), intent.reason, intent.expectedBalance, current)
                is SecondaryStockIntent.Opening -> error("Use the complete opening form route")
                is SecondaryStockIntent.Lifecycle -> when (intent.kind) {
                    "archive" -> shop.archiveProductAsPrimary(scope, signer, member, intent.operationId, intent.productId, current)
                    "delete" -> shop.deleteProductAsPrimary(scope, signer, member, intent.operationId, intent.productId, current)
                    "restore" -> shop.restoreProductAsPrimary(scope, signer, member, intent.operationId, intent.productId, current)
                    else -> error("Unknown lifecycle")
                }
            }
            return PrimaryStockOutcome.LocalCommitted(command.intent.operationId)
        }
        if (!networkValidated) {
            val grant = initial ?: throw PrimaryCheckoutFailure("primary-stock-offline-secondary")
            if (grant.blocked || grant.drainState != "active" || grant.installationId != signer.publicIdentity.installationId || grant.datasetId != shop.datasetId())
                throw PrimaryCheckoutFailure("authority-not-ready")
            return local(grant.scope()).also { Timber.d("step=primary_stock_route outcome=offline_primary") }
        }
        if (access != ShopAccess.Status.Verified) throw PrimaryCheckoutFailure("authority-verification-pending")
        val connection = onlineConnection() ?: throw PrimaryCheckoutFailure("authority-not-ready")
        val scope = connection.client.scope
        if (connection.client.actorUid != member.uid || connection.device?.publicIdentity?.installationId != signer.publicIdentity.installationId ||
            scope.datasetId != shop.datasetId()) throw PrimaryCheckoutFailure("authority-session-changed")
        val status = connection.client.status()
        ensureCurrent(current)
        val fresh = shop.primaryLocalAuthority()
        if (!initial.sameGrantIdentity(fresh)) throw PrimaryCheckoutFailure("retry")
        ensureCurrent(current)
        if (fresh != null) {
            val confirmed = status.lastConfirmedSequence
            if (fresh.scope() != scope || status.primaryInstallationId != fresh.installationId || status.authorityEpoch != fresh.authorityEpoch ||
                status.state in setOf("retired", "recovery-required", "unconfigured") || confirmed == null || confirmed > fresh.lastLocalSequence) {
                shop.blockLocalPrimaryAuthority(fresh.scope(), fresh.authorityEpoch)
                throw PrimaryCheckoutFailure("authority-session-changed")
            }
            if (status.state == "draining") shop.markLocalPrimaryDraining(fresh.scope(), fresh.authorityEpoch, fresh.installationId)
            if (fresh.blocked || fresh.drainState != "active" || status.state != "active" || fresh.installationId != signer.publicIdentity.installationId)
                throw PrimaryCheckoutFailure("authority-not-ready")
            if (confirmed < fresh.lastConfirmedSequence) throw PrimaryCheckoutFailure("retry")
            return local(scope).also { Timber.d("step=primary_stock_route outcome=online_primary") }
        }
        if (status.state != "active" || status.primaryInstallationId == signer.publicIdentity.installationId)
            throw PrimaryCheckoutFailure("authority-not-ready")
        val requests = connection.stockRequests ?: throw PrimaryCheckoutFailure("authority-not-ready")
        val intent = command.secondaryIntent(member)
        val captured = shop.captureSecondaryStockRequest(scope, status, signer, member, intent, current)
        val result = try {
            shop.submitSecondaryStockRequest(captured.requestId, requests, signer, member, current)
        } catch (failure: PrimaryCheckoutFailure) {
            ensureCurrent(current)
            requireNotNull(shop.secondaryStockRequest(captured.requestId))
        }
        ensureCurrent(current)
        Timber.d("step=primary_stock_route outcome=secondary_request")
        return PrimaryStockOutcome.Requested(result.requestId, result.state, result.rejectionReason)
    }

    private fun ensureCurrent(current: () -> Boolean) {
        if (!current()) throw CancellationException("Primary stock session changed")
    }
}
