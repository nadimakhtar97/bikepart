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
    val replacementBaselineReady: Boolean = false,
    val activationRecoveryReady: Boolean = false,
) {
    val selectedHere get() = deviceCode != null && remote?.primaryInstallationId == deviceCode
    val mayActivate get() = selectedHere && !localGrantPresent && remote?.let { status ->
        if (status.state == "active") activationRecoveryReady else status.state == "preparing" &&
            ((status.authorityEpoch == 1L && status.lastConfirmedSequence == 0L) ||
                (status.authorityEpoch ?: 0L) > 1L && replacementBaselineReady)
        } == true
}

internal enum class PrimaryDeviceSetupAction { Inspect, Enroll, Select, Activate, Drain }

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
        if (status != null && before != null &&
            (before.scope() != scope || status.primaryInstallationId != before.installationId ||
                status.authorityEpoch != before.authorityEpoch || status.state in setOf("retired", "recovery-required", "unconfigured") ||
                status.lastConfirmedSequence == null || status.lastConfirmedSequence > before.lastLocalSequence)) {
            requireCurrent(current)
            shop.blockLocalPrimaryAuthority(before.scope(), before.authorityEpoch)
        } else if (status?.state == "draining" && before != null && before.scope() == scope &&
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
        val baselineReady = selected && grant == null && scope != null && status != null &&
            shop.canActivatePrimaryBaseline(scope, status, member)
        val replacementReady = baselineReady && (status?.authorityEpoch ?: 0L) > 1L
        val recoveryReady = baselineReady && status?.state == "active"
        return PrimaryDeviceSetupState(scope ?: grant?.scope(), code, enrolled || selected || localReady, status, localReady, grant != null, replacementReady, recoveryReady)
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

    suspend fun drain(shop: Shop, expected: PrimaryAuthorityStatus, current: () -> Boolean): PrimaryDeviceSetupState {
        if (member.role != ShopRole.Admin) throw PrimaryCheckoutFailure("authority-denied")
        val verified = client(shop, current)
        val actual = verified.status()
        if (actual.primaryInstallationId != expected.primaryInstallationId || actual.authorityEpoch != expected.authorityEpoch ||
            actual.state !in setOf("active", "draining") || expected.state != "active")
            throw PrimaryCheckoutFailure("authority-session-changed")
        requireCurrent(current)
        val status = verified.requestDrain(actual)
        Timber.d("step=primary_device_setup outcome=draining")
        return state(shop, existing(), verified.scope, status, false, current)
    }

    suspend fun activate(shop: Shop, current: () -> Boolean): PrimaryDeviceSetupState {
        if (!member.allows(ShopPermission.Checkout)) throw PrimaryCheckoutFailure("authority-denied")
        val verified = client(shop, current)
        val signer = existing() ?: throw PrimaryCheckoutFailure("authority-device-not-enrolled")
        shop.activatePrimaryCheckout(verified.scope, verified, signer, member, current)
        Timber.d("step=primary_device_setup outcome=activated")
        return state(shop, signer, verified.scope, verified.status(), true, current)
    }
}
