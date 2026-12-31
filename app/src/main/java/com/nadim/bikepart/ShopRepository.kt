package com.nadim.bikepart

import timber.log.Timber
import com.nadim.bikepart.shop.ProductSaleHistory
import com.nadim.bikepart.shop.ReportData
import com.nadim.bikepart.shop.ReportRange
import com.nadim.bikepart.shop.Sale
import com.nadim.bikepart.shop.SaleCursor
import com.nadim.bikepart.shop.SalesFilter
import com.nadim.bikepart.shop.SalesHistoryWindow
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.ShopReplaced
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.allowsStockRequest
import com.nadim.bikepart.sync.mayRegisterPrimaryDevice
import com.nadim.bikepart.sync.ShopPermission
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class SalesReadSession(private val shop: Shop, val member: ShopMembership) {
    fun receipt(cartId: String) = shop.observeHistoricalReceipt(member, cartId).untilShopReplaced(null)
    fun recentSales() = shop.observeRecentSales(member).untilShopReplaced(emptyList())
    fun history(filter: SalesFilter, after: SaleCursor?) =
        shop.observeSalesHistory(member, filter, after).untilShopReplaced(SalesHistoryWindow(emptyList(), 0, false))
    fun productSales(productId: String, pages: Int) =
        shop.observeProductSales(member, productId, pages).untilShopReplaced(ProductSaleHistory(emptyList(), false))
    fun reports(zone: ZoneId, range: ReportRange) =
        shop.observeReports(member, zone, range).untilShopReplaced(ReportData(range))
}

private fun <T> Flow<T>.untilShopReplaced(fallback: T): Flow<T> = catch {
    if (it is ShopReplaced) emit(fallback) else throw it
}

