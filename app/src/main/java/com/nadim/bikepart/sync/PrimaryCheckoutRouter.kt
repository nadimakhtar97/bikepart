package com.nadim.bikepart.sync

import com.nadim.bikepart.shop.Sale
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.sameGrantIdentity
import java.util.UUID
import kotlinx.coroutines.CancellationException
import timber.log.Timber

/** Explicitly separate a completed sale from a durable request. Neither a
 * network reply nor a pending request alone is a receipt. */
internal sealed interface PrimaryCheckoutOutcome {
    data class Confirmed(val sale: Sale, val freshlyCommitted: Boolean) : PrimaryCheckoutOutcome
    data class Pending(val requestId: String, val cartId: String, val state: String) : PrimaryCheckoutOutcome
}

/** Small UI-only projection. Never expose signed payloads or another cashier's data. */
internal data class PrimaryCheckoutNotice(
    val requestId: String, val cartId: String, val state: String, val rejectionReason: String? = null,
) {
    val frozen: Boolean get() = state in setOf("unsent", "submit-pending", "pending", "claimed", "confirmed", "applied") ||
        (state == "rejected" && rejectionReason in setOf("cart-already-sold", "primary-lost-review"))
    val canCancel: Boolean get() = state in setOf("unsent", "pending")
}

internal data class PrimaryCheckoutConnection(
    val client: PrimaryCheckoutClient,
    val requests: SecondaryCheckoutClient,
    val device: PrimaryCheckoutDeviceSigner?,
    val stockRequests: SecondaryStockRequestClient? = null,
) {
    init { require(client.scope == requests.scope && client.actorUid == requests.actorUid &&
        (stockRequests == null || stockRequests.scope == client.scope && stockRequests.actorUid == client.actorUid)) }
    fun processor(member: ShopMembership) = PrimaryCheckoutProcessor(client, requests, device, member, stockRequests)
}

/** The shared shop has no legacy fallback. Selection is a device property,
 * authorization belongs to the current cashier, and a validated network
 * failure never turns an online attempt into a new offline sale. */
internal class PrimaryCheckoutRouter(
    private val device: PrimaryCheckoutDeviceSigner?,
    private val onlineConnection: suspend () -> PrimaryCheckoutConnection?,
) {
    suspend fun checkout(shop: Shop, cartId: String, expectedVersion: Long, cash: String,
        member: ShopMembership, access: ShopAccess.Status, networkValidated: Boolean,
        current: () -> Boolean): PrimaryCheckoutOutcome {
        ensureCurrent(current)
        if (!member.allows(ShopPermission.Checkout) || access !in setOf(ShopAccess.Status.Verified, ShopAccess.Status.Offline))
            throw PrimaryCheckoutFailure("authority-denied")
        shop.assertCartCheckoutOrigin(cartId)
        val prior = shop.receipt(cartId)
        if (prior != null) {
            val owned = shop.primaryCheckoutReceiptForActor(cartId, member.uid)
                ?: throw PrimaryCheckoutFailure("cart-already-sold")
            ensureCurrent(current)
            return PrimaryCheckoutOutcome.Confirmed(owned, false)
        }
        // A previously captured intent survives connectivity loss. Reusing it
        // is read/recovery only; it never creates another local transaction.
        val pending = shop.pendingPrimaryCheckoutForCart(cartId, member.uid)
        if (pending != null) {
            if (device?.publicIdentity?.installationId != pending.installationId ||
                pending.datasetId != shop.datasetId()) throw PrimaryCheckoutFailure("authority-session-changed")
            ensureCurrent(current)
            return PrimaryCheckoutOutcome.Pending(pending.requestId, cartId, pending.state)
        }
        val initialLocal = shop.primaryLocalAuthority()
        val signer = device ?: throw PrimaryCheckoutFailure("authority-device-not-enrolled")
        if (!networkValidated) {
            val local = initialLocal
            if (local == null) throw PrimaryCheckoutFailure("primary-offline-secondary")
            if (local.blocked || local.drainState != "active" || local.installationId != signer.publicIdentity.installationId ||
                local.datasetId != shop.datasetId()) throw PrimaryCheckoutFailure("authority-not-ready")
            val outcome = shop.checkoutAsPrimaryOutcome(local.scope(), signer, member, cartId, expectedVersion, cash, current)
            Timber.d("step=primary_checkout_route outcome=offline_primary")
            return outcome
        }
        if (access != ShopAccess.Status.Verified) throw PrimaryCheckoutFailure("authority-verification-pending")
        val connection = onlineConnection() ?: throw PrimaryCheckoutFailure("authority-not-ready")
        val scope = connection.client.scope
        if (connection.client.actorUid != member.uid || connection.device?.publicIdentity?.installationId != signer.publicIdentity.installationId ||
            scope.datasetId != shop.datasetId()) throw PrimaryCheckoutFailure("authority-session-changed")
        val status = connection.client.status()
        ensureCurrent(current)
        val local = shop.primaryLocalAuthority()
        // Compare with a fresh local high-water mark, but never invalidate a
        // different grant using a response captured during its replacement.
        if (!initialLocal.sameGrantIdentity(local)) throw PrimaryCheckoutFailure("retry")
        ensureCurrent(current)
        if (local != null) {
            val confirmed = status.lastConfirmedSequence
            if (local.scope() != scope || status.primaryInstallationId != local.installationId ||
                status.authorityEpoch != local.authorityEpoch || status.state in setOf("retired", "recovery-required", "unconfigured") ||
                confirmed == null || confirmed > local.lastLocalSequence) {
                shop.blockLocalPrimaryAuthority(local.scope(), local.authorityEpoch)
                throw PrimaryCheckoutFailure("authority-session-changed")
            }
            if (status.state == "draining") shop.markLocalPrimaryDraining(local.scope(), local.authorityEpoch, local.installationId)
            if (local.blocked || local.drainState != "active" || status.state != "active" || local.installationId != signer.publicIdentity.installationId)
                throw PrimaryCheckoutFailure("authority-not-ready")
            if (confirmed < local.lastConfirmedSequence) {
                Timber.d("step=primary_checkout_route outcome=retry reason=stale_status")
                throw PrimaryCheckoutFailure("retry")
            }
            val outcome = shop.checkoutAsPrimaryOutcome(scope, signer, member, cartId, expectedVersion, cash, current)
            Timber.d("step=primary_checkout_route outcome=online_primary")
            return outcome
        }
        if (status.state != "active" || status.primaryInstallationId == signer.publicIdentity.installationId)
            throw PrimaryCheckoutFailure("authority-not-ready")
        val request = shop.captureSecondaryCheckoutRequest(scope, status, signer, member, UUID.randomUUID().toString(),
            cartId, expectedVersion, cash, current)
        // Capture and freeze before any send. Uncertain transport leaves the
        // original row in submit-pending; worker retries that exact identity.
        val result = try {
            shop.submitSecondaryCheckoutRequest(request.requestId, connection.requests, signer, member, current)
        } catch (failure: PrimaryCheckoutFailure) {
            ensureCurrent(current)
            requireNotNull(shop.secondaryCheckoutRequest(request.requestId))
        }
        ensureCurrent(current)
        Timber.d("step=primary_checkout_route outcome=secondary_request")
        return PrimaryCheckoutOutcome.Pending(result.requestId, result.cartId, result.state)
    }

    private fun ensureCurrent(current: () -> Boolean) {
        if (!current()) throw CancellationException("Primary checkout session changed")
    }
}
