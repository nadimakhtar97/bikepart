package com.nadim.bikepart

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestoreException
import com.nadim.bikepart.shop.CUTOVER_LOCAL_RECORDS
import com.nadim.bikepart.shop.CatalogMutation
import com.nadim.bikepart.shop.DriveTransportFactory
import com.nadim.bikepart.shop.SellingPriceSyncStatus
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.ShopReplaced
import com.nadim.bikepart.shop.StockSyncOutboxRow
import com.nadim.bikepart.sync.CatalogConflictReview
import com.nadim.bikepart.sync.CatalogDecision
import com.nadim.bikepart.sync.CatalogSyncStatus
import com.nadim.bikepart.sync.LOCAL_ONLY_DUPLICATE
import com.nadim.bikepart.sync.CATALOG_PERMISSION_DENIED
import com.nadim.bikepart.sync.CATALOG_PERMISSION_REVOKED
import com.nadim.bikepart.sync.OfflineSaleReview
import com.nadim.bikepart.sync.PrivatePhotoAccountMismatch
import com.nadim.bikepart.sync.ProductPhotoSyncStatus
import com.nadim.bikepart.sync.SellingPriceSync
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.StockSyncAdminState
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import timber.log.Timber

internal data class CatalogSyncOverview(
    val pending: Int = 0,
    val localConflicts: Int = 0,
    val localOnlyProducts: Int = 0,
    val reviews: List<CatalogConflictReview>? = null,
    val lastSuccessfulSync: Long? = null,
    val cutoverProductIds: Set<String> = emptySet(),
    val permissionConflicts: List<CatalogMutation> = emptyList(),
)

internal data class StockSyncOverview(
    val pending: Int = 0,
    val pendingOfflineSales: Int = 0,
    val conflicts: List<StockSyncOutboxRow> = emptyList(),
    val activeOfflineDesignationId: String? = null,
    val offlineSaleReviews: List<OfflineSaleReview> = emptyList(),
)

internal data class LiveSyncOverview(
    val active: Boolean = false,
    val enrolled: Boolean = false,
    val heldIntents: Int = 0,
    val legacyWritersBlocked: Boolean = false,
)