/** Owns the shared Room handle. Its identity changes whenever storage is replaced. */
@Singleton
internal class ShopRepository @Inject constructor(
    private val session: ShopSession,
    private val opener: ShopOpener,
    private val connectivity: ValidatedConnectivity,
) {
    private val storageMutex = Mutex()
    private val _activeShop = MutableStateFlow<Shop?>(null)
    val activeShop = _activeShop.asStateFlow()
    private val _openFailure = MutableStateFlow<Exception?>(null)
    val openFailure = _openFailure.asStateFlow()
    val validatedConnectivity = connectivity.changes
    private var openedName: String? = null
    private var openedPrimarySharedRuntime: Boolean? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    private val generationObserver = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
        activeShop.flatMapLatest { it?.storageChanges ?: emptyFlow() }.collect {
            while (true) {
                try {
                    currentShop()
                    break
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    delay(30_000)
                }
            }
        }
    }

    /**
     * Returns a borrowed handle. Callers must leave it open and stop using it after replacement.
     * Shop transactions check the storage generation. Remote callers also use [isCurrent]
     * when starting a submission and when applying its outcome.
     */
    suspend fun currentShop(): Shop = withContext(Dispatchers.IO) {
        storageMutex.withLock {
            val name = session.databaseName
            val primaryRuntime = session.sharedCheckoutShop || session.primaryCheckoutEnabled
            val previous = activeShop.value
            if (previous != null && openedName == name && openedPrimarySharedRuntime == primaryRuntime && isCurrent(previous)) return@withLock previous

            // Finish publishing a replacement even if the caller leaves during the open.
            withContext(NonCancellable) {
                _activeShop.value = null
                previous?.close()
                try {
                    opener.open(name, primaryRuntime).also {
                        openedName = name
                        openedPrimarySharedRuntime = primaryRuntime
                        _openFailure.value = null
                        _activeShop.value = it
                    }
                } catch (error: Exception) {
                    _openFailure.value = error
                    throw error
                }
            }
        }
    }

    fun isCurrent(shop: Shop): Boolean {
        if (activeShop.value !== shop) return false
        return try {
            shop.checkActive()
            activeShop.value === shop
        } catch (_: ShopReplaced) {
            false
        }
    }

    /** Every SDK submission checks the borrowed Room handle and the caller's access again. */
    suspend fun <T> withRemoteSubmissions(
        shop: Shop,
        isCurrent: () -> Boolean,
        block: suspend () -> T,
    ): T = shop.withRemoteSubmissions({
        if (!this.isCurrent(shop) || !isCurrent()) throw CancellationException("Shop sync session changed")
    }, block)

    fun salesReadSession(shop: Shop?, member: ShopMembership?): SalesReadSession? =
        if (shop != null && member?.allows(ShopPermission.ReadSales) == true) SalesReadSession(shop, member) else null

    fun observeCheckoutReceipt(shop: Shop, cartId: String, member: ShopMembership): Flow<Sale?> =
        if (member.allows(ShopPermission.Checkout) && isCurrent(shop)) {
            if (session.primaryCheckoutEnabled) shop.observePrimaryCheckoutReceipt(cartId, member.uid).untilShopReplaced(null)
            else flowOf(null)
        } else flowOf(null)

    /**
     * Check the current shop and cashier and reject drafts owned by another phone.
     * This local-only helper cannot be used by a shared shop. Shared checkout uses routeCheckout.
     */
    suspend fun checkout(
        shop: Shop,
        cartId: String,
        expectedVersion: Long,
        cash: String,
        actorUid: String,
        actorCurrent: () -> Boolean,
    ): Sale = checkoutCompletion(shop, cartId, expectedVersion, cash, actorUid, actorCurrent).sale

    internal fun observePrimaryRequestDashboard(shop: Shop, member: ShopMembership): Flow<com.nadim.bikepart.sync.PrimaryRequestDashboard?> {
        if (!session.primaryCheckoutEnabled || !isCurrent(shop) || !member.mayRegisterPrimaryDevice()) return flowOf(null)
        val device = try { session.primaryCheckoutDevice() } catch (_: Exception) { null } ?: return flowOf(null)
        return shop.observePrimaryRequestDashboard(member, device.publicIdentity.installationId).untilShopReplaced(null)
    }

    internal fun observePrimaryCheckoutNotice(shop: Shop, cartId: String, member: ShopMembership):
        Flow<com.nadim.bikepart.sync.PrimaryCheckoutNotice?> =
        if (session.primaryCheckoutEnabled && member.allows(ShopPermission.Checkout) && isCurrent(shop))
            shop.observePrimaryCheckoutNotice(cartId, member.uid).untilShopReplaced(null)
        else flowOf(null)

    internal fun observePrimaryStockNotice(shop: Shop, requestId: String, member: ShopMembership):
        Flow<com.nadim.bikepart.sync.PrimaryStockNotice?> =
        if (session.primaryCheckoutEnabled && isCurrent(shop) && (member.allows(ShopPermission.ReceiveStock) ||
                member.allows(ShopPermission.CorrectStock) || member.allows(ShopPermission.EditProducts)))
            shop.observePrimaryStockNotice(requestId, member.uid).map { notice -> notice?.takeIf {
                member.allowsStockRequest(it.kind)
            } }.untilShopReplaced(null) else flowOf(null)

    internal suspend fun routeStockCommand(shop: Shop, command: com.nadim.bikepart.sync.PrimaryStockCommand,
        member: ShopMembership, access: com.nadim.bikepart.sync.ShopAccess.Status,
        actorCurrent: () -> Boolean): com.nadim.bikepart.sync.PrimaryStockOutcome {
        check(session.primaryCheckoutEnabled)
        fun current() = isCurrent(shop) && actorCurrent()
        check(current())
        val online = connectivity.isValidated()
        val router = com.nadim.bikepart.sync.PrimaryStockRouter(session.primaryCheckoutDevice()) {
            val dataset = shop.datasetId()
            val marker = session.liveMarker(dataset)
            if (marker == null || !current()) null else session.primaryCheckoutConnection(dataset, marker, member, ::current)
        }
        suspend fun route() = router.submit(shop, command, member, access, online, ::current)
        return if (online) withRemoteSubmissions(shop, ::current) { route() } else route()
    }

    internal suspend fun routePrimaryOpening(shop: Shop, member: ShopMembership,
        access: com.nadim.bikepart.sync.ShopAccess.Status, actorCurrent: () -> Boolean,
        command: com.nadim.bikepart.sync.PrimaryCatalogOpeningCommand): com.nadim.bikepart.sync.PrimaryStockOutcome {
        check(session.primaryCheckoutEnabled)
        fun current() = isCurrent(shop) && actorCurrent()
        check(current())
        val online = connectivity.isValidated()
        val router = com.nadim.bikepart.sync.PrimaryCatalogRouter(session.primaryCheckoutDevice()) {
            val dataset = shop.datasetId()
            val marker = session.liveMarker(dataset)
            if (marker == null || !current()) null else session.primaryCheckoutConnection(dataset, marker, member, ::current)
        }
        suspend fun route() = router.submitOpening(shop, member, access, online, ::current, command)
        return if (online) withRemoteSubmissions(shop, ::current) { route() } else route()
    }

    internal suspend fun <T> routePrimaryCatalog(shop: Shop, member: ShopMembership,
        access: com.nadim.bikepart.sync.ShopAccess.Status, actorCurrent: () -> Boolean,
        action: suspend (com.nadim.bikepart.sync.PrimaryCheckoutScope, com.nadim.bikepart.sync.PrimaryCheckoutDeviceSigner, () -> Boolean) -> T): T {
        check(session.primaryCheckoutEnabled)
        fun current() = isCurrent(shop) && actorCurrent()
        check(current())
        val online = connectivity.isValidated()
        val router = com.nadim.bikepart.sync.PrimaryCatalogRouter(session.primaryCheckoutDevice()) {
            val dataset = shop.datasetId()
            val marker = session.liveMarker(dataset)
            if (marker == null || !current()) null else session.primaryCheckoutConnection(dataset, marker, member, ::current)
        }
        suspend fun route() = router.execute(shop, member, access, online, ::current, action)
        return if (online) withRemoteSubmissions(shop, ::current) { route() } else route()
    }

    internal suspend fun cancelPrimaryStockRequest(shop: Shop, requestId: String, member: ShopMembership,
        access: com.nadim.bikepart.sync.ShopAccess.Status, actorCurrent: () -> Boolean) {
        check(session.primaryCheckoutEnabled)
        fun current() = isCurrent(shop) && actorCurrent()
        val row = requireNotNull(shop.secondaryStockRequest(requestId))
        val device = requireNotNull(session.primaryCheckoutDevice())
        check(current() && row.installationId == device.publicIdentity.installationId)
        if (row.state == "unsent") {
            shop.cancelUnsentSecondaryStockRequest(requestId, row.scope(), device, member, ::current)
        } else {
            check(row.state == "pending" && connectivity.isValidated() && access == com.nadim.bikepart.sync.ShopAccess.Status.Verified)
            val marker = requireNotNull(session.liveMarker(shop.datasetId()))
            val connection = requireNotNull(session.primaryCheckoutConnection(shop.datasetId(), marker, member, ::current))
            val requests = requireNotNull(connection.stockRequests)
            check(requests.scope == row.scope() && current())
            withRemoteSubmissions(shop, ::current) { shop.cancelSecondaryStockRequest(requestId, requests, device, member, ::current) }
        }
    }

    /** Approval details and decisions are remote-only, scoped to a current
     * verified membership and borrowed Room generation. No cached permission
     * or previous-account response can authorize a mutation. */
    internal suspend fun <T> withApprovalHub(shop: Shop, member: ShopMembership,
        access: com.nadim.bikepart.sync.ShopAccess.Status, actorCurrent: () -> Boolean,
        action: suspend (com.nadim.bikepart.sync.ApprovalHubClient) -> T): T = withContext(Dispatchers.IO) {
        fun current() = isCurrent(shop) && actorCurrent() && connectivity.isValidated()
        check(session.approvalHubEnabled && access == com.nadim.bikepart.sync.ShopAccess.Status.Verified && current())
        val dataset = shop.datasetId()
        val marker = requireNotNull(session.liveMarker(dataset))
        val client = requireNotNull(session.approvalHubClient(dataset, marker, member, ::current))
        check(current() && client.scope.datasetId == dataset)
        withRemoteSubmissions(shop, ::current) { action(client) }.also {
            if (!current()) throw CancellationException("Approval session changed")
        }
    }

    /** Verified direct IAM uses one fixed remote writer and a current server
     * member reader. No cached/legacy membership write fallback. */
    internal suspend fun <T> withAdminGrantWorkspace(shop: Shop,member: ShopMembership,
        access: com.nadim.bikepart.sync.ShopAccess.Status,actorCurrent: () -> Boolean,
        intents: com.nadim.bikepart.sync.AdminGrantIntentStore,
        action: suspend (com.nadim.bikepart.sync.AdminGrantWorkspace) -> T): T = withContext(Dispatchers.IO) {
        fun current()=isCurrent(shop)&&actorCurrent()&&connectivity.isValidated()
        check(session.adminGrantEnabled && access==com.nadim.bikepart.sync.ShopAccess.Status.Verified &&
            member.role==com.nadim.bikepart.sync.ShopRole.Admin && current())
        val dataset=shop.datasetId()
        val marker=requireNotNull(session.liveMarker(dataset))
        val binding=requireNotNull(session.adminGrantBinding(dataset,marker,member,::current))
        check(current() && binding.context.actorUid==member.uid && binding.context.datasetId==dataset &&
            binding.context.liveEpoch==marker.epoch)
        val workspace=com.nadim.bikepart.sync.AdminGrantWorkspace(binding.context,binding.client,intents,
            ::current,binding.readMember,binding.listMembers)
        withRemoteSubmissions(shop,::current){action(workspace)}.also {
            if(!current() || session.liveMarker(dataset)?.epoch!=marker.epoch || !current())
                throw CancellationException("IAM grant session changed")
        }
    }

    /** Setup uses the same verified scope and current Room generation as checkout. */
    internal suspend fun primaryDeviceSetup(shop: Shop, member: ShopMembership,
        access: com.nadim.bikepart.sync.ShopAccess.Status, action: com.nadim.bikepart.sync.PrimaryDeviceSetupAction,
        installationId: String?, actorCurrent: () -> Boolean,
        expectedAuthority: com.nadim.bikepart.sync.PrimaryAuthorityStatus? = null): com.nadim.bikepart.sync.PrimaryDeviceSetupState = withContext(Dispatchers.IO) {
        check(session.primaryCheckoutEnabled)
        fun current() = isCurrent(shop) && actorCurrent()
        check(current())
        val online = connectivity.isValidated() && access == com.nadim.bikepart.sync.ShopAccess.Status.Verified
        val setup = com.nadim.bikepart.sync.PrimaryDeviceSetup(member, session::primaryCheckoutDevice, session::createPrimaryCheckoutDevice) {
            if (!online || !current()) null else {
                val dataset = shop.datasetId()
                val marker = session.liveMarker(dataset)
                if (marker == null || !current()) null
                else session.primaryCheckoutConnection(dataset, marker, member, ::current)?.client
            }
        }
        when (action) {
            com.nadim.bikepart.sync.PrimaryDeviceSetupAction.Inspect -> setup.inspect(shop, online, ::current)
            com.nadim.bikepart.sync.PrimaryDeviceSetupAction.Enroll -> setup.enroll(shop, ::current)
            com.nadim.bikepart.sync.PrimaryDeviceSetupAction.Select -> setup.select(shop, requireNotNull(installationId), ::current)
            com.nadim.bikepart.sync.PrimaryDeviceSetupAction.Activate -> setup.activate(shop, ::current)
            com.nadim.bikepart.sync.PrimaryDeviceSetupAction.Drain -> setup.drain(shop, requireNotNull(expectedAuthority), ::current)
        }
    }

    internal suspend fun primaryLostRecovery(shop: Shop, member: ShopMembership,
        access: com.nadim.bikepart.sync.ShopAccess.Status, previous: com.nadim.bikepart.sync.PrimaryLostRecoveryUiState?,
        action: com.nadim.bikepart.sync.PrimaryLostRecoveryAction, actorCurrent: () -> Boolean,
        publish: (com.nadim.bikepart.sync.PrimaryLostRecoveryUiState) -> Unit) = withContext(Dispatchers.IO) {
        check(session.primaryCheckoutEnabled && member.role == ShopRole.Admin &&
            access == com.nadim.bikepart.sync.ShopAccess.Status.Verified && connectivity.isValidated())
        fun current() = isCurrent(shop) && actorCurrent()
        check(current())
        val dataset = shop.datasetId()
        val marker = requireNotNull(session.liveMarker(dataset))
        val client = requireNotNull(session.primaryCheckoutConnection(dataset, marker, member, ::current)).client
        check(current() && client.actorUid == member.uid)
        com.nadim.bikepart.sync.PrimaryLostRecoveryController(client, member).execute(previous, action, ::current, publish)
    }

    /** Cancel a captured but unclaimed intent only. An uncertain or already
     * claimed request remains durable for the worker to recover. */
    internal suspend fun cancelPrimaryCheckout(shop: Shop, cartId: String, requestId: String, member: ShopMembership,
        access: com.nadim.bikepart.sync.ShopAccess.Status, actorCurrent: () -> Boolean) {
        check(session.primaryCheckoutEnabled && member.allows(ShopPermission.Checkout))
        fun current() = isCurrent(shop) && actorCurrent()
        val row = requireNotNull(shop.pendingPrimaryCheckoutForCart(cartId, member.uid))
        val device = requireNotNull(session.primaryCheckoutDevice())
        check(current() && row.requestId == requestId && row.installationId == device.publicIdentity.installationId)
        if (row.state == "unsent") {
            shop.cancelUnsentSecondaryCheckoutRequest(requestId, row.scope(), device, member, ::current)
        } else {
            check(row.state == "pending" && connectivity.isValidated() && access == com.nadim.bikepart.sync.ShopAccess.Status.Verified)
            val marker = requireNotNull(session.liveMarker(shop.datasetId()))
            val connection = requireNotNull(session.primaryCheckoutConnection(shop.datasetId(), marker, member, ::current))
            check(connection.client.scope == row.scope() && current())
            withRemoteSubmissions(shop, ::current) {
                shop.cancelSecondaryCheckoutRequest(requestId, connection.requests, device, member, ::current)
            }
        }
    }

    internal suspend fun closeLostReviewedCheckout(shop: Shop, cartId: String, requestId: String, member: ShopMembership,
        access: com.nadim.bikepart.sync.ShopAccess.Status, actorCurrent: () -> Boolean) {
        check(session.primaryCheckoutEnabled && member.allows(ShopPermission.Checkout) &&
            access == com.nadim.bikepart.sync.ShopAccess.Status.Verified && connectivity.isValidated())
        fun current() = isCurrent(shop) && actorCurrent()
        check(current())
        val row = requireNotNull(shop.pendingPrimaryCheckoutForCart(cartId, member.uid))
        val device = requireNotNull(session.primaryCheckoutDevice())
        check(row.requestId == requestId && row.rejectionReason == "primary-lost-review" &&
            row.installationId == device.publicIdentity.installationId)
        val marker = requireNotNull(session.liveMarker(shop.datasetId()))
        val connection = requireNotNull(session.primaryCheckoutConnection(shop.datasetId(), marker, member, ::current))
        check(connection.client.scope == row.scope() && current())
        withRemoteSubmissions(shop, ::current) {
            val verified = connection.requests.historicalStatus(device, row.summary())
            check(current())
            shop.closeLostReviewedSecondaryCart(requestId, row.scope(), device, member, verified, ::current)
        }
    }

    /** Typed checkout result for the new shared mode. The old API remains
     * only for still-inactive demo/legacy test use until the final cutover. */
    internal suspend fun routeCheckout(
        shop: Shop, cartId: String, expectedVersion: Long, cash: String, member: ShopMembership,
        access: com.nadim.bikepart.sync.ShopAccess.Status, actorCurrent: () -> Boolean,
    ): com.nadim.bikepart.sync.PrimaryCheckoutOutcome {
        if (!session.primaryCheckoutEnabled) {
            if (session.sharedCheckoutShop || shop.primarySharedRuntime)
                throw com.nadim.bikepart.sync.PrimaryCheckoutFailure("authority-not-ready")
            val local = checkoutCompletion(shop, cartId, expectedVersion, cash, member.uid, actorCurrent)
            return com.nadim.bikepart.sync.PrimaryCheckoutOutcome.Confirmed(local.sale, local.freshlyCommitted)
        }
        fun current() = isCurrent(shop) && actorCurrent()
        check(current())
        val online = connectivity.isValidated()
        val router = com.nadim.bikepart.sync.PrimaryCheckoutRouter(session.primaryCheckoutDevice()) {
            val dataset = shop.datasetId()
            val marker = session.liveMarker(dataset)
            if (marker == null || !current()) null
            else session.primaryCheckoutConnection(dataset, marker, member, ::current)
        }
        suspend fun route() = router.checkout(shop, cartId, expectedVersion, cash, member, access, online, ::current)
        return if (online) withRemoteSubmissions(shop, ::current) { route() } else route()
    }

    internal suspend fun checkoutCompletion(
        shop: Shop, cartId: String, expectedVersion: Long, cash: String, actorUid: String,
        actorCurrent: () -> Boolean,
    ): CheckoutCompletion {
        shop.checkActive()
        check(!session.primaryCheckoutEnabled && !session.sharedCheckoutShop && !shop.primarySharedRuntime) {
            "Shared checkout requires verified primary authority"
        }
        check(isCurrent(shop) && actorCurrent()) { "Checkout session changed" }
        shop.assertCartCheckoutOrigin(cartId)
        val recovered = shop.receipt(cartId) != null
        val sale = shop.checkoutNew(cartId, expectedVersion, cash)
        return CheckoutCompletion(sale, freshlyCommitted = !recovered)
    }

    suspend fun close() {
        generationObserver.cancelAndJoin()
        storageMutex.withLock {
            val opened = _activeShop.value
            _activeShop.value = null
            opened?.close()
        }
    }
}
