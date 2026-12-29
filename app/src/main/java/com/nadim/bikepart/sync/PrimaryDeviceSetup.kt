package com.nadim.bikepart.sync

import com.nadim.bikepart.shop.Shop
import kotlinx.coroutines.CancellationException
import timber.log.Timber

internal data class PrimaryDeviceSetupState(
    val scope: PrimaryCheckoutScope?,
    val deviceCode: String?,
    val enrollmentVerified: Boolean,
    val remote: PrimaryAuthorityStatus?,
    val localReady: Boolean,
    val localGrantPresent: Boolean,
) {
    val selectedHere get() = deviceCode != null && remote?.primaryInstallationId == deviceCode
    val mayActivate get() = selectedHere && !localGrantPresent && remote?.authorityEpoch == 1L &&
        remote.lastConfirmedSequence == 0L && remote.state in setOf("preparing", "active")
}

internal enum class PrimaryDeviceSetupAction { Inspect, Enroll, Select, Activate }

/** Enrollment proves a device, not a sale permission. Stock-only staff can
 * submit inventory requests, but selection/activation still require checkout. */
internal fun ShopMembership.mayRegisterPrimaryDevice(): Boolean =
    listOf(ShopPermission.Checkout, ShopPermission.EditProducts, ShopPermission.ReceiveStock, ShopPermission.CorrectStock).any(::allows)


/** Explicit setup only: creating a key is not enrollment, Admin selection is
 * not activation, and an offline read never creates stock authority. */
internal class PrimaryDeviceSetup(
    private val member: ShopMembership,
    private val existing: () -> PrimaryCheckoutDeviceSigner?,
    private val createForEnrollment: () -> PrimaryCheckoutDeviceSigner,
    private val onlineClient: suspend () -> PrimaryCheckoutClient?,
) {
    private fun requireCurrent(current: () -> Boolean) {
        if (!current()) throw CancellationException("Primary device setup session changed")
    }

    private suspend fun client(shop: Shop, current: () -> Boolean): PrimaryCheckoutClient {
        requireCurrent(current)
        val client = onlineClient() ?: throw PrimaryCheckoutFailure("authority-verification-pending")
        check(client.actorUid == member.uid && client.scope.datasetId == shop.datasetId())
        requireCurrent(current)
        return client
    }

    private suspend fun state(shop: Shop, signer: PrimaryCheckoutDeviceSigner?, scope: PrimaryCheckoutScope?,
        status: PrimaryAuthorityStatus?, enrolled: Boolean, current: () -> Boolean): PrimaryDeviceSetupState {
        val before = shop.primaryLocalAuthority()
        val code = signer?.publicIdentity?.installationId
        if (status?.state == "draining" && before != null && before.scope() == scope &&
            status.primaryInstallationId == before.installationId && status.authorityEpoch == before.authorityEpoch) {
            requireCurrent(current)
            shop.markLocalPrimaryDraining(before.scope(), before.authorityEpoch, before.installationId)
        }
        val grant = shop.primaryLocalAuthority()
        val selected = code != null && status?.primaryInstallationId == code
        val localReady = grant != null && !grant.blocked && grant.drainState == "active" && grant.installationId == code &&
            grant.datasetId == shop.datasetId() && (scope == null || grant.scope() == scope) &&
            (status == null || (selected && status.state == "active" && status.authorityEpoch == grant.authorityEpoch &&
                status.lastConfirmedSequence?.let { it <= grant.lastLocalSequence } == true)) &&
            member.allows(ShopPermission.Checkout)
        requireCurrent(current)
        return PrimaryDeviceSetupState(scope ?: grant?.scope(), code, enrolled || selected || localReady, status, localReady, grant != null)
    }

    suspend fun inspect(shop: Shop, online: Boolean, current: () -> Boolean): PrimaryDeviceSetupState {
        requireCurrent(current)
        val signer = existing()
        if (!online) return state(shop, signer, null, null, false, current)
        val verified = client(shop, current)
        val status = verified.status()
        return state(shop, signer, verified.scope, status, false, current)
    }

    suspend fun enroll(shop: Shop, current: () -> Boolean): PrimaryDeviceSetupState {
        if (!member.mayRegisterPrimaryDevice()) throw PrimaryCheckoutFailure("authority-denied")
        val verified = client(shop, current)
        val signer = createForEnrollment()
        requireCurrent(current)
        check(verified.enroll(signer) == signer.publicIdentity.installationId)
        requireCurrent(current)
        Timber.d("step=primary_device_setup outcome=enrolled")
        return state(shop, signer, verified.scope, verified.status(), true, current)
    }

    suspend fun select(shop: Shop, installationId: String, current: () -> Boolean): PrimaryDeviceSetupState {
        if (member.role != ShopRole.Admin) throw PrimaryCheckoutFailure("authority-denied")
        val verified = client(shop, current)
        val status = verified.prepare(installationId)
        Timber.d("step=primary_device_setup outcome=selected")
        return state(shop, existing(), verified.scope, status, false, current)
    }

    suspend fun activate(shop: Shop, current: () -> Boolean): PrimaryDeviceSetupState {
        if (!member.allows(ShopPermission.Checkout)) throw PrimaryCheckoutFailure("authority-denied")
        val verified = client(shop, current)
        val signer = existing() ?: throw PrimaryCheckoutFailure("authority-device-not-enrolled")
        shop.activatePrimaryCheckout(verified.scope, verified, signer, current)
        Timber.d("step=primary_device_setup outcome=activated")
        return state(shop, signer, verified.scope, verified.status(), true, current)
    }
}