/** Runs the live sync paths for the foreground shop and applies their outcomes to the active generation. */
internal class ShopSyncCoordinator @Inject constructor(
    private val repository: ShopRepository,
    private val session: ShopSession,
    private val sellingPriceSync: Provider<SellingPriceSync>,
    private val driveTransports: DriveTransportFactory,
    private val auth: FirebaseAuth,
    private val outbox: OutboxSyncCoordinator,
    private val outboxScheduler: OutboxSyncScheduler,
) {
    private val catalogReceiver by lazy { session.roomCatalogSync() }
    val stockReceiver by lazy { session.stockSync() }
    private val photoReceiver by lazy { session.privateProductPhotoSync() }
    private val liveReceiver by lazy { session.liveShopSync() }

    private val _sellingPriceStatuses = MutableStateFlow<Map<String, SellingPriceSyncStatus>>(emptyMap())
    val sellingPriceStatuses = _sellingPriceStatuses.asStateFlow()
    private val _catalogSync = MutableStateFlow(CatalogSyncOverview())
    val catalogSync = _catalogSync.asStateFlow()
    private val _stockSync = MutableStateFlow(StockSyncOverview())
    val stockSync = _stockSync.asStateFlow()
    private val _photoSyncStatus = MutableStateFlow(ProductPhotoSyncStatus.Connect)
    val photoSyncStatus = _photoSyncStatus.asStateFlow()
    private val _liveSync = MutableStateFlow(LiveSyncOverview())
    val liveSync = _liveSync.asStateFlow()
    private val photoConnection = MutableStateFlow(0L)
    private var photoConnectJob: Job? = null

    fun reset() {
        photoConnectJob?.cancel()
        _sellingPriceStatuses.value = emptyMap()
        _catalogSync.value = CatalogSyncOverview()
        _stockSync.value = StockSyncOverview()
        _photoSyncStatus.value = ProductPhotoSyncStatus.Connect
        _liveSync.value = LiveSyncOverview()
    }

    suspend fun observe(readyShop: StateFlow<Shop?>, access: StateFlow<ShopAccess>, accessRevision: () -> Long) {
        combine(readyShop, access) { shop, account -> shop to account }.collectLatest { (shop, account) ->
            if (shop == null) return@collectLatest
            val revision = accessRevision()
            fun active() = repository.isCurrent(shop) && readyShop.value === shop &&
                access.value == account && accessRevision() == revision
            val member = account.membership
            val verified = account.status == ShopAccess.Status.Verified
            coroutineScope {
                if (member != null) {
                    launch {
                        observeSync("Selling price") {
                            repository.withRemoteSubmissions(shop, ::active) {
                                shop.observeCatalogReady().distinctUntilChanged().collectLatest { ready ->
                                    if (!ready && active()) sellingPriceSync.get().run(shop, member, ::active)
                                }
                            }
                        }
                    }
                    launch {
                        observeSync("Selling price status") {
                            shop.sellingPriceStatuses(member.uid, member.role == ShopRole.Admin).collect {
                                if (active()) _sellingPriceStatuses.value = it
                            }
                        }
                    }
                    if (member.role == ShopRole.Admin) {
                        launch { observeCatalogOverview(shop, member, ::active) }
                        if (verified) launch { observePhotos(shop, member, ::active) }
                    }
                    if (verified) launch {
                        observeSync("Catalog") {
                            repository.withRemoteSubmissions(shop, ::active) {
                                catalogReceiver?.listen(shop, member,
                                    withSyncLock = { sync -> outbox.withDrainLock { sync() } },
                                    onReceived = { current ->
                                        if (current()) outbox.drain(shop, current)
                                        true
                                    },
                                    sessionCurrent = ::active,
                                )
                            }
                        }
                    }
                }
                launch { observeStockOverview(shop, verified && member?.role == ShopRole.Admin, ::active) }
                if (member != null && verified) launch {
                    val receiver = stockReceiver ?: return@launch
                    observeSync("Stock") {
                        repository.withRemoteSubmissions(shop, ::active) {
                            receiver.listen(shop, member, ::active)
                        }
                    }
                }
                if (verified && member != null) launch {
                    val receiver = liveReceiver ?: return@launch
                    observeSync("Live records") {
                        repository.withRemoteSubmissions(shop, ::active) {
                            receiver.listen(shop, shop.snapshot().datasetId, member, ::active)
                        }
                    }
                }
                if (account.uid != null) launch {
                    observeSync("Outbox") {
                        combine(shop.observeStockSyncOutbox().distinctUntilChanged(),
                            shop.observeCatalogReady().distinctUntilChanged(),
                            shop.observeCatalogMutations().distinctUntilChanged(),
                            shop.observeLiveProductOutbox()) { _, _, _, _ -> Unit }
                            .conflate().collect {
                                if (active()) outbox.drain(shop) { active() && session.outboxActor()?.uid == account.uid }
                            }
                    }
                }
                if (account.uid != null) launch { observeLiveOverview(shop, account.uid, ::active) }
            }
        }
    }

    private suspend fun observeLiveOverview(shop: Shop, actorUid: String, active: () -> Boolean) {
        val held = shop.observeHeldLiveProductIntents()
        held.combine(shop.snapshots.map { it.datasetId }.distinctUntilChanged()) { count, datasetId ->
            count to datasetId
        }.collectLatest { (count, datasetId) ->
            if (!active()) return@collectLatest
            val marker = try {
                session.liveMarker(datasetId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            val enrolled = session.hasLiveProductEnrollment(shop, actorUid)
            _liveSync.value = LiveSyncOverview(
                active = marker != null,
                enrolled = enrolled,
                heldIntents = count,
                legacyWritersBlocked = marker?.legacyWritersBlocked == true,
            )
        }
    }

    fun scheduleOutboxRecovery() {
        try {
            outboxScheduler.enqueue()
        } catch (failure: Exception) {
            Timber.w("Could not schedule outbox recovery (%s)", failure.javaClass.simpleName)
        }
    }

    suspend fun resolveCatalogConflict(review: CatalogConflictReview, decision: CatalogDecision): Boolean {
        val resolved = outbox.withDrainLock {
            val shop = repository.activeShop.value ?: return@withDrainLock false
            val actor = session.outboxActor() ?: return@withDrainLock false
            fun current() = actor.isCurrent() && repository.isCurrent(shop)
            repository.withRemoteSubmissions(shop, ::current) {
                if (!current()) return@withRemoteSubmissions false
                val member = session.verifyOutboxMembership(actor.uid)
                if (member?.uid != actor.uid || member.role != ShopRole.Admin || !current()) {
                    return@withRemoteSubmissions false
                }
                catalogReceiver?.resolve(review, decision, member, ::current) == true
            }
        }
        if (resolved) scheduleOutboxRecovery()
        return resolved
    }

    private suspend fun observeCatalogOverview(shop: Shop, member: ShopMembership, active: () -> Boolean) {
        val receiver = catalogReceiver ?: return
        observeSync("Catalog status") {
            combine(shop.observeCatalogMutations(), receiver.status, shop.snapshots) { mutations, remote, snapshot ->
                val status = remote.takeIf { it.actorUid == member.uid && it.datasetId == snapshot.datasetId }
                    ?: CatalogSyncStatus()
                CatalogSyncOverview(
                    mutations.count { it.conflict == null },
                    mutations.count { it.conflict != null && it.conflict != LOCAL_ONLY_DUPLICATE && it.conflict != CUTOVER_LOCAL_RECORDS },
                    mutations.count { it.conflict == LOCAL_ONLY_DUPLICATE },
                    status.reviews,
                    status.lastSuccessfulSync ?: shop.lastSuccessfulCatalogSync(snapshot.datasetId),
                    mutations.filter { it.conflict == CUTOVER_LOCAL_RECORDS }.flatMap { it.edits() }
                        .mapNotNull { it.key.takeIf { key -> key.startsWith("products-") }?.removePrefix("products-") }
                        .toSet(),
                    permissionConflicts = mutations.filter {
                        it.conflict == CATALOG_PERMISSION_REVOKED || it.conflict == CATALOG_PERMISSION_DENIED
                    },
                )
            }.collect { if (active()) _catalogSync.value = it }
        }
    }

    private suspend fun observeStockOverview(shop: Shop, admin: Boolean, active: () -> Boolean) {
        val remoteStatus = if (admin) stockReceiver?.observeAdminState()
            ?.onStart { emit(StockSyncAdminState()) }
            ?.catch { failure ->
                Timber.w("Stock review listener ended (%s)", failure.javaClass.simpleName)
            }
        else null
        observeSync("Stock review state") {
            combine(shop.observeStockSyncOutbox(), remoteStatus ?: flowOf(StockSyncAdminState())) { rows, remote ->
                StockSyncOverview(
                    pending = rows.count { it.conflict == null },
                    pendingOfflineSales = rows.count { it.kind == "sale" },
                    conflicts = rows.filter { it.conflict != null },
                    activeOfflineDesignationId = remote.activeDesignationId,
                    offlineSaleReviews = remote.offlineSaleReviews,
                )
            }.collect { if (active()) _stockSync.value = it }
        }
    }

    private suspend fun observePhotos(shop: Shop, member: ShopMembership, active: () -> Boolean) {
        val receiver = photoReceiver ?: return
        photoConnection.collectLatest {
            try {
                repository.withRemoteSubmissions(shop, active) {
                    receiver.run(shop, member, active) { if (active()) _photoSyncStatus.value = it }
                }
            } catch (_: ShopReplaced) {
                // The repository publishes the next generation.
            } catch (failure: FirebaseFirestoreException) {
                Timber.w("Product photo listener closed (%s)", failure.code)
                if (active()) _photoSyncStatus.value = ProductPhotoSyncStatus.Retry
            }
        }
    }

    fun connectPhotos(
        scope: CoroutineScope,
        shop: Shop,
        member: ShopMembership,
        datasetId: String,
        token: String,
        sessionCurrent: () -> Boolean,
    ) {
        val receiver = photoReceiver ?: return
        if (photoConnectJob?.isActive == true) return
        fun active() = repository.isCurrent(shop) && session.actorUid() == member.uid && sessionCurrent()
        photoConnectJob = scope.launch {
            try {
                if (!active()) return@launch
                _photoSyncStatus.value = ProductPhotoSyncStatus.Syncing
                repository.withRemoteSubmissions(shop, ::active) {
                    val drive = driveTransports.forProductPhotos(token) { check(active()) }
                    receiver.connect(datasetId, member, drive, ::active)
                }
                if (active()) photoConnection.value++
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: PrivatePhotoAccountMismatch) {
                if (active()) _photoSyncStatus.value = ProductPhotoSyncStatus.AccountMismatch
            } catch (failure: FirebaseFirestoreException) {
                if (active()) _photoSyncStatus.value = if (failure.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                    ProductPhotoSyncStatus.AccountMismatch
                } else {
                    ProductPhotoSyncStatus.Retry
                }
            } catch (_: Exception) {
                if (active()) _photoSyncStatus.value = ProductPhotoSyncStatus.Retry
            }
        }
    }

    private suspend fun observeSync(name: String, observe: suspend () -> Unit) {
        try {
            observe()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: ShopReplaced) {
            // The repository publishes the next generation.
        } catch (failure: Exception) {
            Timber.w("%s sync observation ended (%s)", name, failure.javaClass.simpleName)
        }
    }
}
