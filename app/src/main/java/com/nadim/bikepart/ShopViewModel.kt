package com.nadim.bikepart

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.work.WorkInfo
import com.google.firebase.auth.FirebaseAuth
import com.nadim.bikepart.printing.LabelPrinter
import com.nadim.bikepart.printing.UsbLabelPrinter
import androidx.lifecycle.viewModelScope
import com.nadim.bikepart.shop.*
import com.nadim.bikepart.sync.ProductPhotoSyncStatus
import com.nadim.bikepart.sync.CatalogConflictReview
import com.nadim.bikepart.sync.CatalogDecision
import com.nadim.bikepart.sync.CatalogSyncStatus
import com.nadim.bikepart.sync.LOCAL_ONLY_DUPLICATE
import com.nadim.bikepart.sync.SellingPriceSync
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.OfflineCheckoutDevice
import com.nadim.bikepart.sync.SharedShop
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.visibleTo
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.yield
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import timber.log.Timber

data class CartDraft(val cart: Cart, val customer: String = cart.customer,
    val quantities: Map<String, String> = cart.lines.associate { it.productId to it.quantity.toString() }, val dirty: Boolean = false)

internal data class CatalogSyncOverview(
    val pending: Int = 0,
    val localConflicts: Int = 0,
    val localOnlyProducts: Int = 0,
    val reviews: List<CatalogConflictReview>? = null,
    val lastSuccessfulSync: Long? = null,
    val cutoverProductIds: Set<String> = emptySet(),
)

internal data class StockSyncOverview(
    val pending: Int = 0,
    val pendingOfflineSales: Int = 0,
    val conflicts: List<StockSyncOutboxRow> = emptyList(),
    val activeOfflineDesignationId: String? = null,
    val offlineSaleReviews: List<com.nadim.bikepart.sync.OfflineSaleReview> = emptyList(),
)

internal data class SalesReadSession(val shop: Shop, val member: ShopMembership)

