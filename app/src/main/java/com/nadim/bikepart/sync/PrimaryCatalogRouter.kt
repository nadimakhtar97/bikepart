package com.nadim.bikepart.sync

import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.CatalogDraft
import com.nadim.bikepart.shop.PhotoChange
import com.nadim.bikepart.shop.sameGrantIdentity
import kotlinx.coroutines.CancellationException

internal data class PrimaryCatalogOpeningCommand(val operationId: String, val catalog: CatalogDraft, val openingPieces: String,
    val priceRupees: String, val allowSimilar: Boolean, val locationIds: Set<String>, val photo: PhotoChange,
    val additionalPhotos: List<PhotoChange.Import>, val buyingPriceRupees: String)

/** Direct catalog stock changes use the exact same authority boundary as
 * checkout. An unreachable server must never be treated as offline proof. */
internal class PrimaryCatalogRouter(
    private val device: PrimaryCheckoutDeviceSigner?,
    private val onlineConnection: suspend () -> PrimaryCheckoutConnection?,
) {
    suspend fun <T> execute(shop: Shop, member: ShopMembership, access: ShopAccess.Status,
        networkValidated: Boolean, current: () -> Boolean,
        action: suspend (PrimaryCheckoutScope, PrimaryCheckoutDeviceSigner, () -> Boolean) -> T): T =
        route(shop, member, access, networkValidated, current, action)

    private suspend fun <T> route(shop: Shop, member: ShopMembership, access: ShopAccess.Status,
        networkValidated: Boolean, current: () -> Boolean,
        action: suspend (PrimaryCheckoutScope, PrimaryCheckoutDeviceSigner, () -> Boolean) -> T,
        secondary: (suspend (PrimaryCheckoutConnection, PrimaryAuthorityStatus, PrimaryCheckoutDeviceSigner) -> T)? = null): T {
        fun ensureCurrent() { if (!current()) throw CancellationException("Catalog authority session changed") }
        ensureCurrent()
        if (!member.allows(ShopPermission.EditProducts) || access !in setOf(ShopAccess.Status.Verified, ShopAccess.Status.Offline))
            throw PrimaryCheckoutFailure("authority-denied")
        val signer = device ?: throw PrimaryCheckoutFailure("authority-device-not-enrolled")
        val initial = shop.primaryLocalAuthority()
        if (!networkValidated) {
            val grant = initial ?: throw PrimaryCheckoutFailure(if (secondary != null) "primary-stock-offline-secondary" else "primary-catalog-secondary")
            if (grant.blocked || grant.drainState != "active" || grant.installationId != signer.publicIdentity.installationId || grant.datasetId != shop.datasetId())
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
        if (fresh == null && secondary != null) {
            if (status.state != "active" || status.primaryInstallationId == signer.publicIdentity.installationId)
                throw PrimaryCheckoutFailure("authority-not-ready")
            ensureCurrent()
            return secondary(connection, status, signer)
        }
        val grant = fresh ?: throw PrimaryCheckoutFailure("primary-catalog-secondary")
        val confirmed = status.lastConfirmedSequence
        if (grant.scope() != scope || status.primaryInstallationId != grant.installationId || status.authorityEpoch != grant.authorityEpoch ||
            status.state in setOf("retired", "recovery-required", "unconfigured") || confirmed == null || confirmed > grant.lastLocalSequence) {
            shop.blockLocalPrimaryAuthority(grant.scope(), grant.authorityEpoch)
            throw PrimaryCheckoutFailure("authority-session-changed")
        }
        if (status.state == "draining") shop.markLocalPrimaryDraining(grant.scope(), grant.authorityEpoch, grant.installationId)
        if (grant.blocked || grant.drainState != "active" || status.state != "active" || grant.installationId != signer.publicIdentity.installationId)
            throw PrimaryCheckoutFailure("authority-not-ready")
        if (confirmed < grant.lastConfirmedSequence) throw PrimaryCheckoutFailure("retry")
        ensureCurrent()
        return action(scope, signer, current)
    }

    suspend fun submitOpening(shop: Shop, member: ShopMembership, access: ShopAccess.Status,
        networkValidated: Boolean, current: () -> Boolean, command: PrimaryCatalogOpeningCommand): PrimaryStockOutcome {
        if (!current()) throw CancellationException("Catalog authority session changed")
        if (!member.allows(ShopPermission.EditProducts) || access !in setOf(ShopAccess.Status.Verified, ShopAccess.Status.Offline))
            throw PrimaryCheckoutFailure("authority-denied")
        val signer = device ?: throw PrimaryCheckoutFailure("authority-device-not-enrolled")
        val catalog = if (command.photo == PhotoChange.Remove) command.catalog.copy(photo = null) else command.catalog
        val cost = command.buyingPriceRupees.takeIf { member.role == ShopRole.Admin } ?: "0"
        fun requireNoPhotos() {
            if (command.photo is PhotoChange.Import || command.additionalPhotos.isNotEmpty() || catalog.photo != null)
                throw PrimaryCheckoutFailure("secondary-opening-photos-separate")
        }
        if (shop.secondaryStockRequest(command.operationId) != null) {
            requireNoPhotos()
            val row = requireNotNull(shop.recoverSecondaryCatalogOpening(command.operationId, signer, member, catalog,
                command.openingPieces, command.priceRupees, command.allowSimilar, command.locationIds, cost, current))
            return PrimaryStockOutcome.Requested(row.requestId, row.state, row.rejectionReason)
        }
        return route(shop, member, access, networkValidated, current, action = { scope, device, active ->
            val id = shop.createFromCatalogAsPrimary(scope, device, member, command.operationId, command.catalog,
                command.openingPieces, command.priceRupees, command.allowSimilar, command.locationIds,
                command.photo, command.additionalPhotos, cost, active)
            PrimaryStockOutcome.LocalCommitted(id)
        }, secondary = { connection, status, device ->
            requireNoPhotos()
            val requests = connection.stockRequests ?: throw PrimaryCheckoutFailure("authority-not-ready")
            val captured = shop.captureSecondaryCatalogOpening(connection.client.scope, status, device, member,
                command.operationId, catalog, command.openingPieces, command.priceRupees, command.allowSimilar,
                command.locationIds, cost, current)
            val result = try {
                shop.submitSecondaryStockRequest(captured.requestId, requests, device, member, current)
            } catch (failure: PrimaryCheckoutFailure) {
                if (!current()) throw CancellationException("Catalog authority session changed")
                requireNotNull(shop.secondaryStockRequest(captured.requestId))
            }
            if (!current()) throw CancellationException("Catalog authority session changed")
            PrimaryStockOutcome.Requested(result.requestId, result.state, result.rejectionReason)
        })
    }
}
