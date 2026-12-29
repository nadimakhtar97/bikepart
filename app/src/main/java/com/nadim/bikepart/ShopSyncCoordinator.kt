package com.nadim.bikepart

import com.nadim.bikepart.diagnostics.DiagnosticEvent
import com.nadim.bikepart.diagnostics.diagnosticEvents
import com.nadim.bikepart.shop.LiveEditCounts
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestoreException
import com.nadim.bikepart.shop.DriveTransportFactory
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.ShopReplaced
import com.nadim.bikepart.shop.StockSyncOutboxRow
import com.nadim.bikepart.sync.OfflineSaleReview
import com.nadim.bikepart.sync.PrivatePhotoAccountMismatch
import com.nadim.bikepart.sync.ProductPhotoSyncStatus
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.StockSyncAdminState
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import com.nadim.bikepart.sync.ManagedPhotoMode
import com.nadim.bikepart.sync.ManagedPhotoProgress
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
    val edits: LiveEditCounts = LiveEditCounts(),
)

/** Runs the live sync paths for the foreground shop and applies their outcomes to the active generation. */
internal class ShopSyncCoordinator @Inject constructor(
    private val repository: ShopRepository,
    private val session: ShopSession,
    private val driveTransports: DriveTransportFactory,
    private val auth: FirebaseAuth,
    private val outbox: OutboxSyncCoordinator,
    private val outboxScheduler: OutboxSyncScheduler,
) {
    val stockReceiver by lazy { session.stockSync() }
    private val photoReceiver by lazy { session.privateProductPhotoSync() }
    private val liveReceiver by lazy { session.liveShopSync() }

    private val _stockSync = MutableStateFlow(StockSyncOverview())
    val stockSync = _stockSync.asStateFlow()
    val primaryCheckoutStatus = outbox.primaryCheckoutStatus
    private val _photoSyncStatus = MutableStateFlow(ProductPhotoSyncStatus.Connect)
    val photoSyncStatus = _photoSyncStatus.asStateFlow()
    private val _managedPhotoMode = MutableStateFlow<ManagedPhotoMode?>(null)
    val managedPhotoMode = _managedPhotoMode.asStateFlow()
    private val _liveSync = MutableStateFlow(LiveSyncOverview())
    val liveSync = _liveSync.asStateFlow()
    private val photoConnection = MutableStateFlow(0L)
    private var photoConnectJob: Job? = null

    fun reset() {
        photoConnectJob?.cancel()
        _stockSync.value = StockSyncOverview()
        outbox.resetPrimaryCheckoutStatus()
        _photoSyncStatus.value = ProductPhotoSyncStatus.Connect
        _managedPhotoMode.value = null
        _liveSync.value = LiveSyncOverview()
    }

    suspend fun observe(readyShop: StateFlow<Shop?>, access: StateFlow<ShopAccess>, accessRevision: () -> Long,
        setup: StateFlow<com.nadim.bikepart.sync.PhoneSetup?> = kotlinx.coroutines.flow.MutableStateFlow(com.nadim.bikepart.sync.PhoneSetup.Ready),
        serverProof: StateFlow<Boolean> = MutableStateFlow(true)) {
        combine(readyShop, access, setup, serverProof) { shop, account, phoneSetup, proof -> Triple(shop, account, phoneSetup) to proof }
            .collectLatest { (state, proof) ->
            val (shop, account, phoneSetup) = state
            if (shop == null || phoneSetup != com.nadim.bikepart.sync.PhoneSetup.Ready) return@collectLatest // #156: no sync before setup Ready
            val revision = accessRevision()
            fun active() = repository.isCurrent(shop) && readyShop.value === shop &&
                access.value == account && accessRevision() == revision && serverProof.value == proof
            val member = account.membership
            val verified = account.status == ShopAccess.Status.Verified && proof
            coroutineScope {
                shop.confirmLegacyPhotoMode(false)
                _managedPhotoMode.value = null
                if (verified && member != null) {
                    if (session.managedPhotosEnabled) launch { observeManagedPhotos(shop, member, ::active) }
                    else if (member.role == ShopRole.Admin && shop.managedPhotoState() == null)
                        launch { observePhotos(shop, member, ::active) }
                }
                if (!session.primaryCheckoutEnabled && !session.sharedCheckoutShop) launch { observeStockOverview(shop, verified && member?.role == ShopRole.Admin, ::active) }
                if (member != null && verified && session.primaryCheckoutEnabled) launch {
                    observePrimaryCheckout(shop, member, ::active)
                }
                if (member != null && verified && !session.primaryCheckoutEnabled && !session.sharedCheckoutShop) launch {
                    val receiver = stockReceiver ?: return@launch
                    observeSync("stock") {
                        repository.withRemoteSubmissions(shop, ::active) {
                            receiver.listen(shop, member, ::active)
                        }
                    }
                }
                if (verified && member != null) launch {
                    val receiver = liveReceiver ?: return@launch
                    observeSync("live_records") {
                        repository.withRemoteSubmissions(shop, ::active) {
                            receiver.listen(shop, shop.snapshot().datasetId, member, ::active)
                        }
                    }
                }
                if (verified && member != null) launch {
                    val receiver = session.customerContactSync() ?: return@launch
                    observeSync("customer_contacts") {
                        repository.withRemoteSubmissions(shop, ::active) { receiver.listen(shop, shop.datasetId(), member, ::active) }
                    }
                }
                if (account.uid != null && verified) launch {
                    observeSync("outbox") {
                        combine(shop.observeStockSyncOutbox().distinctUntilChanged(),
                            shop.observePublicCatalogProgress().distinctUntilChanged(),
                            shop.observeLiveProductOutbox(), shop.observeCustomerContactOutbox()) { _, _, _, _ -> Unit }
                            .combine(shop.observeManagedPhotoPending()) { _, _ -> Unit }
                            .conflate().collect {
                                if (active()) outbox.drain(shop) { active() && session.outboxActor()?.uid == account.uid }
                            }
                    }
                }
                if (account.uid != null) launch { observeLiveOverview(shop, account.uid, verified, ::active) }
            }
        }
    }

    /** Server wake hints and local work share OutboxSyncCoordinator's mutex.
     * Drain multiple bounded pages while making progress, but never poll a
     * waiting secondary request in a hot loop. WorkManager covers restart. */
    private suspend fun observePrimaryCheckout(shop: Shop, member: ShopMembership, active: () -> Boolean) {
        while (active()) {
            try {
                session.primaryCheckoutWake(member, active).collect {
                    if (!active()) return@collect
                    do {
                        val retry = outbox.drain(shop, active)
                        if (retry) scheduleOutboxRecovery()
                        val catchUp = retry && outbox.primaryCheckoutStatus.value?.catchUp == true
                        if (catchUp && active()) delay(100)
                    } while (active() && catchUp)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Timber.w("step=primary_wake outcome=retry reason=remote")
            }
            if (active()) delay(2_000)
        }
    }

    private suspend fun observeLiveOverview(shop: Shop, actorUid: String, verified: Boolean, active: () -> Boolean) {
        val held = shop.observeHeldLiveProductIntents()
        held.combine(shop.snapshots.map { it.datasetId }.distinctUntilChanged()) { count, datasetId ->
            count to datasetId
        }.collectLatest { (_, datasetId) ->
            if (!active()) return@collectLatest
            val marker = try {
                if (verified) session.liveMarker(datasetId) else null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            val enrolled = session.hasLiveProductEnrollment(shop, actorUid)
            shop.observeLiveEditCounts(datasetId, actorUid).collect { edits ->
                if (active()) {
                    val previous = _liveSync.value
                    val next = LiveSyncOverview(marker != null, enrolled, edits)
                    if (previous.active != next.active) diagnosticEvents.record(
                        if (next.active) DiagnosticEvent.LIVE_SYNC_ACTIVE else DiagnosticEvent.LIVE_SYNC_INACTIVE,
                    )
                    if (next.edits.rejected > previous.edits.rejected) diagnosticEvents.record(DiagnosticEvent.LIVE_SYNC_REJECTED)
                    _liveSync.value = next
                }
            }
        }
    }

    fun scheduleOutboxRecovery() {
        try {
            outboxScheduler.enqueue()
        } catch (failure: Exception) {
            Timber.w("step=schedule outcome=failed reason=unknown")
        }
    }

    private suspend fun observeStockOverview(shop: Shop, admin: Boolean, active: () -> Boolean) {
        val remoteStatus = if (admin) stockReceiver?.observeAdminState()
            ?.onStart { emit(StockSyncAdminState()) }
            ?.catch { failure ->
                Timber.w("step=stock_review outcome=failed reason=unknown")
            }
        else null
        observeSync("stock_review_state") {
            combine(shop.observeStockSyncOutbox(), remoteStatus ?: flowOf(StockSyncAdminState())) { rows, remote ->
                StockSyncOverview(
                    pending = rows.count { it.conflict == null },
                    pendingOfflineSales = rows.count { it.kind == "sale" },
                    conflicts = rows.filter { it.conflict != null },
                    activeOfflineDesignationId = remote.activeDesignationId,
                    offlineSaleReviews = remote.offlineSaleReviews,
                )
            }.collect {
                if (active()) {
                    if (it.conflicts.size > _stockSync.value.conflicts.size) diagnosticEvents.record(DiagnosticEvent.STOCK_SYNC_REJECTED)
                    _stockSync.value = it
                }
            }
        }
    }

    /** Bounded rechecks ensure an explicit legacy probe cannot outlive a later mode change.
     * Managed foreground and WorkManager drains share the same operation mutex. */
    private suspend fun observeManagedPhotos(shop: Shop, member: ShopMembership, active: () -> Boolean) {
        while (active()) {
            try {
                val mode = outbox.withManagedPhotoLock {
                    repository.withRemoteSubmissions(shop, active) {
                        val sync = session.managedPhotoSync(shop.datasetId(), member, active)
                            ?: return@withRemoteSubmissions ManagedPhotoMode.Blocked
                        val mode = sync.prepare(shop, member, active)
                        if (active()) _managedPhotoMode.value = mode
                        if (mode == ManagedPhotoMode.Managed) sync.runPrepared(shop, member, active) { progress ->
                            if (active()) _photoSyncStatus.value = when (progress) {
                                ManagedPhotoProgress.Ready -> ProductPhotoSyncStatus.Ready
                                ManagedPhotoProgress.Syncing -> ProductPhotoSyncStatus.Syncing
                                ManagedPhotoProgress.Connect -> ProductPhotoSyncStatus.Connect
                                ManagedPhotoProgress.CapacityFull -> ProductPhotoSyncStatus.StorageFull
                                else -> ProductPhotoSyncStatus.Retry
                            }
                        }
                        mode
                    }
                }
                if (!active()) return
                if (mode == ManagedPhotoMode.Legacy && member.role == ShopRole.Admin) {
                    withTimeoutOrNull(60_000) { observePhotos(shop, member, active) }
                } else {
                    if (mode == ManagedPhotoMode.Blocked) { _managedPhotoMode.value = mode; _photoSyncStatus.value = ProductPhotoSyncStatus.Retry }
                    delay(60_000)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: ShopReplaced) { return }
            catch (_: Exception) {
                if (active()) { _managedPhotoMode.value = ManagedPhotoMode.Blocked; _photoSyncStatus.value = ProductPhotoSyncStatus.Retry }
                delay(60_000)
            } finally { shop.confirmLegacyPhotoMode(false) }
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
                Timber.w("step=photos outcome=failed reason=unknown")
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
                    val drive = driveTransports.forProductPhotos(token, datasetId, member.uid,
                        auth.currentUser?.takeIf { it.uid == member.uid }?.email) { check(active()) }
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
            Timber.w("step=$name outcome=failed reason=unknown")
        }
    }
}
