package com.nadim.bikepart.sync

import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.sameGrantIdentity
import kotlinx.coroutines.CancellationException

/** Direct catalog stock changes use the exact same authority boundary as
 * checkout. An unreachable server must never be treated as offline proof. */
internal class PrimaryCatalogRouter(
    private val device: PrimaryCheckoutDeviceSigner?,
    private val onlineConnection: suspend () -> PrimaryCheckoutConnection?,
) {
    suspend fun <T> execute(shop: Shop, member: ShopMembership, access: ShopAccess.Status,
        networkValidated: Boolean, current: () -> Boolean,
        action: suspend (PrimaryCheckoutScope, PrimaryCheckoutDeviceSigner, () -> Boolean) -> T): T {
        fun ensureCurrent() { if (!current()) throw CancellationException("Catalog authority session changed") }
        ensureCurrent()
        if (!member.allows(ShopPermission.EditProducts) || access !in setOf(ShopAccess.Status.Verified, ShopAccess.Status.Offline))
            throw PrimaryCheckoutFailure("authority-denied")
        val signer = device ?: throw PrimaryCheckoutFailure("authority-device-not-enrolled")
        val initial = shop.primaryLocalAuthority()
        if (!networkValidated) {
            val grant = initial ?: throw PrimaryCheckoutFailure("primary-catalog-secondary")
            if (grant.blocked || grant.installationId != signer.publicIdentity.installationId || grant.datasetId != shop.datasetId())
                throw PrimaryCheckoutFailure("authority-not-ready")
            ensureCurrent()
            return action(grant.scope(), signer, current)
        }
        if (access != ShopAccess.Status.Verified) throw PrimaryCheckoutFailure("authority-verification-pending")
        val connection = onlineConnection() ?: throw PrimaryCheckoutFailure("authority-not-ready")
        val scope = connection.client.scope
        if (connection.client.actorUid != member.uid || connection.device?.publicIdentity?.installationId != signer.publicIdentity.installationId ||
            scope.datasetId != shop.datasetId()) throw PrimaryCheckoutFailure("authority-session-changed")
        val status = connection.client.status()
        ensureCurrent()
        val fresh = shop.primaryLocalAuthority()
        if (!initial.sameGrantIdentity(fresh)) throw PrimaryCheckoutFailure("retry")
        val grant = fresh ?: throw PrimaryCheckoutFailure("primary-catalog-secondary")
        val confirmed = status.lastConfirmedSequence
        if (grant.scope() != scope || status.primaryInstallationId != grant.installationId || status.authorityEpoch != grant.authorityEpoch ||
            status.state in setOf("retired", "recovery-required", "unconfigured") || confirmed == null || confirmed > grant.lastLocalSequence) {
            shop.blockLocalPrimaryAuthority(grant.scope(), grant.authorityEpoch)
            throw PrimaryCheckoutFailure("authority-session-changed")
        }
        if (grant.blocked || status.state != "active" || grant.installationId != signer.publicIdentity.installationId)
            throw PrimaryCheckoutFailure("authority-not-ready")
        if (confirmed < grant.lastConfirmedSequence) throw PrimaryCheckoutFailure("retry")
        ensureCurrent()
        return action(scope, signer, current)
    }
}