class ShopError(val message: String, val field: ProductField? = null, val similar: Boolean = false, val definitionId: String? = null)
enum class DriveAction { Connect, Publish, ListRestorePoints, ValidateRestore, ReviewPhone, ActivatePhone, CheckPhone, InspectStorage, CleanupStorage }
@HiltViewModel
class ShopViewModel @Inject internal constructor(
    @param:ApplicationContext private val context: Context,
    private val shopRepository: ShopRepository,
    private val shopSession: ShopSession,
    private val automaticBackup: AutomaticBackup,
    private val driveTransports: DriveTransportFactory,
    private val sellingPriceSync: Provider<SellingPriceSync>,
    private val offlineDevice: Provider<OfflineCheckoutDevice>,
    internal val auth: FirebaseAuth,
    internal val sharedShop: SharedShop,
    internal val usbLabelPrinterFactory: UsbLabelPrinter.Factory,
    private val labelPrinter: Provider<LabelPrinter>,
) : ViewModel() {
    internal fun createLabelPrinter(): LabelPrinter = labelPrinter.get()

    private var shop: Shop? = null
    private val readyShop = kotlinx.coroutines.flow.MutableStateFlow<Shop?>(null)
    private val _shopOpenError = kotlinx.coroutines.flow.MutableStateFlow<ShopError?>(null)
    internal val shopOpenError = _shopOpenError.asStateFlow()
    val driveStatus = kotlinx.coroutines.flow.MutableStateFlow<DriveBackupStatus?>(null)
    val driveBusy = kotlinx.coroutines.flow.MutableStateFlow(false)
    val backupStorage = kotlinx.coroutines.flow.MutableStateFlow<BackupStorage?>(null)
    val cleanupComplete = kotlinx.coroutines.flow.MutableStateFlow(false)
    val storageProgress = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    fun storageDriveAction(transport: DriveTransport, action: DriveAction) = driveOperation { performStorageAction(transport, action) }
    private suspend fun performStorageAction(transport: DriveTransport, action: DriveAction) {
        val reviewed = backupStorage.value
        backupStorage.value = null; cleanupComplete.value = false
        storageProgress.value = context.getString(R.string.verifying_backup_storage_and_protected_recovery)
        try {
            when (action) {
                DriveAction.InspectStorage -> backupStorage.value = shop!!.driveBackup.inspectStorage(transport)
                DriveAction.CleanupStorage -> {
                    storageProgress.value = context.getString(R.string.cleaning_reviewed_history_interrupted_work_can)
                    backupStorage.value = shop!!.driveBackup.cleanupStorage(transport, requireNotNull(reviewed) { context.getString(R.string.inspect_backup_storage_first) })
                    clearStagedRestore(); selectedRestore.value = null; restorePoints.value = null
                    cleanupComplete.value = true
                }
                else -> error(context.getString(R.string.choose_a_backup_storage_action))
            }
        } finally { storageProgress.value = null }
    }
    val phoneReplacement = kotlinx.coroutines.flow.MutableStateFlow<PhoneReplacement?>(null)
    fun cancelPhoneReplacement() { if (!driveBusy.value) phoneReplacement.value = null }
    fun retirePhone() = driveOperation {
        shop!!.driveBackup.retireInstallation(confirmed = true)
        phoneReplacement.value = null
    }
    fun phoneDriveAction(transport: DriveTransport, action: DriveAction) = driveOperation { performPhoneAction(transport, action) }
    private suspend fun performPhoneAction(transport: DriveTransport, action: DriveAction) {
        backupStorage.value = null; cleanupComplete.value = false
        when (action) {
            DriveAction.ReviewPhone -> {
                phoneReplacement.value = null
                phoneReplacement.value = shop!!.driveBackup.previewReplacement(transport)
            }
            DriveAction.ActivatePhone -> {
                shop!!.driveBackup.activateReplacement(transport, requireNotNull(phoneReplacement.value) { context.getString(R.string.review_replacement_first) }, oldInstallationRetired = true)
                phoneReplacement.value = null
                automaticBackup.reconcile(shop!!, policyChanged = true)
            }
            DriveAction.CheckPhone -> {
                shop!!.driveBackup.requireActivePhone(transport)
                phoneReplacement.value = null
                automaticBackup.reconcile(shop!!)
            }
            else -> error(context.getString(R.string.choose_a_phone_action))
        }
    }
    val driveUploading = kotlinx.coroutines.flow.MutableStateFlow(false)
    val backgroundCapture = kotlinx.coroutines.flow.MutableStateFlow<Pair<Long, Long>?>(null)
    fun setBackupMobileData(allowed: Boolean) = driveOperation {
        shop!!.driveBackup.setAllowMobileData(allowed)
        automaticBackup.reconcile(shop!!, policyChanged = true)
    }
    val driveError = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val driveFolders = kotlinx.coroutines.flow.MutableStateFlow<List<DriveEntry>>(emptyList())
    val driveAccount = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val restorePoints = kotlinx.coroutines.flow.MutableStateFlow<List<RestorePoint>?>(null)
    val selectedRestore = kotlinx.coroutines.flow.MutableStateFlow<RestorePoint?>(null)
    val restoreValidated = kotlinx.coroutines.flow.MutableStateFlow(false)
    val restoreComplete = kotlinx.coroutines.flow.MutableStateFlow(false)
    val recoveryCapture = kotlinx.coroutines.flow.MutableStateFlow<LocalCapture?>(null)
    private var stagedRestore: ValidatedRestore? = null
    private var driveTransport: GoogleDriveTransport? = null
    fun driveAuthorizing() { if (isAdmin) { driveBusy.value = true; driveError.value = null } }
    fun driveFailure(message: String) { driveBusy.value = false; driveError.value = message }
    fun authorizedDrive(account: String, token: String, action: DriveAction, fullMetadataAccess: Boolean = false) {
        val transport = driveTransports.forBackup(token, fullMetadataAccess)
        driveOperation {
            if (action != DriveAction.Connect) {
                require(shop!!.driveBackup.status().target?.account == account) { context.getString(R.string.backup_account_changed_reconnect_the_chosen) }
            }
            when (action) {
                DriveAction.Publish -> shop!!.driveBackup.publish(transport) { revision, capturedAt ->
                    driveStatus.value = driveStatus.value?.copy(pending = true, pendingRevision = revision, pendingCapturedAt = capturedAt)
                }
                DriveAction.ListRestorePoints -> discoverRestorePoints(transport)
                DriveAction.ValidateRestore -> prepareSelectedRestore(transport)
                DriveAction.InspectStorage, DriveAction.CleanupStorage -> performStorageAction(transport, action)
                DriveAction.ReviewPhone, DriveAction.ActivatePhone, DriveAction.CheckPhone -> performPhoneAction(transport, action)
                DriveAction.Connect -> {
                    driveTransport = transport; driveAccount.value = account
                    driveFolders.value = transport.folders()
                }
            }
        }
    }
    fun selectRestorePoint(point: RestorePoint) {
        if (!isAdmin || driveBusy.value) return
        clearStagedRestore()
        selectedRestore.value = point
        driveError.value = null
    }
    fun loadRestorePoints(transport: DriveTransport) = driveOperation { discoverRestorePoints(transport) }
    fun validateSelectedRestore(transport: DriveTransport) = driveOperation { prepareSelectedRestore(transport) }
    fun activateSelectedRestore() {
        if (!isAdmin || driveBusy.value || busy.value || backupBusy.value || shop == null) return
        busy.value = true
        driveOperation {
            try {
                require(cartDraft.value?.dirty != true) { context.getString(R.string.save_or_reload_the_unfinished_cart) }
                val previous = requireNotNull(shop)
                recoveryCapture.value = previous.activateRestore(requireNotNull(stagedRestore) { context.getString(R.string.validate_a_restore_point_first) }, confirmed = true)
                localCapture.value = null
                clearStagedRestore(); selectedRestore.value = null; restorePoints.value = null
                phoneReplacement.value = null
                backupStorage.value = null; cleanupComplete.value = false
                driveAccount.value = null; driveTransport = null; driveFolders.value = emptyList()
                cartAutosave?.cancel(); cartDraft.value = null
                val reopened = shopRepository.currentShop()
                try { automaticBackup.reconcile(reopened, policyChanged = true) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { /* Startup reconciliation retries the durable uncovered generation. */ }
                restoreComplete.value = true
            } finally { busy.value = false }
        }
    }
    private suspend fun discoverRestorePoints(transport: DriveTransport) {
        clearStagedRestore(); selectedRestore.value = null; restorePoints.value = null
        backupStorage.value = null; cleanupComplete.value = false
        phoneReplacement.value = null
        restorePoints.value = shop!!.driveBackup.restorePoints(transport)
    }
    private suspend fun prepareSelectedRestore(transport: DriveTransport) {
        clearStagedRestore()
        stagedRestore = shop!!.driveBackup.validateRestore(transport, requireNotNull(selectedRestore.value) { context.getString(R.string.choose_a_restore_point_first) })
        restoreValidated.value = true
    }
    private fun clearStagedRestore() {
        restoreValidated.value = false
        restoreComplete.value = false
        stagedRestore?.close(); stagedRestore = null
    }
    fun selectDriveFolder(folder: DriveEntry) = driveOperation {
        connectDriveFolder(folder)
    }
    fun createDriveFolder(name: String) = driveOperation {
        val folder = requireNotNull(driveTransport).createFolder(name)
        connectDriveFolder(folder)
    }
    private suspend fun connectDriveFolder(folder: DriveEntry) {
        shop!!.driveBackup.connect(DriveTarget(requireNotNull(driveAccount.value), folder.id, folder.name))
        automaticBackup.reconcile(shop!!)
        driveAccount.value = null; driveFolders.value = emptyList(); driveTransport = null
        clearStagedRestore(); selectedRestore.value = null; restorePoints.value = null
        backupStorage.value = null; cleanupComplete.value = false
    }
    private fun driveOperation(block: suspend () -> Unit) {
        if (!isAdmin) return
        driveBusy.value = true; driveError.value = null
        driveJob = viewModelScope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { driveError.value = error.message ?: context.getString(R.string.drive_backup_failed_retry_or_repair) }
            finally { driveStatus.value = shop?.driveBackup?.status(); driveBusy.value = false }
        }
    }
    private val _state = kotlinx.coroutines.flow.MutableStateFlow<ShopSnapshot?>(null)
    val state = _state.asStateFlow()
    private val _access = kotlinx.coroutines.flow.MutableStateFlow(ShopAccess())
    internal val access = _access.asStateFlow()
    internal val stockHistory = StockHistoryReader(readyShop, access)
    internal val barcodeHistory = BarcodeHistoryReader(readyShop, access)
    private var latestSnapshot: ShopSnapshot? = null
    @Volatile private var accessRevision = 0L
    private var writeJob: Job? = null
    private var driveJob: Job? = null
    private var captureJob: Job? = null
    private var exportJob: Job? = null
    private val _sellingPriceStatuses = kotlinx.coroutines.flow.MutableStateFlow<Map<String, SellingPriceSyncStatus>>(emptyMap())
    internal val sellingPriceStatuses = _sellingPriceStatuses.asStateFlow()
    private val photoSync by lazy { shopSession.privateProductPhotoSync() }
    private val photoSyncConnection = kotlinx.coroutines.flow.MutableStateFlow(0L)
    private val _photoSyncStatus = kotlinx.coroutines.flow.MutableStateFlow(ProductPhotoSyncStatus.Connect)
    internal val photoSyncStatus = _photoSyncStatus.asStateFlow()
    private var photoConnectJob: Job? = null

    private val catalogReceiver by lazy { shopSession.roomCatalogSync() }
    private val stockReceiver by lazy { shopSession.stockSync() }
    private val _catalogSync = kotlinx.coroutines.flow.MutableStateFlow(CatalogSyncOverview())
    internal val catalogSync = _catalogSync.asStateFlow()
    private val _stockSync = kotlinx.coroutines.flow.MutableStateFlow(StockSyncOverview())
    internal val stockSync = _stockSync.asStateFlow()
    internal val offlineDeviceDesignationId: String
        get() = offlineDevice.get().designationId

    private val _checkoutReceipt = kotlinx.coroutines.flow.MutableStateFlow<Sale?>(null)
    internal val checkoutReceipt = _checkoutReceipt.asStateFlow()
    private var checkoutReceiptWatch: Job? = null
    internal val salesReadSession = combine(readyShop, access.map { it.membership }.distinctUntilChanged()) { current, member ->
        if (current != null && member?.allows(ShopPermission.ReadSales) == true) SalesReadSession(current, member)
        else null
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)

    private fun watchCheckoutReceipt(cartId: String) {
        val current = readyShop.value ?: return
        val revision = accessRevision
        val actor = access.value.membership?.takeIf { it.allows(ShopPermission.Checkout) } ?: return
        if (state.value?.carts?.none { it.id == cartId } != false) return
        clearCheckoutReceipt()
        checkoutReceiptWatch = viewModelScope.launch {
            try {
                current.observeOfflineCheckoutReceipt(cartId, actor.uid, offlineDeviceDesignationId).collect { sale ->
                    if (sale != null && current === readyShop.value && revision == accessRevision) {
                        _checkoutReceipt.value = sale
                    }
                }
            } catch (_: ShopReplaced) { /* The active generation observer clears checkout state. */ }
        }
    }

    private fun clearCheckoutReceipt() {
        checkoutReceiptWatch?.cancel()
        checkoutReceiptWatch = null
        _checkoutReceipt.value = null
    }
    internal fun refreshAccess() = accessObserver.refresh()

    private val isAdmin get() = _access.value.membership?.role == ShopRole.Admin

    internal fun can(permission: ShopPermission): Boolean =
        _access.value.membership?.allows(permission) == true

    private fun updateAccess(next: ShopAccess) {
        val previous = _access.value
        if (previous.uid != next.uid || previous.membership != next.membership) {
            accessRevision++
            writeJob?.cancel()
            driveJob?.cancel()
            photoConnectJob?.cancel()
            _photoSyncStatus.value = ProductPhotoSyncStatus.Connect
            captureJob?.cancel()
            exportJob?.cancel()
            cartAutosave?.cancel()
            afterCartSave = null
            cartDraft.value = null
            clearCheckoutReceipt()
            _sellingPriceStatuses.value = emptyMap()
            _catalogSync.value = CatalogSyncOverview()
            error.value = null
            driveTransport = null
            driveAccount.value = null
            driveFolders.value = emptyList()
            backupStorage.value = null
            cleanupComplete.value = false
            phoneReplacement.value = null
            restorePoints.value = null
            selectedRestore.value = null
            clearStagedRestore()
            exportedCaptureId.value = null
            backupSaved.value = false
            backupError.value = null
        }
        _state.value = latestSnapshot?.visibleTo(next.membership)
        _access.value = next
    }

    private fun publishSnapshot(snapshot: ShopSnapshot) {
        latestSnapshot = snapshot
        _state.value = snapshot.visibleTo(_access.value.membership)
    }

    val error = kotlinx.coroutines.flow.MutableStateFlow<ShopError?>(null)
    val busy = kotlinx.coroutines.flow.MutableStateFlow(false)
    val backupBusy = kotlinx.coroutines.flow.MutableStateFlow(false)
    val localCapture = kotlinx.coroutines.flow.MutableStateFlow<LocalCapture?>(null)
    val backupError = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val backupSaved = kotlinx.coroutines.flow.MutableStateFlow(false)
    val exportedCaptureId = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val cartDraft = kotlinx.coroutines.flow.MutableStateFlow<CartDraft?>(null)
    private var cartAutosave: Job? = null
    private var afterCartSave: (() -> Unit)? = null

    fun openCart(id: String) {
        if (!can(ShopPermission.Checkout)) return
        cartAutosave?.cancel()
        cartDraft.value = state.value?.carts?.find { it.id == id }?.let { CartDraft(it) }
        error.value = null
    }

    fun editCart(customer: String? = null, productId: String? = null, quantity: String? = null) {
        if (!can(ShopPermission.Checkout)) return
        val draft = cartDraft.value ?: return
        cartDraft.value = draft.copy(customer = customer ?: draft.customer,
            quantities = if (productId != null && quantity != null) draft.quantities + (productId to quantity) else draft.quantities, dirty = true)
        error.value = null
        cartAutosave?.cancel()
        cartAutosave = viewModelScope.launch { delay(450); flushCart() }
    }

    /** Navigation and checkout use this same save barrier; failed drafts stay visible. */
    fun flushCart(done: (() -> Unit)? = null) {
        if (!can(ShopPermission.Checkout)) return
        if (done != null) afterCartSave = done
        cartAutosave?.cancel()
        if (busy.value) return
        val draft = cartDraft.value
        if (draft == null || !draft.dirty) { finishCartSave(); return }
        var committedVersion = draft.cart.editVersion
        write(ShopPermission.Checkout, { committedVersion = saveCart(draft.cart.id, draft.cart.editVersion, draft.customer, draft.quantities) }, {
            val committed = state.value?.carts?.find { it.id == draft.cart.id } ?: throw StaleCart(context.getString(R.string.this_cart_changed_reload_the_saved))
            // Never rebase a buffered draft over another writer's intervening edit.
            if (committed.editVersion != committedVersion) throw StaleCart(context.getString(R.string.this_cart_changed_reload_the_saved))
            val latest = cartDraft.value ?: draft
            val pending = latest.customer != draft.customer || latest.quantities != draft.quantities
            val quantities = latest.quantities.filter { (id, value) ->
                committed.lines.any { it.productId == id } || value != draft.quantities[id]
            }
            cartDraft.value = latest.copy(cart = committed, quantities = quantities, dirty = pending)
            if (pending) {
                cartAutosave?.cancel()
                cartAutosave = viewModelScope.launch { yield(); flushCart() }
            } else finishCartSave()
        }, failed = { afterCartSave = null })
    }

    private fun refreshOpenCart(snapshot: ShopSnapshot) {
        val draft = cartDraft.value ?: return
        if (draft.dirty) return
        val saved = snapshot.carts.find { it.id == draft.cart.id } ?: return
        if (saved != draft.cart) cartDraft.value = CartDraft(saved)
    }

    private fun finishCartSave() {
        val done = afterCartSave
        afterCartSave = null
        done?.invoke()
    }

    fun reloadCart() {
        val id = cartDraft.value?.cart?.id ?: return
        cartAutosave?.cancel()
        write(ShopPermission.Checkout, { Unit }, { openCart(id) })
    }
    private val accessObserver = shopSession.observeShopAccess(::updateAccess)

    private fun observeSellingPriceSync() {
        val shopSession = combine(readyShop, access.map { it.membership }.distinctUntilChanged()) { current, member -> current to member }
        viewModelScope.launch {
            shopSession.collectLatest { (current, member) ->
                if (current != null && member != null) {
                    try {
                        current.observeCatalogReady().distinctUntilChanged().collectLatest { ready ->
                            if (!ready) sellingPriceSync.get().run(current, member)
                        }
                    } catch (_: ShopReplaced) { /* The shop observer reopens the active dataset. */ }
                }
            }
        }
        viewModelScope.launch {
            shopSession.collectLatest { (current, member) ->
                _sellingPriceStatuses.value = emptyMap()
                if (current != null && member != null) {
                    current.sellingPriceStatuses(member.uid, member.role == ShopRole.Admin).collect {
                        _sellingPriceStatuses.value = it
                    }
                }
            }
        }
    }

    internal fun resolveCatalogConflict(review: CatalogConflictReview, decision: CatalogDecision) {
        val receiver = catalogReceiver ?: return
        write(action = {
            require(receiver.resolve(review, decision)) {
                context.getString(R.string.catalog_review_changed)
            }
        })
    }

    private fun observeRoomCatalogSync() {
        val receiver = catalogReceiver ?: return
        val shopSession = combine(readyShop, access) { current, account -> current to account }
        viewModelScope.launch {
            shopSession.collectLatest { (current, account) ->
                _catalogSync.value = CatalogSyncOverview()
                if (current == null || account.membership?.role != ShopRole.Admin) return@collectLatest
                combine(current.observeCatalogMutations(), receiver.status, current.snapshots) { mutations, remote, snapshot ->
                    val status = remote.takeIf { it.actorUid == account.uid && it.datasetId == snapshot.datasetId }
                        ?: CatalogSyncStatus()
                    CatalogSyncOverview(
                        mutations.count { it.conflict == null },
                        mutations.count { it.conflict != null && it.conflict != LOCAL_ONLY_DUPLICATE && it.conflict != CUTOVER_LOCAL_RECORDS },
                        mutations.count { it.conflict == LOCAL_ONLY_DUPLICATE },
                        status.reviews,
                        status.lastSuccessfulSync ?: current.lastSuccessfulCatalogSync(snapshot.datasetId),
                        mutations.filter { it.conflict == CUTOVER_LOCAL_RECORDS }.flatMap { it.edits() }
                            .mapNotNull { it.key.takeIf { key -> key.startsWith("products-") }?.removePrefix("products-") }
                            .toSet(),
                    )
                }.collect { _catalogSync.value = it }
            }
        }
        viewModelScope.launch {
            shopSession.collectLatest { (current, account) ->
                val member = account.membership
                if (current != null && member != null && account.status == ShopAccess.Status.Verified) {
                    try {
                        val sessionRevision = accessRevision
                        receiver.run(current, member) {
                            readyShop.value === current && access.value == account && accessRevision == sessionRevision
                        }
                    } catch (_: ShopReplaced) {
                        // The shop observer reopens the active dataset.
                    } catch (failure: com.google.firebase.firestore.FirebaseFirestoreException) {
                        Timber.w("Catalog listener closed (%s)", failure.code)
                    }
                }
            }
        }
    }

    private fun observeStockSync() {
        val receiver = stockReceiver
        val shopSession = combine(readyShop, access) { current, account -> current to account }
        viewModelScope.launch {
            shopSession.collectLatest { (current, account) ->
                if (current == null) {
                    _stockSync.value = StockSyncOverview()
                    return@collectLatest
                }
                val member = account.membership
                val adminState = if (receiver != null && member?.role == ShopRole.Admin
                    && account.status == ShopAccess.Status.Verified
                ) receiver.observeAdminState() else kotlinx.coroutines.flow.flowOf(
                    com.nadim.bikepart.sync.StockSyncAdminState(),
                )
                try {
                    combine(current.observeStockSyncOutbox(), adminState) { rows, remote ->
                        StockSyncOverview(
                            pending = rows.count { it.conflict == null },
                            pendingOfflineSales = rows.count { it.kind == "sale" },
                            conflicts = rows.filter { it.conflict != null },
                            activeOfflineDesignationId = remote.activeDesignationId,
                            offlineSaleReviews = remote.offlineSaleReviews,
                        )
                    }.collectLatest { _stockSync.value = it }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Timber.w("Could not observe stock review state (%s)", failure.javaClass.simpleName)
                }
            }
        }
        if (receiver == null) return
        viewModelScope.launch {
            shopSession.collectLatest { (current, account) ->
                if (current == null) return@collectLatest
                val sessionRevision = accessRevision
                fun active() = readyShop.value === current && access.value == account && accessRevision == sessionRevision
                val member = account.membership
                if (member == null || account.status != ShopAccess.Status.Verified) {
                    if (account.status == ShopAccess.Status.Missing && account.uid != null) {
                        runCatching { receiver.submitRevokedOfflineSales(current, account.uid, ::active) }
                    }
                    return@collectLatest
                }
                try { receiver.run(current, member, ::active) }
                catch (_: ShopReplaced) { /* Reopen the active shop database. */ }
                catch (failure: com.google.firebase.firestore.FirebaseFirestoreException) {
                    Timber.w("Stock listener closed (%s)", failure.code)
                }
            }
        }
    }

    private fun observePrivateProductPhotos() {
        val receiver = photoSync ?: return
        viewModelScope.launch {
            combine(readyShop, access, photoSyncConnection) { current, account, _ -> current to account }
                .collectLatest { (current, account) ->
                    val member = account.membership
                    if (current == null || member?.role != ShopRole.Admin || account.status != ShopAccess.Status.Verified) return@collectLatest
                    val revision = accessRevision
                    fun active() = readyShop.value === current && access.value == account && accessRevision == revision
                    try { receiver.run(current, member, ::active) { if (active()) _photoSyncStatus.value = it } }
                    catch (_: ShopReplaced) { /* The shop observer reopens the active dataset. */ }
                    catch (failure: com.google.firebase.firestore.FirebaseFirestoreException) {
                        Timber.w("Product photo listener closed (%s)", failure.code)
                        if (active()) _photoSyncStatus.value = ProductPhotoSyncStatus.Retry
                    }
                }
        }
    }

    internal fun connectPrivateProductPhotos(uid: String, datasetId: String, token: String) {
        val receiver = photoSync ?: return
        val account = access.value
        val member = account.membership ?: return
        val current = readyShop.value ?: return
        val revision = accessRevision
        if (member.uid != uid || member.role != ShopRole.Admin || account.status != ShopAccess.Status.Verified ||
            state.value?.datasetId != datasetId || photoConnectJob?.isActive == true) return
        fun active() = readyShop.value === current && access.value == account && accessRevision == revision &&
            state.value?.datasetId == datasetId && auth.currentUser?.uid == uid
        photoConnectJob = viewModelScope.launch {
            try {
                _photoSyncStatus.value = ProductPhotoSyncStatus.Syncing
                val drive = driveTransports.forProductPhotos(token) { check(active()) }
                receiver.connect(datasetId, member, drive, ::active)
                if (active()) photoSyncConnection.value++
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (active()) _photoSyncStatus.value = ProductPhotoSyncStatus.Retry }
        }
    }

    init {
        observeSellingPriceSync()
        observeRoomCatalogSync()
        observeStockSync()
        observePrivateProductPhotos()
        viewModelScope.launch {
            automaticBackup.workInfos().collect { work ->
                val running = work.firstOrNull { it.state == WorkInfo.State.RUNNING }
                driveUploading.value = running != null
                backgroundCapture.value = running?.progress?.let { data ->
                    if (data.keyValueMap.containsKey("revision")) data.getLong("revision", 0) to data.getLong("capturedAt", 0) else null
                }
            }
        }
        viewModelScope.launch {
            while (true) {
                try { driveStatus.value = shop?.driveBackup?.status() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { driveError.value = context.getString(R.string.could_not_read_backup_status_check) }
                delay(2_000)
            }
        }
        viewModelScope.launch {
            shopRepository.openFailure.collect { failure ->
                _shopOpenError.value = failure?.let {
                    Timber.e(it, "Could not open shop database")
                    ShopError(context.getString(R.string.could_not_open_shop_reopen_the))
                }
            }
        }
        viewModelScope.launch {
            try { shopRepository.currentShop() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* The repository publishes the open failure. */ }
            shopRepository.activeShop.collectLatest(::observeShopGeneration)
        }
    }

    private suspend fun observeShopGeneration(current: Shop?) {
        // Room may reopen the same dataset with an older revision and the same record IDs.
        readyShop.value = null
        shop = null
        latestSnapshot = null
        _state.value = null
        writeJob?.cancel()
        photoConnectJob?.cancel()
        captureJob?.cancel()
        exportJob?.cancel()
        cartAutosave?.cancel()
        afterCartSave = null
        cartDraft.value = null
        clearCheckoutReceipt()
        _sellingPriceStatuses.value = emptyMap()
        _catalogSync.value = CatalogSyncOverview()
        _stockSync.value = StockSyncOverview()
        _photoSyncStatus.value = ProductPhotoSyncStatus.Connect
        error.value = null
        localCapture.value = null
        recoveryCapture.value = null
        exportedCaptureId.value = null
        backupSaved.value = false
        backupError.value = null

        if (current == null) return
        try {
            coroutineScope {
                launch {
                    try {
                        localCapture.value = current.latestLocalBackup()
                        recoveryCapture.value = current.restoreRecoveryCopy()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        backupError.value = context.getString(R.string.could_not_read_backup_status_check)
                    }
                }
                current.snapshots.collect {
                    if (!shopRepository.isCurrent(current)) return@collect
                    shop = current
                    publishSnapshot(it)
                    if (!busy.value) state.value?.let(::refreshOpenCart)
                    readyShop.value = current
                    try { automaticBackup.reconcile(current) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* Startup and periodic work reconcile missed hints. */ }
                }
            }
        } catch (_: ShopReplaced) { /* The repository publishes the next generation. */ }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            if (!shopRepository.isCurrent(current)) return
            Timber.e(error, "Could not observe shop database")
            shop = null
            readyShop.value = null
            _shopOpenError.value = ShopError(context.getString(R.string.could_not_open_shop_reopen_the))
        }
    }

    internal fun write(action: suspend Shop.() -> Unit, done: () -> Unit = {}, failed: () -> Unit = {}) =
        writeAuthorized(isAdmin, action, done, failed)

    internal fun write(permission: ShopPermission, action: suspend Shop.() -> Unit, done: () -> Unit = {}, failed: () -> Unit = {}) {
        val actor = _access.value.membership
        val commit: suspend Shop.() -> Unit = if (permission == ShopPermission.EditProducts && actor != null) {
            { writeCatalog(actor.uid, action) }
        } else action
        writeAuthorized(can(permission), commit, done, failed)
    }

    internal fun writeProduct(action: suspend Shop.(ShopMembership) -> Unit, done: () -> Unit) {
        val actor = _access.value.membership?.takeIf { it.allows(ShopPermission.EditProducts) } ?: return
        writeAuthorized(true, { writeCatalog(actor.uid) { action(actor) } }, done, {})
    }

    internal fun changeAppearance(appearance: Appearance) =
        writeAuthorized(_access.value.membership != null, { setAppearance(appearance) }, {}, {})

    internal fun completeCheckout(cart: Cart, version: Long, cash: String, done: () -> Unit) {
        if (state.value?.carts?.none { it.id == cart.id } != false) return
        val checkoutShop = readyShop.value ?: return
        var sale: Sale? = null
        val actorUid = access.value.membership?.uid ?: return
        watchCheckoutReceipt(cart.id)
        val commit: suspend Shop.() -> Unit = {
            sale = shopRepository.checkout(this, cart.id, version, cash, actorUid) {
                access.value.membership?.let { it.uid == actorUid && it.allows(ShopPermission.Checkout) } == true
            }
        }
        write(ShopPermission.Checkout, commit, {
            if (readyShop.value === checkoutShop) {
                _checkoutReceipt.value = sale
                done()
            }
        })
    }

    internal fun assignOfflineCheckout(designationId: String, quantities: Map<String, Long>,
        confirmReplacement: Boolean, done: () -> Unit, failed: () -> Unit) {
        readyShop.value ?: return
        val receiver = stockReceiver ?: return
        val datasetId = state.value?.datasetId?.takeIf { it.isNotBlank() } ?: return
        writeAuthorized(isAdmin, {
            receiver.assignOfflineAllocation(datasetId, designationId, quantities, confirmReplacement)
        }, done, failed)
    }

    internal fun reconcileOfflineSale(saleId: String, done: () -> Unit, failed: () -> Unit) {
        if (readyShop.value == null) return
        val member = access.value.membership?.takeIf { it.role == ShopRole.Admin } ?: return
        val receiver = stockReceiver ?: return
        writeAuthorized(true, {
            receiver.reconcileOfflineSale(this, saleId, member.uid) {
                access.value.membership?.uid == member.uid && access.value.membership?.role == ShopRole.Admin
            }
        }, done, failed)
    }

    internal fun retireOfflineCheckout(reconciliationConfirmed: Boolean, done: () -> Unit, failed: () -> Unit) {
        val current = readyShop.value ?: return
        val receiver = stockReceiver ?: return
        writeAuthorized(isAdmin, {
            receiver.retireOfflineCheckout(current.snapshot().datasetId, reconciliationConfirmed)
        }, done, failed)
    }

    internal fun retryStockChange(row: StockSyncOutboxRow) {
        val member = access.value.membership ?: return
        val permission = when (row.kind) {
            "sale" -> ShopPermission.Checkout
            "arrival" -> ShopPermission.ReceiveStock
            "correction" -> ShopPermission.CorrectStock
            else -> return
        }
        if (row.conflict != "permission-revoked" || row.actorUid != member.uid || !member.allows(permission)) return
        writeAuthorized(true, { retryStockSync(row.operationId) }, {}, {})
    }

    private fun writeAuthorized(authorized: Boolean, action: suspend Shop.() -> Unit, done: () -> Unit, failed: () -> Unit) {
        val current = shop ?: return
        if (!authorized || busy.value || !shopRepository.isCurrent(current)) return
        val revision = accessRevision
        busy.value = true
        error.value = null
        writeJob = viewModelScope.launch {
            var successful = false
            try {
                if (revision != accessRevision || !shopRepository.isCurrent(current)) return@launch
                action(current)
                val snapshot = current.snapshot()
                if (revision != accessRevision || !shopRepository.isCurrent(current)) return@launch
                publishSnapshot(snapshot)
                done()
                state.value?.let(::refreshOpenCart)
                successful = true
            }
            catch (e: CancellationException) { throw e }
            catch (_: ShopReplaced) { /* The stale write belongs to the previous generation. */ }
            catch (e: SimilarProduct) { error.value = ShopError(requireNotNull(e.message), similar = true) }
            catch (e: ShopValidation) { error.value = ShopError(requireNotNull(e.message), field = e.field, definitionId = e.definitionId) }
            catch (e: IllegalArgumentException) { error.value = ShopError(e.message ?: context.getString(R.string.check_the_entered_values)) }
            catch (e: Exception) {
                Timber.e(e, "Shop write failed")
                error.value = ShopError(context.getString(R.string.could_not_save_try_again))
            }
            finally { busy.value = false; if (!successful && revision == accessRevision && shopRepository.isCurrent(current)) failed() }
        }
    }
    suspend fun readPhoto(reference: PhotoReference): ByteArray? {
        if (!isAdmin) return null
        val revision = accessRevision
        return shop?.readPhoto(reference)?.takeIf { revision == accessRevision && isAdmin }
    }

    fun captureBackup() {
        if (!isAdmin) return
        val opened = shop ?: return
        if (backupBusy.value) return
        backupBusy.value = true
        exportedCaptureId.value = null
        backupError.value = null
        backupSaved.value = false
        captureJob = viewModelScope.launch {
            try { localCapture.value = opened.captureLocalBackup() }
            catch (e: CancellationException) { throw e }
            catch (failure: Exception) {
                Timber.w("Could not capture local backup (%s)", failure.javaClass.simpleName)
                backupError.value = context.getString(R.string.could_not_capture_local_backup_check)
            }
            finally { backupBusy.value = false }
        }
    }

    fun saveBackupCopy(uri: android.net.Uri, capture: LocalCapture) {
        if (!isAdmin || backupBusy.value) return
        backupBusy.value = true
        exportedCaptureId.value = capture.id
        backupError.value = null
        backupSaved.value = false
        exportJob = viewModelScope.launch {
            try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    LocalBackup.inspect(context, capture.file)
                    requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { output ->
                        capture.file.inputStream().use { it.copyTo(output) }
                    }
                }
                backupSaved.value = true
            } catch (e: CancellationException) { throw e }
            catch (failure: Exception) {
                Timber.w("Could not export local backup (%s)", failure.javaClass.simpleName)
                backupError.value = context.getString(R.string.could_not_save_the_copy_the)
            }
            finally { backupBusy.value = false }
        }
    }
    override fun onCleared() {
        accessObserver.close()
        clearStagedRestore()
    }
}
