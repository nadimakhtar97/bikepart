package com.nadim.bikepart

import com.nadim.bikepart.sync.mayRegisterPrimaryDevice
import android.content.Context
import com.google.firebase.firestore.FirebaseFirestoreException
import androidx.lifecycle.ViewModel
import androidx.work.WorkInfo
import com.google.firebase.auth.FirebaseAuth
import com.nadim.bikepart.printing.LabelPrinter
import com.nadim.bikepart.printing.UsbLabelPrinter
import com.nadim.bikepart.sync.SetupStage
import com.nadim.bikepart.sync.SetupReadReason
import kotlinx.coroutines.currentCoroutineContext
import com.nadim.bikepart.sync.SetupResult
import com.nadim.bikepart.sync.setupFailureFor
import com.nadim.bikepart.sync.PhoneSetupSession
import com.nadim.bikepart.sync.VerifiedShop
import com.nadim.bikepart.sync.SetupFailure
import com.nadim.bikepart.sync.PhoneSetup
import androidx.lifecycle.viewModelScope
import com.nadim.bikepart.shop.*
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.SharedShop
import com.nadim.bikepart.sync.ShopMember
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.allowsStockRequest
import com.nadim.bikepart.sync.catalogLifecycleRequestKinds
import com.nadim.bikepart.sync.stockRequestPermission
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.shop.labelContent
import com.nadim.bikepart.printing.PrinterSession
import com.nadim.bikepart.sync.visibleTo
import com.nadim.bikepart.ui.account.OnboardingValidator
import com.nadim.bikepart.ui.account.messageRes
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.yield
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import timber.log.Timber

data class CartDraft(val cart: Cart, val customer: String = cart.customer,
    val quantities: Map<String, String> = cart.lines.associate { it.productId to it.quantity.toString() }, val dirty: Boolean = false,
    val phone: String = cart.customerPhone, val touchedPhone: Boolean = false,
    val stale: Boolean = false, val touchedCustomer: Boolean = false, val touchedProducts: Set<String> = emptySet(),
    val address: String = cart.customerAddress, val touchedAddress: Boolean = false)

private class CartWriteConflict(val cartId: String, cause: StaleCart) : Exception(cause.message, cause)

/** Authorization state captured when photo consent starts; delivery must match this snapshot. */
internal data class ManagedPortableBackupSession(val source: com.nadim.bikepart.sync.ManagedPhotoScope, val client: com.nadim.bikepart.sync.PortableBackupClient, val shop: Shop, val member: ShopMembership, val current: () -> Boolean)

internal data class ManagedPhotoAccountSession(val client: com.nadim.bikepart.sync.ManagedPhotoClient, val current: () -> Boolean)

internal data class PhotoAuthorizationRequest(
    val uid: String,
    val datasetId: String,
    val account: ShopAccess,
    val shop: Shop,
    val revision: Long,
)

internal data class SetupPhotoAuthorizationRequest(
    val account: ShopAccess,
    val shop: Shop,
    val verified: VerifiedShop,
    val revision: Long,
    val setupSession: PhoneSetupSession,
)

class ShopError(val message: String, val field: ProductField? = null, val similar: Boolean = false, val definitionId: String? = null)
enum class DriveAction { Connect, Publish, ListRestorePoints, ValidateRestore, ReviewPhone, ActivatePhone, CheckPhone, InspectStorage, CleanupStorage }
@HiltViewModel
class ShopViewModel @Inject internal constructor(
    @param:ApplicationContext private val context: Context,
    private val shopRepository: ShopRepository,
    private val shopSession: ShopSession,
    private val automaticBackup: AutomaticBackup,
    private val driveTransports: DriveTransportFactory,
    private val syncCoordinator: ShopSyncCoordinator,
    internal val auth: FirebaseAuth,
    internal val sharedShop: SharedShop,
    internal val usbLabelPrinterFactory: UsbLabelPrinter.Factory,
    private val labelPrinter: Provider<LabelPrinter>,
) : ViewModel() {
    /** Capture the authorized generation. Revalidate on IO before local setup and each USB write. */
    internal fun printerSession(snapshot: ShopSnapshot, product: com.nadim.bikepart.shop.Product? = null): PrinterSession? {
        val opened = readyShop.value ?: return null
        val revision = accessRevision
        val content = product?.let { snapshot.labelContent(it) }
        return PrinterSession(opened.printerSelection(snapshot.datasetId)) {
            val latest = state.value
            isAdmin && revision == accessRevision && readyShop.value === opened &&
                latest != null && latest.datasetId == snapshot.datasetId && shopRepository.isCurrent(opened) &&
                (product == null || latest.products.singleOrNull { it.id == product.id && !it.deleted && !it.archived }
                    ?.let { latest.labelContent(it) } == content)
        }
    }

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
                cartAutosave?.cancel(); clearCustomerLookup(); cartDraft.value = null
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
            finally {
                try {
                    val current = shop
                    driveStatus.value = if (current != null && shopRepository.isCurrent(current)) current.driveBackup.status() else null
                } catch (_: ShopReplaced) {
                    // The active-generation observer will publish the new status.
                    driveStatus.value = null
                } finally { driveBusy.value = false }
            }
        }
    }
    private val _state = kotlinx.coroutines.flow.MutableStateFlow<ShopSnapshot?>(null)
    val state = _state.asStateFlow()
    private val _access = kotlinx.coroutines.flow.MutableStateFlow(ShopAccess())
    internal val access = _access.asStateFlow()

    /** Phone-setup gate (#156): null until first classified; shop UI/sync wait for Ready. */
    internal val phoneSetup = kotlinx.coroutines.flow.MutableStateFlow<PhoneSetup?>(null)
    internal val setupFailure = kotlinx.coroutines.flow.MutableStateFlow<SetupFailure?>(null)
    internal val setupPhotoConsent = kotlinx.coroutines.flow.MutableStateFlow<SetupPhotoAuthorizationRequest?>(null)
    internal val setupBusy = kotlinx.coroutines.flow.MutableStateFlow(false)
    private val workspaceServerVerified = kotlinx.coroutines.flow.MutableStateFlow(false)
    internal val verifiedWorkspaceAccess = workspaceServerVerified.asStateFlow()

    // Cached grants can authorize existing local work during a refresh. They
    // are not proof for a new online checkout (network is checked separately).
    private fun checkoutAccessStatus(): ShopAccess.Status = access.value.status.let {
        if (it == ShopAccess.Status.Verified && !workspaceServerVerified.value) ShopAccess.Status.Offline else it
    }
    private var setupJob: Job? = null
    private var setupSession = PhoneSetupSession()

    @OptIn(ExperimentalCoroutinesApi::class)
    internal val ownMemberProfile = combine(readyShop, access.map { it.uid }.distinctUntilChanged()) { shop, uid ->
        shop to uid
    }.flatMapLatest { (shop, uid) ->
        if (shop == null || uid == null) flowOf<MemberProfileRow?>(null) else shop.observeMemberProfile(uid)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    internal val onboardingBusy = kotlinx.coroutines.flow.MutableStateFlow(false)
    internal val onboardingError = kotlinx.coroutines.flow.MutableStateFlow<Int?>(null)
    internal val stockHistory = StockHistoryReader(readyShop, access)
    internal val barcodeHistory = BarcodeHistoryReader(readyShop, access)
    private var latestSnapshot: ShopSnapshot? = null
    @Volatile private var accessRevision = 0L
    private var writeJob: Job? = null
    private var driveJob: Job? = null
    private var captureJob: Job? = null
    private var exportJob: Job? = null
    internal val photoSyncStatus = syncCoordinator.photoSyncStatus
    internal val managedPhotoMode = syncCoordinator.managedPhotoMode
    internal val managedPhotosEnabled get() = shopSession.managedPhotosEnabled
    internal val liveSync = syncCoordinator.liveSync

    private val _checkoutReceipt = kotlinx.coroutines.flow.MutableStateFlow<Sale?>(null)
    internal val checkoutReceipt = _checkoutReceipt.asStateFlow()
    internal val primaryCheckoutEnabled get() = shopSession.primaryCheckoutEnabled
    internal val approvalHubEnabled get() = shopSession.approvalHubEnabled
    internal val adminGrantEnabled get() = shopSession.adminGrantEnabled
    private val adminGrantMutationMutex = kotlinx.coroutines.sync.Mutex()
    private val adminGrantIntents by lazy {
        com.nadim.bikepart.sync.AdminGrantIntentStore(java.io.File(context.noBackupFilesDir, "iam-grant-intents"))
    }
    private suspend fun <T> adminGrant(mutating: Boolean = false,
        action: suspend (com.nadim.bikepart.sync.AdminGrantWorkspace) -> T): T {
        val opened = requireNotNull(readyShop.value)
        val account = access.value
        val member = requireNotNull(account.membership)
        val revision = accessRevision
        fun current() = adminGrantEnabled && workspaceServerVerified.value && phoneSetup.value == PhoneSetup.Ready &&
            account.status == ShopAccess.Status.Verified && member.role == ShopRole.Admin && accessRevision == revision &&
            readyShop.value === opened && access.value == account && auth.currentUser?.uid == member.uid
        check(current())
        if (mutating) check(adminGrantMutationMutex.tryLock())
        return try {
            shopRepository.withAdminGrantWorkspace(opened, member, account.status, ::current, adminGrantIntents, action).also {
                if (!current()) throw CancellationException("IAM grant session changed")
            }
        } finally { if (mutating) adminGrantMutationMutex.unlock() }
    }
    internal suspend fun adminGrantSnapshot() = adminGrant { it.snapshot() }
    internal suspend fun submitAdminGrant(command: com.nadim.bikepart.sync.AdminGrantCommand) =
        adminGrant(mutating = true) { it.submit(command) }

    private val approvalMutationMutex = kotlinx.coroutines.sync.Mutex()
    private val _approvalBusy = kotlinx.coroutines.flow.MutableStateFlow(false)
    internal val approvalBusy = _approvalBusy.asStateFlow()

    /** Reverify the exact current account/generation before and after every
     * approval operation. Mutations have one owner even on repeated taps. */
    internal suspend fun <T> approvalHub(mutating: Boolean = false,
        action: suspend (com.nadim.bikepart.sync.ApprovalHubClient) -> T): T {
        val opened = requireNotNull(readyShop.value)
        val account = access.value
        val member = requireNotNull(account.membership)
        val revision = accessRevision
        fun current() = approvalHubEnabled && workspaceServerVerified.value && phoneSetup.value == PhoneSetup.Ready &&
            accessRevision == revision && readyShop.value === opened && access.value == account && auth.currentUser?.uid == member.uid
        check(current())
        if (mutating) {
            check(approvalMutationMutex.tryLock())
            _approvalBusy.value = true
        }
        return try {
            shopRepository.withApprovalHub(opened, member, account.status, ::current, action).also {
                if (!current()) throw CancellationException("Approval session changed")
            }
        } finally {
            if (mutating) {
                _approvalBusy.value = false
                approvalMutationMutex.unlock()
            }
        }
    }

    private val permissionChangeStore by lazy {
        com.nadim.bikepart.sync.PermissionChangeSubmissionStore(java.io.File(context.noBackupFilesDir, "approval-hub-permission-intents"))
    }
    internal suspend fun permissionChangeIntent(): com.nadim.bikepart.sync.PermissionChangeIntent? {
        val member = requireNotNull(access.value.membership)
        check(member.role == com.nadim.bikepart.sync.ShopRole.Owner || member.role == com.nadim.bikepart.sync.ShopRole.Staff)
        return approvalHub { client -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            permissionChangeStore.read(member.uid, client.scope)
        } }
    }
    internal suspend fun submitPermissionChange(permissionIds: Set<com.nadim.bikepart.sync.ShopPermission>, reason: String): String {
        val member = requireNotNull(access.value.membership)
        check(member.role == com.nadim.bikepart.sync.ShopRole.Owner || member.role == com.nadim.bikepart.sync.ShopRole.Staff)
        return approvalHub(mutating = true) { client ->
            val intent = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val existing = permissionChangeStore.read(member.uid, client.scope)
                if (existing == null) check(permissionIds.none { member.allows(it) })
                permissionChangeStore.retain(member.uid,client.scope,com.nadim.bikepart.sync.PermissionChangeIntent(java.util.UUID.randomUUID().toString(),permissionIds,reason))
            }
            val result = client.createPermissionChange(intent.requestId,intent.permissionIds,intent.reason)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { permissionChangeStore.confirm(member.uid,client.scope,intent) }
            result.requestId
        }
    }

    /** Pending onboarding is remote-only, without opening a private Room
     * workspace. A successful status response never installs membership. */
    internal suspend fun <T> pendingShopAccessApproval(mutating: Boolean = false,
        expectedUid: String? = null,
        action: suspend (com.nadim.bikepart.sync.PendingShopAccessApprovalClient) -> T): T {
        val account = access.value
        val pending = requireNotNull(account.pendingMember)
        check(expectedUid == null || pending.uid == expectedUid)
        val revision = accessRevision
        val user = requireNotNull(auth.currentUser)
        fun current() = approvalHubEnabled && accessRevision == revision && access.value == account &&
            account.status == ShopAccess.Status.Verified && account.membership == null &&
            account.uid == pending.uid && pending.role == ShopRole.PendingApproval && !pending.active &&
            pending.permissions.isEmpty() && user.uid == pending.uid && user.isEmailVerified &&
            pending.email != null && pending.email == user.email && auth.currentUser === user
        check(current())
        if (mutating) {
            check(approvalMutationMutex.tryLock())
            _approvalBusy.value = true
        }
        return try {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val client = requireNotNull(shopSession.pendingShopAccessApprovalClient(pending.uid, ::current))
                check(current())
                action(client).also { if (!current()) throw CancellationException("Approval session changed") }
            }
        } finally {
            if (mutating) {
                _approvalBusy.value = false
                approvalMutationMutex.unlock()
            }
        }
    }

    private val pendingShopAccessStore by lazy {
        com.nadim.bikepart.sync.PendingShopAccessSubmissionStore(
            java.io.File(context.noBackupFilesDir, "approval-hub-shop-access-intents"))
    }

    /** Pending users may reopen only their own retained create, even though
     * they do not have a private Room workspace or trusted checkout scope. */
    internal suspend fun readPendingShopAccessIntent(): com.nadim.bikepart.sync.PendingShopAccessIntent? {
        val pending = requireNotNull(access.value.pendingMember)
        return pendingShopAccessApproval(expectedUid = pending.uid) { pendingShopAccessStore.read(pending.uid) }
    }

    /** Confirm locally retained bytes only against an authenticated matching
     * status. An unmatched intent stays retained even if the list is empty. */
    internal suspend fun readPendingShopAccessStatus():
        Pair<com.nadim.bikepart.sync.PendingShopAccessApprovalStatus?, com.nadim.bikepart.sync.PendingShopAccessIntent?> {
        val pending = requireNotNull(access.value.pendingMember)
        return pendingShopAccessApproval(expectedUid = pending.uid) { client ->
            val intent = pendingShopAccessStore.read(pending.uid)
            val records = client.list(null, 25).items
            val matching = intent?.let { expected ->
                records.firstOrNull { it.requestId == expected.requestId && it.reason == expected.reason }
            }
            if (matching != null) pendingShopAccessStore.confirm(pending.uid,
                com.nadim.bikepart.sync.PendingShopAccessIntent(matching.requestId, matching.reason))
            records.firstOrNull() to (if (matching != null) null else intent)
        }
    }

    internal suspend fun requestShopAccessApproval(reason: String): com.nadim.bikepart.sync.PendingShopAccessApprovalStatus {
        val pending = requireNotNull(access.value.pendingMember)
        return pendingShopAccessApproval(mutating = true, expectedUid = pending.uid) { client ->
            client.submitRetained(pending.uid, pendingShopAccessStore,
                com.nadim.bikepart.sync.PendingShopAccessIntent(java.util.UUID.randomUUID().toString(), reason))
        }
    }

    /** A notification only names a target. Re-fetch it with the current
     * authenticated workspace, and ensure the binding survived the roundtrip. */
    internal suspend fun resolveApprovalNotification(hint: com.nadim.bikepart.notifications.ApprovalNotificationHint): String? {
        val opened = readyShop.value ?: return null
        val account = access.value
        val member = account.membership ?: return null
        val revision = accessRevision
        fun current() = approvalHubEnabled && workspaceServerVerified.value && phoneSetup.value == PhoneSetup.Ready &&
            accessRevision == revision && readyShop.value === opened && access.value == account && auth.currentUser?.uid == member.uid
        if (!current()) return null
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val signer = com.nadim.bikepart.sync.PrimaryCheckoutDeviceKeyStore(
                com.nadim.bikepart.notifications.APPROVAL_NOTIFICATION_KEY_ALIAS).existing() ?: return@withContext null
            val store = com.nadim.bikepart.notifications.ApprovalNotificationRegistrationStore.forPhone(context)
            if (!store.matches(hint, member.uid, signer.publicIdentity.installationId, System.currentTimeMillis())) return@withContext null
            approvalHub { client ->
                com.nadim.bikepart.notifications.ApprovalNotificationTap.resolve(hint, store, member.uid,
                    signer.publicIdentity.installationId, client.scope, System::currentTimeMillis, ::current) { id ->
                    val record = client.detailTyped(id)
                    com.nadim.bikepart.notifications.VerifiedApprovalNotificationTarget(record.scope, record.requestId, record.revision)
                }
            }
        }
    }

    private val approvalNotificationStore by lazy { com.nadim.bikepart.notifications.ApprovalNotificationRegistrationStore.forPhone(context) }
    private val approvalNotificationRegistration by lazy { com.nadim.bikepart.notifications.ApprovalNotificationRegistration(approvalNotificationStore) }

    /** Device registration is notification-only and can run for any active
     * verified member, including one without Checkout. The token is never
     * retained as raw text in app metadata or used for authority. */
    internal suspend fun registerApprovalNotificationToken(token: String): com.nadim.bikepart.notifications.ApprovalNotificationRegistrationRecord? {
        val opened = readyShop.value ?: return null
        val account = access.value
        val member = account.membership ?: return null
        val revision = accessRevision
        fun current() = approvalHubEnabled && workspaceServerVerified.value && phoneSetup.value == PhoneSetup.Ready &&
            account.status == ShopAccess.Status.Verified && accessRevision == revision && readyShop.value === opened &&
            access.value == account && auth.currentUser?.uid == member.uid
        if (!current()) return null
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val signer = com.nadim.bikepart.sync.PrimaryCheckoutDeviceKeyStore(
                com.nadim.bikepart.notifications.APPROVAL_NOTIFICATION_KEY_ALIAS).createForEnrollment()
            val previous = approvalNotificationStore.read()
            approvalHub { client ->
                approvalNotificationRegistration.ensure(member.uid, client.scope, signer.publicIdentity.installationId,
                    token, ::current) { client.notificationBindingClient().bind(token, signer) }
            }.also { updated ->
                if (previous != null && previous.bindingId != updated?.bindingId)
                    com.nadim.bikepart.notifications.ApprovalSystemNotifications.cancelAll(context)
            }
        }
    }

    internal val primaryCheckoutStatus get() = syncCoordinator.primaryCheckoutStatus
    private val _primaryDeviceSetup = kotlinx.coroutines.flow.MutableStateFlow<com.nadim.bikepart.sync.PrimaryDeviceSetupState?>(null)
    internal val primaryDeviceSetup = _primaryDeviceSetup.asStateFlow()
    internal val primaryDeviceSetupError = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    @OptIn(ExperimentalCoroutinesApi::class)
    internal val primaryRequestDashboard = combine(readyShop, access.map { it.membership }.distinctUntilChanged(), phoneSetup,
        primaryDeviceSetup.map { it?.deviceCode }.distinctUntilChanged()) { opened, member, setup, _ -> Triple(opened, member, setup) }
        .flatMapLatest { (opened, member, setup) ->
            if (opened == null || member == null || setup != PhoneSetup.Ready) flowOf(null)
            else shopRepository.observePrimaryRequestDashboard(opened, member)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(stopTimeoutMillis = 0, replayExpirationMillis = 0), null)

    internal suspend fun primaryDiagnosticState(): com.nadim.bikepart.diagnostics.PrimaryDiagnosticOverview {
        val opened = readyShop.value
        val member = access.value.membership
        val dashboard = if (opened != null && member?.role == ShopRole.Admin && phoneSetup.value == PhoneSetup.Ready) {
            shopRepository.observePrimaryRequestDashboard(opened, member).first()
        } else null
        val stillCurrent = opened != null && readyShop.value === opened && shopRepository.isCurrent(opened) && access.value.membership == member
        return com.nadim.bikepart.diagnostics.primaryDiagnosticOverview(
            primaryCheckoutStatus.value.takeIf { stillCurrent }, dashboard.takeIf { stillCurrent })
    }

    /** Re-read the durable row before cancelling; an uncertain or claimed
     * request must never be cancelled using an old dashboard row. */
    internal fun cancelDashboardRequest(item: com.nadim.bikepart.sync.PrimaryRequestDashboardItem) {
        if (!primaryCheckoutEnabled || !item.canCancel) return
        val member = access.value.membership ?: return
        val current = readyShop.value ?: return
        val revision = accessRevision
        if (item.kind == "checkout") {
            if (!member.allows(ShopPermission.Checkout)) return
        } else if (!member.allowsStockRequest(item.kind)) return
        writeAuthorized(true, {
            fun active() = readyShop.value === current && revision == accessRevision && access.value.membership == member
            if (item.kind == "checkout") {
                val row = requireNotNull(secondaryCheckoutRequest(item.requestId))
                check(row.cartId == item.subjectId && row.actorUid == member.uid && row.direction == "outgoing" && row.state == item.state)
                shopRepository.cancelPrimaryCheckout(this, item.subjectId, item.requestId, member, checkoutAccessStatus(), ::active)
            } else {
                val row = requireNotNull(secondaryStockRequest(item.requestId))
                check(row.productId == item.subjectId && row.kind == item.kind && row.actorUid == member.uid && row.direction == "outgoing" && row.state == item.state)
                shopRepository.cancelPrimaryStockRequest(this, item.requestId, member, checkoutAccessStatus(), ::active)
            }
        }, { syncCoordinator.scheduleOutboxRecovery() }, { syncCoordinator.scheduleOutboxRecovery() })
    }

    private val primaryApprovalStore by lazy {
        com.nadim.bikepart.sync.PrimaryApprovalSubmissionStore(java.io.File(context.noBackupFilesDir, "approval-hub-primary-intents"))
    }
    private val _primaryApprovalIntent = kotlinx.coroutines.flow.MutableStateFlow<com.nadim.bikepart.sync.OwnedPrimaryApprovalIntent?>(null)
    internal val primaryApprovalIntent = _primaryApprovalIntent.asStateFlow()
    private val _primaryApprovalIntentReady = kotlinx.coroutines.flow.MutableStateFlow(false)
    internal val primaryApprovalIntentReady = _primaryApprovalIntentReady.asStateFlow()
    private var primaryApprovalIntentJob: Job? = null
    private data class PrimaryApprovalIntentBinding(val actorUid: String, val scope: com.nadim.bikepart.sync.PrimaryCheckoutScope,
        val device: String, val accessRevision: Long)
    private var primaryApprovalIntentBinding: PrimaryApprovalIntentBinding? = null

    private fun clearPrimaryApprovalIntent() {
        primaryApprovalIntentJob?.cancel()
        primaryApprovalIntentJob = null
        primaryApprovalIntentBinding = null
        _primaryApprovalIntent.value = null
        _primaryApprovalIntentReady.value = false
    }

    private fun refreshPrimaryApprovalIntent(force: Boolean = false) {
        val setup = _primaryDeviceSetup.value ?: return clearPrimaryApprovalIntent()
        val scope = setup.scope ?: return clearPrimaryApprovalIntent()
        val device = setup.deviceCode ?: return clearPrimaryApprovalIntent()
        val member = access.value.membership ?: return clearPrimaryApprovalIntent()
        val opened = readyShop.value ?: return clearPrimaryApprovalIntent()
        val revision = accessRevision
        if (!approvalHubEnabled || member.role == ShopRole.Admin || !member.allows(ShopPermission.Checkout) ||
            !workspaceServerVerified.value || auth.currentUser?.uid != member.uid) return clearPrimaryApprovalIntent()
        val binding = PrimaryApprovalIntentBinding(member.uid,scope,device,revision)
        // A repeated authority status refresh for the exact same verified phone
        // must not cancel its disk read or momentarily disable an enabled send.
        // A different account/scope/revision invalidates the binding immediately.
        if (!force && primaryApprovalIntentBinding == binding &&
            (_primaryApprovalIntentReady.value || primaryApprovalIntentJob?.isActive == true)) return
        clearPrimaryApprovalIntent()
        primaryApprovalIntentBinding = binding
        primaryApprovalIntentJob = viewModelScope.launch {
            fun current() = primaryApprovalIntentBinding == binding && readyShop.value === opened && accessRevision == revision && access.value.membership == member &&
                auth.currentUser?.uid == member.uid && workspaceServerVerified.value &&
                _primaryDeviceSetup.value?.scope == scope && _primaryDeviceSetup.value?.deviceCode == device
            try {
                val pending = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { primaryApprovalStore.read(member.uid, scope, device) }
                if (current()) {
                    _primaryApprovalIntent.value = pending?.let { com.nadim.bikepart.sync.OwnedPrimaryApprovalIntent(member.uid, it) }
                    _primaryApprovalIntentReady.value = true
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (current()) primaryDeviceSetupError.value = context.getString(R.string.approval_intent_unavailable)
            }
        }
    }

    /** Retain the exact signed request before submitting; retry a previous
     * intent only with its original payload. Never create or activate stock
     * authority here, and never return a stale account's submission result. */
    internal fun requestPrimaryApproval(reason: String,
        kind: com.nadim.bikepart.sync.PrimaryDeviceApprovalKind = com.nadim.bikepart.sync.PrimaryDeviceApprovalKind.Selection,
        onSubmitted: (String) -> Unit) {
        val setup = _primaryDeviceSetup.value ?: return
        val scope = setup.scope ?: return
        val device = setup.deviceCode ?: return
        val member = access.value.membership ?: return
        if (!approvalHubEnabled || !workspaceServerVerified.value || !_primaryApprovalIntentReady.value ||
            !setup.enrollmentVerified || member.role == ShopRole.Admin || !member.allows(ShopPermission.Checkout) ||
            busy.value || approvalBusy.value) return
        primaryDeviceSetupError.value = null
        viewModelScope.launch {
            try {
                val result = approvalHub(mutating = true) { client ->
                    check(client.scope == scope)
                    val signer = requireNotNull(shopSession.primaryCheckoutDevice())
                    check(signer.publicIdentity.installationId == device)
                    val existing = primaryApprovalStore.read(member.uid, scope, device)
                    val request = if (existing != null) {
                        check(existing.reason == reason && existing.kind == kind) { "approval-intent-changed" }
                        existing
                    } else {
                        val remote = requireNotNull(setup.remote)
                        val eligibleState = if (kind == com.nadim.bikepart.sync.PrimaryDeviceApprovalKind.Replacement)
                            remote.state == "active" else remote.state in setOf("unconfigured", "retired")
                        check(eligibleState && remote.primaryInstallationId != device)
                        val label = android.os.Build.MODEL.take(80).filter { it.code !in 0..31 && it.code !in 127..159 &&
                            it.code !in 0x202a..0x202e && it.code !in 0x2066..0x2069 }.trim().ifBlank { context.getString(R.string.approval_this_phone) }
                        com.nadim.bikepart.sync.PrimarySelectionApprovalRequest(java.util.UUID.randomUUID().toString(),
                            scope, device, label, com.nadim.bikepart.sync.PrimarySelectionPrior(remote.state,
                                remote.authorityEpoch, remote.primaryInstallationId), reason, kind).normalized()
                    }
                    val retained = primaryApprovalStore.retain(member.uid, request)
                    client.create(retained, signer).also { primaryApprovalStore.confirm(member.uid, retained) }
                }
                Timber.d("step=approval_submission outcome=verified")
                onSubmitted(result.request.requestId)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (access.value.membership == member) primaryDeviceSetupError.value = context.getString(R.string.approval_request_unconfirmed)
                Timber.w("step=approval_submission outcome=retry reason=remote")
            } finally { refreshPrimaryApprovalIntent(force = true) }
        }
    }

    private var primaryDeviceSetupJob: Job? = null

    private fun publishPrimaryDeviceSetup(next: com.nadim.bikepart.sync.PrimaryDeviceSetupState) {
        val previous = _primaryDeviceSetup.value
        val recovery = _primaryLostRecovery.value
        if (recovery != null && (recovery.scope != next.scope ||
                next.remote?.authorityEpoch?.let { it != recovery.recovery.authorityEpoch } == true ||
                access.value.membership?.uid != recovery.actorUid || access.value.membership?.role != ShopRole.Admin))
            clearPrimaryLostRecovery()
        _primaryDeviceSetup.value = if (previous?.enrollmentVerified == true && previous.scope == next.scope &&
            previous.deviceCode == next.deviceCode) next.copy(enrollmentVerified = true) else next
        refreshPrimaryApprovalIntent()
    }

    internal fun refreshPrimaryDeviceSetup(clearError: Boolean = false) {
        if (!primaryCheckoutEnabled || busy.value) return
        val current = readyShop.value ?: return
        val account = access.value
        val member = account.membership ?: return
        val revision = accessRevision
        val proofAtStart = workspaceServerVerified.value
        primaryDeviceSetupJob?.cancel()
        if (clearError) primaryDeviceSetupError.value = null
        primaryDeviceSetupJob = viewModelScope.launch {
            fun active() = readyShop.value === current && revision == accessRevision && access.value == account &&
                workspaceServerVerified.value == proofAtStart
            try {
                val next = shopRepository.primaryDeviceSetup(current, member, checkoutAccessStatus(),
                    com.nadim.bikepart.sync.PrimaryDeviceSetupAction.Inspect, null, ::active)
                if (active()) {
                    publishPrimaryDeviceSetup(next)
                    if (primaryDeviceSetupError.value == context.getString(R.string.primary_setup_status_unavailable))
                        primaryDeviceSetupError.value = null
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                if (active()) {
                    _primaryDeviceSetup.value = null
                    primaryDeviceSetupError.value = context.getString(R.string.primary_setup_status_unavailable)
                }
            }
        }
    }

    internal fun changePrimaryDeviceSetup(action: com.nadim.bikepart.sync.PrimaryDeviceSetupAction, installationId: String? = null,
        expectedAuthority: com.nadim.bikepart.sync.PrimaryAuthorityStatus? = null) {
        if (!primaryCheckoutEnabled || action == com.nadim.bikepart.sync.PrimaryDeviceSetupAction.Inspect) return
        val current = readyShop.value ?: return
        val account = access.value
        val member = account.membership ?: return
        val revision = accessRevision
        if (account.status != ShopAccess.Status.Verified || !workspaceServerVerified.value) return
        val permitted = when (action) {
            com.nadim.bikepart.sync.PrimaryDeviceSetupAction.Select, com.nadim.bikepart.sync.PrimaryDeviceSetupAction.Drain -> member.role == ShopRole.Admin
            com.nadim.bikepart.sync.PrimaryDeviceSetupAction.Enroll -> member.mayRegisterPrimaryDevice()
            com.nadim.bikepart.sync.PrimaryDeviceSetupAction.Activate -> member.allows(ShopPermission.Checkout)
            com.nadim.bikepart.sync.PrimaryDeviceSetupAction.Inspect -> false
        }
        if (!permitted || busy.value) return
        primaryDeviceSetupJob?.cancel()
        primaryDeviceSetupError.value = null
        writeAuthorized(true, {
            fun active() = readyShop.value === current && revision == accessRevision && access.value == account && workspaceServerVerified.value
            val next = shopRepository.primaryDeviceSetup(this, member, checkoutAccessStatus(), action, installationId, ::active, expectedAuthority)
            if (active()) publishPrimaryDeviceSetup(next)
        }, { syncCoordinator.scheduleOutboxRecovery() }, {
            primaryDeviceSetupError.value = context.getString(R.string.primary_setup_action_failed)
            refreshPrimaryDeviceSetup()
        })
    }
    private var primaryLostRecoveryJob: Job? = null
    private var primaryLostRecoveryRun = 0L
    private val _primaryLostRecovery = kotlinx.coroutines.flow.MutableStateFlow<com.nadim.bikepart.sync.PrimaryLostRecoveryUiState?>(null)
    internal val primaryLostRecovery = _primaryLostRecovery.asStateFlow()
    private val _primaryLostRecoveryBusy = kotlinx.coroutines.flow.MutableStateFlow(false)
    internal val primaryLostRecoveryBusy = _primaryLostRecoveryBusy.asStateFlow()
    private val _primaryLostRecoveryFailed = kotlinx.coroutines.flow.MutableStateFlow(false)
    internal val primaryLostRecoveryFailed = _primaryLostRecoveryFailed.asStateFlow()

    private fun clearPrimaryLostRecovery() {
        primaryLostRecoveryRun++
        primaryLostRecoveryJob?.cancel()
        primaryLostRecoveryJob = null
        _primaryLostRecovery.value = null
        _primaryLostRecoveryBusy.value = false
        _primaryLostRecoveryFailed.value = false
    }

    internal fun changePrimaryLostRecovery(action: com.nadim.bikepart.sync.PrimaryLostRecoveryAction) {
        if (!primaryCheckoutEnabled || busy.value || _primaryLostRecoveryBusy.value) return
        val shop = readyShop.value ?: return
        val account = access.value
        val member = account.membership ?: return
        if (member.role != ShopRole.Admin || account.status != ShopAccess.Status.Verified || !workspaceServerVerified.value) return
        val revision = accessRevision
        _primaryLostRecoveryFailed.value = false
        _primaryLostRecoveryBusy.value = true
        val run = ++primaryLostRecoveryRun
        primaryLostRecoveryJob = viewModelScope.launch {
            fun active() = readyShop.value === shop && revision == accessRevision && access.value == account && workspaceServerVerified.value
            try {
                shopRepository.primaryLostRecovery(shop, member, checkoutAccessStatus(), _primaryLostRecovery.value, action, ::active) {
                    if (active()) _primaryLostRecovery.value = it
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (active()) _primaryLostRecoveryFailed.value = true
            } finally {
                if (run == primaryLostRecoveryRun) {
                    _primaryLostRecoveryBusy.value = false
                    // Session changes must not leave a stale busy flag or
                    // expose another actor's counts.
                    if (active()) refreshPrimaryDeviceSetup()
                    else _primaryLostRecovery.value = null
                }
            }
        }
    }

    private val _stockRequest = kotlinx.coroutines.flow.MutableStateFlow<com.nadim.bikepart.sync.PrimaryStockNotice?>(null)
    internal val stockRequest = _stockRequest.asStateFlow()
    private var stockRequestWatch: Job? = null
    private var watchedStockRequest: String? = null

    private fun clearStockRequest() {
        stockRequestWatch?.cancel()
        stockRequestWatch = null
        watchedStockRequest = null
        _stockRequest.value = null
    }

    internal fun watchPrimaryStockRequest(requestId: String) {
        if (!primaryCheckoutEnabled || requestId.isEmpty() || watchedStockRequest == requestId) return
        val current = readyShop.value ?: return
        val actor = access.value.membership ?: return
        val revision = accessRevision
        clearStockRequest()
        watchedStockRequest = requestId
        stockRequestWatch = viewModelScope.launch {
            shopRepository.observePrimaryStockNotice(current, requestId, actor).collect { notice ->
                if (current === readyShop.value && revision == accessRevision && access.value.membership == actor) {
                    if (notice != null || _stockRequest.value?.requestId != requestId) _stockRequest.value = notice
                }
            }
        }
    }

    internal fun submitStockArrival(operationId: String, productId: String, pieces: String, cost: String,
        sellingPrice: String?, done: () -> Unit) {
        val member = access.value.membership ?: return
        if (!primaryCheckoutEnabled) {
            write(ShopPermission.ReceiveStock, {
                receiveStock(operationId, productId, pieces, cost, sellingPrice, member.uid, member.role == ShopRole.Admin)
            }, done)
            return
        }
        submitStockCommand(operationId, productId, ShopPermission.ReceiveStock, done) {
            val quantity = com.nadim.bikepart.shop.parseWhole(context, pieces, ProductField.ArrivalQuantity)
            if (quantity == 0L) throw ShopValidation(ProductField.ArrivalQuantity, context.getString(R.string.enter_a_positive_whole_piece_quantity))
            val unitCost = com.nadim.bikepart.shop.parseWhole(context, cost, ProductField.PurchaseCost)
            val sell = sellingPrice?.let { com.nadim.bikepart.shop.parseWhole(context, it, ProductField.SellingPrice) }
            com.nadim.bikepart.sync.PrimaryStockCommand(com.nadim.bikepart.sync.SecondaryStockIntent.Arrival(operationId, productId, quantity), unitCost, sell)
        }
    }

    internal fun submitStockCorrection(operationId: String, productId: String, kind: com.nadim.bikepart.shop.CorrectionKind,
        quantity: String, reason: String, reviewedBalance: Long, done: () -> Unit) {
        val member = access.value.membership ?: return
        if (!primaryCheckoutEnabled) {
            write(ShopPermission.CorrectStock, { correctStock(operationId, productId, kind, quantity, reason, member.uid) }, done)
            return
        }
        submitStockCommand(operationId, productId, ShopPermission.CorrectStock, done) {
            val amount = com.nadim.bikepart.shop.parseWhole(context, quantity, ProductField.CorrectionQuantity)
            val explanation = reason.trim()
            if (explanation.isEmpty()) throw ShopValidation(ProductField.CorrectionReason, context.getString(R.string.explain_why_this_stock_correction_is))
            if (kind != com.nadim.bikepart.shop.CorrectionKind.PhysicalCount && amount == 0L)
                throw ShopValidation(ProductField.CorrectionQuantity, context.getString(R.string.enter_a_positive_whole_quantity_to))
            if (kind != com.nadim.bikepart.shop.CorrectionKind.PhysicalCount && amount > reviewedBalance)
                throw ShopValidation(ProductField.CorrectionQuantity, context.getString(R.string.cannot_remove_more_than_the_current))
            com.nadim.bikepart.sync.PrimaryStockCommand(com.nadim.bikepart.sync.SecondaryStockIntent.Correction(operationId, productId,
                amount, reviewedBalance, kind, explanation))
        }
    }

    private fun submitStockCommand(operationId: String, productId: String, permission: ShopPermission, done: () -> Unit,
        kind: String = if (permission == ShopPermission.ReceiveStock) "arrival" else "correction",
        command: () -> com.nadim.bikepart.sync.PrimaryStockCommand) {
        val actor = access.value.membership ?: return
        val current = readyShop.value ?: return
        val revision = accessRevision
        var outcome: com.nadim.bikepart.sync.PrimaryStockOutcome? = null
        watchPrimaryStockRequest(operationId)
        val action: suspend Shop.() -> Unit = {
            outcome = shopRepository.routeStockCommand(this, command(), actor, checkoutAccessStatus()) {
                revision == accessRevision && readyShop.value === current && access.value.membership == actor
            }
        }
        val completed: () -> Unit = {
            if (readyShop.value === current && revision == accessRevision) when (val result = outcome) {
                is com.nadim.bikepart.sync.PrimaryStockOutcome.LocalCommitted -> done()
                is com.nadim.bikepart.sync.PrimaryStockOutcome.Requested -> {
                    if (_stockRequest.value?.requestId != result.requestId) _stockRequest.value = com.nadim.bikepart.sync.PrimaryStockNotice(
                        result.requestId, productId, kind, result.state, result.rejectionReason)
                    syncCoordinator.scheduleOutboxRecovery()
                }
                null -> Unit
            }
        }
        if (kind in catalogLifecycleRequestKinds) writeAuthorized(actor.allowsStockRequest(kind), action, completed, {})
        else write(permission, action, completed)
    }

    internal fun cancelStockRequest(requestId: String) {
        val actor = access.value.membership ?: return
        val request = stockRequest.value?.takeIf { it.requestId == requestId && it.canCancel } ?: return
        val revision = accessRevision
        if (!actor.allowsStockRequest(request.kind)) return
        writeAuthorized(true, {
            shopRepository.cancelPrimaryStockRequest(this, requestId, actor, checkoutAccessStatus()) {
                revision == accessRevision && access.value.membership == actor
            }
        }, { syncCoordinator.scheduleOutboxRecovery() }, { syncCoordinator.scheduleOutboxRecovery() })
    }

    private val _checkoutRequest = kotlinx.coroutines.flow.MutableStateFlow<com.nadim.bikepart.sync.PrimaryCheckoutNotice?>(null)
    internal val checkoutRequest = _checkoutRequest.asStateFlow()
    private val receiptShares = com.nadim.bikepart.receipt.CheckoutReceiptShareEvents()
    internal val checkoutReceiptShares = receiptShares.events
    private var checkoutReceiptWatch: Job? = null
    private var watchedCheckoutCart: String? = null
    internal val salesReadSession = combine(
        readyShop, access.map { it.membership }.distinctUntilChanged(), shopRepository::salesReadSession,
    ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)

    internal fun canShareSupplierRequest(reader: SalesReadSession): Boolean {
        val shop = readyShop.value ?: return false
        return reader === salesReadSession.value && shopRepository.isCurrent(shop) &&
            reader == shopRepository.salesReadSession(shop, access.value.membership)
    }

    internal fun watchCheckoutReceipt(cartId: String) {
        val current = readyShop.value ?: return
        val revision = accessRevision
        val actor = access.value.membership?.takeIf { it.allows(ShopPermission.Checkout) } ?: return
        if (watchedCheckoutCart == cartId) return
        clearCheckoutReceipt()
        watchedCheckoutCart = cartId
        checkoutReceiptWatch = viewModelScope.launch {
            combine(shopRepository.observeCheckoutReceipt(current, cartId, actor),
                shopRepository.observePrimaryCheckoutNotice(current, cartId, actor)) { sale, request -> sale to request }
                .collect { (sale, request) ->
                    if (current === readyShop.value && revision == accessRevision) {
                        if (sale != null) _checkoutReceipt.value = sale
                        if (request != null || _checkoutRequest.value?.cartId != cartId)
                            _checkoutRequest.value = request
                    }
                }
        }
    }

    private fun clearCheckoutReceipt() {
        checkoutReceiptWatch?.cancel()
        checkoutReceiptWatch = null
        watchedCheckoutCart = null
        _checkoutReceipt.value = null
        _checkoutRequest.value = null
    }
    internal fun refreshAccess() = accessObserver.refresh()

    private fun resetPhoneSetup() {
        clearStockRequest()
        primaryDeviceSetupJob?.cancel()
        clearPrimaryLostRecovery()
        _primaryDeviceSetup.value = null
        primaryApprovalIntentJob?.cancel()
        _primaryApprovalIntent.value = null
        _primaryApprovalIntentReady.value = false
        primaryDeviceSetupError.value = null
        clearCustomerLookup()
        setupJob?.cancel()
        setupJob = null
        setupSession = PhoneSetupSession()
        phoneSetup.value = null
        setupFailure.value = null
        setupPhotoConsent.value = null
        setupBusy.value = false
        workspaceServerVerified.value = false
    }

    private fun mayPreserveWorkspace(account: ShopAccess): Boolean =
        phoneSetup.value == PhoneSetup.Ready && readyShop.value != null &&
            account.membership?.uid == account.uid && account.uid != null && auth.currentUser?.uid == account.uid &&
            account.status in setOf(ShopAccess.Status.Verified, ShopAccess.Status.Offline) &&
            setupSession.mayKeepReady(latestSnapshot?.datasetId)

    /** Close the gate and fence work already started under a now-invalid proof. */
    private fun invalidateReadyWorkspace() {
        if (phoneSetup.value != PhoneSetup.Ready) return
        phoneSetup.value = null
        workspaceServerVerified.value = false
        accessRevision++
        writeJob?.cancel()
        driveJob?.cancel()
        captureJob?.cancel()
        exportJob?.cancel()
        cartAutosave?.cancel()
        afterCartSave = null
        cartDraft.value = null
        clearCustomerLookup()
        clearCheckoutReceipt()
        clearStockRequest()
        primaryDeviceSetupJob?.cancel()
        clearPrimaryLostRecovery()
        _primaryDeviceSetup.value = null
        syncCoordinator.reset()
    }

    /** Recheck on grant or generation changes. Only a verified seed may claim a download. */
    private fun refreshPhoneSetup(retry: Boolean = false) {
        val account = _access.value
        val member = account.membership ?: return
        val current = readyShop.value ?: return
        val session = setupSession
        val preserveReady = mayPreserveWorkspace(account)
        if (!preserveReady) {
            clearCustomerLookup()
            phoneSetup.value = null
        }
        setupJob?.cancel()
        workspaceServerVerified.value = false
        setupBusy.value = true
        val previousFailure = setupFailure.value
        val previousConsent = setupPhotoConsent.value
        setupFailure.value = null
        setupPhotoConsent.value = null
        setupJob = viewModelScope.launch {
            fun active() = isActive && setupSession === session && _access.value == account &&
                readyShop.value === current && auth.currentUser?.uid == member.uid
            try {
                if (!active()) return@launch
                if (BuildConfig.BUILD_TYPE == "staging" && !BuildConfig.CONNECTED_STAGING) {
                    setupFailure.value = SetupFailure.Offline
                    return@launch
                }
                val (setup, verified, failure) = session.checkPhoneSetup(
                    account, current, retry, ::active, ::invalidateReadyWorkspace,
                ) { shopSession.verifiedShop(member, ::active) } ?: return@launch
                if (setup != PhoneSetup.Ready) invalidateReadyWorkspace()
                phoneSetup.value = setup
                workspaceServerVerified.value = setup == PhoneSetup.Ready && verified != null
                if (workspaceServerVerified.value) mirrorMemberProfile(account)
                setupFailure.value = failure
                if (setup != PhoneSetup.NeedsSetup || verified == null) return@launch
                val started = session.start(setup, verified, retry) {
                    runPhoneSetup(current, member, verified, ::active)
                }
                if (!started && active()) {
                    setupFailure.value = previousFailure ?: SetupFailure.SessionChanged
                    if (previousConsent?.verified == verified && previousConsent.account == account) setupPhotoConsent.value = previousConsent
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (active()) {
                    session.invalidateProof()
                    invalidateReadyWorkspace()
                    if (current.primarySharedRuntime && active()) {
                        try { current.invalidateWorkspaceAccessProof(current = ::active) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { /* Keep the in-process gate closed. */ }
                    }
                    Timber.w("step=access outcome=failed reason=unknown")
                    setupFailure.value = if (error is FirebaseFirestoreException) setupFailureFor(error)
                        else SetupFailure.LoadFailed
                }
            } finally {
                if (isActive && setupSession === session) setupBusy.value = false
            }
        }
    }

    internal fun retryPhoneSetup() {
        if (setupBusy.value || phoneSetup.value == PhoneSetup.Ready) return
        refreshPhoneSetup(retry = true)
    }

    private fun isSetupPhotoConsentCurrent(request: SetupPhotoAuthorizationRequest): Boolean =
        BuildConfig.CONNECTED_STAGING && com.nadim.bikepart.shop.productPhotoDriveAvailable(context) &&
            setupFailure.value == SetupFailure.PhotoConsentRequired && phoneSetup.value == PhoneSetup.NeedsSetup &&
            !setupBusy.value && setupPhotoConsent.value === request && setupSession === request.setupSession &&
            accessRevision == request.revision && access.value == request.account &&
            request.account.status == ShopAccess.Status.Verified && request.account.membership?.role == ShopRole.Admin &&
            auth.currentUser?.uid == request.account.uid && readyShop.value === request.shop &&
            shopRepository.isCurrent(request.shop)

    /** Before prompting, re-read the configured staging marker for this exact setup and Admin. */
    internal suspend fun requestSetupPhotoAuthorization(request: SetupPhotoAuthorizationRequest): SetupPhotoAuthorizationRequest? {
        if (!isSetupPhotoConsentCurrent(request)) return null
        val member = request.account.membership ?: return null
        val verified = shopSession.verifiedShop(member) { isSetupPhotoConsentCurrent(request) }
        return request.takeIf { verified == request.verified && isSetupPhotoConsentCurrent(request) }
    }

    /** Google consent is retained by Identity; neither this token nor a grant is persisted by BikePart. */
    internal fun completeSetupPhotoAuthorization(request: SetupPhotoAuthorizationRequest, token: String) {
        if (token.isNotBlank() && isSetupPhotoConsentCurrent(request)) retryPhoneSetup()
    }

    /** Recheck the original grant and marker after validation, immediately before activation. */
    private suspend fun runPhoneSetup(
        current: Shop,
        member: ShopMembership,
        expected: VerifiedShop,
        active: () -> Boolean,
    ) {
        val downloader = shopSession.phoneSetupDownloader()
        if (downloader == null) {
            Timber.w("step=download outcome=failed reason=not_ready")
            setupFailure.value = SetupFailure.NotReady
            return
        }
        var stage = SetupStage.Unknown
        var reason = SetupReadReason.Unknown
        try {
            val result = downloader.setup(
                target = current, member = member, sessionCurrent = active, expected = expected,
                stagedShopFactory = { datasetId -> downloader.productionStagedShop(datasetId) },
                onStage = { stage = it },
                onReadFailure = { reason = it },
                validateAndActivate = { staged, verified ->
                    stage = SetupStage.StagedValidation
                    val capture = staged.captureLocalBackup()
                    staged.validateLocalRestore(capture.file).use { validated ->
                        // Activation-boundary recheck (#156): access/dataset/epoch
                        // must still be exactly the verified shop, and the session
                        // must still be current, immediately before the flip.
                        stage = SetupStage.Recheck
                        val rechecked = shopSession.verifiedShop(member) { active() }
                            ?: throw IllegalStateException("setup-session-changed")
                        check(rechecked == verified) { "setup-session-changed" }
                        check(active()) { "setup-session-changed" }
                        stage = SetupStage.Activation
                        current.activateStagedRestore(
                            validated, confirmed = true,
                            expectedDatasetId = verified.datasetId)
                    }
                },
            )
            when (result) {
                SetupResult.Ready -> {
                    stage = SetupStage.Reopen
                    shopRepository.currentShop()
                    Timber.d("step=reopen outcome=ready")
                }
                is SetupResult.Failed -> {
                    if (active()) {
                        stage.logFailure(reason)
                        if (BuildConfig.CONNECTED_STAGING && result.failure == SetupFailure.PhotoConsentRequired &&
                            member.role == ShopRole.Admin && access.value.status == ShopAccess.Status.Verified) {
                            setupPhotoConsent.value = SetupPhotoAuthorizationRequest(access.value, current, expected,
                                accessRevision, setupSession)
                        }
                        setupFailure.value = result.failure
                    } else if (reason == SetupReadReason.SessionChanged && currentCoroutineContext().isActive) {
                        stage.logFailure(reason)
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (active()) {
                stage.logFailure(reason)
                setupFailure.value = if (error is FirebaseFirestoreException) setupFailureFor(error)
                    else SetupFailure.LoadFailed
            }
        }
    }

    internal fun submitOnboarding(displayName: String, phone: String) {
        val user = auth.currentUser ?: return
        val email = user.email ?: run {
            onboardingError.value = R.string.onboarding_email_missing
            return
        }
        val nameError = OnboardingValidator.validateName(displayName)
        val phoneError = OnboardingValidator.validatePhone(phone)
        if (nameError != null || phoneError != null) {
            onboardingError.value = nameError?.messageRes() ?: phoneError!!.messageRes()
            return
        }
        if (onboardingBusy.value) return
        onboardingBusy.value = true
        onboardingError.value = null
        viewModelScope.launch {
            try {
                val normalizedName = displayName.trim()
                val normalizedPhone = OnboardingValidator.normalizePhone(phone)
                sharedShop.submitPendingProfile(user.uid, normalizedName, normalizedPhone, email)
                // Firestore first (queued writes complete offline; rules denials throw).
                // Room second: the offline pending gate reads this row.
                shop?.putMemberProfile(
                    ShopMember(user.uid, false, ShopRole.PendingApproval, emptySet(),
                        normalizedName, normalizedPhone, email).toMemberProfileRow(System.currentTimeMillis())
                )
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                onboardingError.value = R.string.onboarding_submit_failed
            } finally { onboardingBusy.value = false }
        }
    }

    private val isAdmin get() = _access.value.membership?.role == ShopRole.Admin

    internal fun can(permission: ShopPermission): Boolean =
        _access.value.membership?.allows(permission) == true

    private var diagnosticRole: ShopRole? = null

    private fun updateAccess(next: ShopAccess) {
        val previous = _access.value
        val changedGrant = previous.uid != next.uid || previous.membership != next.membership
        if (approvalHubEnabled && previous.uid != next.uid) viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            if (approvalNotificationStore.clearForeign { auth.currentUser?.uid })
                com.nadim.bikepart.notifications.ApprovalSystemNotifications.cancelAll(context)
        }
        if (previous != next) workspaceServerVerified.value = false
        if (changedGrant) {
            accessRevision++
            writeJob?.cancel()
            driveJob?.cancel()
            syncCoordinator.reset()
            captureJob?.cancel()
            exportJob?.cancel()
            cartAutosave?.cancel()
            afterCartSave = null
            cartDraft.value = null
            clearCheckoutReceipt()
            error.value = null
            onboardingError.value = null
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
        if (changedGrant) resetPhoneSetup()
        if (next.status !in setOf(ShopAccess.Status.Verified, ShopAccess.Status.Offline)) setupSession.invalidateProof()
        if (previous != next && !mayPreserveWorkspace(next)) {
            invalidateReadyWorkspace()
            phoneSetup.value = null
            clearCustomerLookup()
        }
        _access.value = next
        val oldGrant = previous.membership
        val proofShop = readyShop.value
        val proofRevision = accessRevision
        if (changedGrant && oldGrant != null && proofShop?.primarySharedRuntime == true) viewModelScope.launch {
            try {
                proofShop.invalidateWorkspaceAccessProof(oldGrant) {
                    readyShop.value === proofShop && accessRevision == proofRevision && _access.value == next
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Changed grants stay gated; fresh server proof is required. */ }
        }
        val photoShop = shop
        val photoRevision = accessRevision
        if (photoShop != null) viewModelScope.launch {
            try {
                photoShop.managedPhotoMembership(next.membership) {
                    shopRepository.isCurrent(photoShop) && _access.value == next && accessRevision == photoRevision
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Access projection remains fail-closed in visibleTo. */ }
        }
        val nextRole = next.membership?.role
        val newDiagnosticSession = previous.uid != next.uid ||
            nextRole != null && diagnosticRole != null && nextRole != diagnosticRole
        if (newDiagnosticSession) {
            com.nadim.bikepart.diagnostics.diagnosticEvents.clear()
            diagnosticRole = null
        }
        if (nextRole != null) diagnosticRole = nextRole
        if (newDiagnosticSession || next.status != previous.status) {
            com.nadim.bikepart.diagnostics.diagnosticEvents.record(when (next.status) {
                ShopAccess.Status.Checking -> com.nadim.bikepart.diagnostics.DiagnosticEvent.ACCESS_CHECKING
                ShopAccess.Status.Verified -> com.nadim.bikepart.diagnostics.DiagnosticEvent.ACCESS_VERIFIED
                ShopAccess.Status.Offline -> com.nadim.bikepart.diagnostics.DiagnosticEvent.ACCESS_OFFLINE
                ShopAccess.Status.Missing -> com.nadim.bikepart.diagnostics.DiagnosticEvent.ACCESS_MISSING
                ShopAccess.Status.Failed -> com.nadim.bikepart.diagnostics.DiagnosticEvent.ACCESS_FAILED
            })
        }
        if (previous != next) refreshPhoneSetup()
        if (next.pendingMember != null) mirrorMemberProfile(next)
    }

    private fun mirrorMemberProfile(next: ShopAccess) {
        val pending = next.pendingMember
        val membership = next.membership
        if (pending == null && membership == null) return
        val currentShop = readyShop.value ?: shop ?: return
        viewModelScope.launch {
            try {
                if (readyShop.value !== currentShop) return@launch
                val member = when {
                    pending != null -> pending
                    membership != null -> {
                        val existing = currentShop.memberProfile(membership.uid)
                        ShopMember(
                            membership.uid, true, membership.role, membership.permissions,
                            existing?.displayName.orEmpty(), existing?.phone.orEmpty(), existing?.email.orEmpty(),
                        )
                    }
                    else -> return@launch
                }
                if (readyShop.value !== currentShop || _access.value != next) return@launch
                if (membership != null && phoneSetup.value != PhoneSetup.Ready) return@launch
                currentShop.putMemberProfile(member.toMemberProfileRow(System.currentTimeMillis()))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Room is a best-effort mirror; Firestore remains the source of truth.
            }
        }
    }

    private fun publishSnapshot(snapshot: ShopSnapshot) {
        if (latestSnapshot?.datasetId != snapshot.datasetId) clearCustomerLookup()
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
    private val _customerSuggestions = kotlinx.coroutines.flow.MutableStateFlow<List<CustomerContact>>(emptyList())
    internal val customerSuggestions = _customerSuggestions.asStateFlow()
    private var customerLookupJob: Job? = null
    private var customerLookup: CustomerLookup? = null

    private data class CustomerLookup(val shop: Shop, val datasetId: String, val uid: String,
        val revision: Long, val cartId: String, val phone: String)

    internal fun clearCustomerLookup() {
        customerLookupJob?.cancel()
        customerLookupJob = null
        customerLookup = null
        _customerSuggestions.value = emptyList()
    }

    private fun customerLookupCurrent(request: CustomerLookup): Boolean {
        val account = access.value
        val snapshot = state.value ?: return false
        val draft = cartDraft.value ?: return false
        return customerLookup === request && readyShop.value === request.shop &&
            shopRepository.isCurrent(request.shop) && accessRevision == request.revision &&
            account.uid == request.uid && shopSession.actorUid() == request.uid && account.membership?.let {
                it.uid == request.uid && it.allows(ShopPermission.Checkout)
            } == true &&
            account.status in setOf(ShopAccess.Status.Verified, ShopAccess.Status.Offline) &&
            phoneSetup.value == PhoneSetup.Ready && snapshot.datasetId == request.datasetId &&
            !draft.stale && !draft.cart.isForeignOrigin(snapshot.localOriginDeviceId) &&
            draft.cart.id == request.cartId && draft.phone == request.phone
    }

    /** Only explicitly typed phone input starts a lookup. Never retain results across shops,
     * accounts, carts, access changes, or a subsequent phone edit.
     */
    private fun lookupCustomer(phone: String) {
        clearCustomerLookup()
        val digits = phone.filter { it in '0'..'9' }
        if (digits.length < 3) return
        val current = readyShop.value ?: return
        val uid = access.value.uid ?: return
        val snapshot = state.value ?: return
        val draft = cartDraft.value ?: return
        val request = CustomerLookup(current, snapshot.datasetId, uid, accessRevision, draft.cart.id, phone)
        customerLookup = request
        if (!customerLookupCurrent(request)) { clearCustomerLookup(); return }
        customerLookupJob = viewModelScope.launch {
            delay(150)
            if (!customerLookupCurrent(request)) return@launch
            try {
                if (current.datasetId() != request.datasetId) return@launch
                val matches = current.findCustomerContacts(digits)
                if (customerLookupCurrent(request) && current.datasetId() == request.datasetId &&
                    customerLookupCurrent(request)) {
                    _customerSuggestions.value = matches
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: ShopReplaced) { /* Results are invalid for a replacement generation. */ }
            catch (_: Exception) {
                if (customerLookupCurrent(request)) Timber.w("step=customer_lookup outcome=failed reason=local_read")
            }
        }
    }

    internal fun selectCustomerContact(contact: CustomerContact) {
        val request = customerLookup ?: return
        if (!customerLookupCurrent(request) || contact !in _customerSuggestions.value) return
        clearCustomerLookup()
        updateCart(customer = contact.name, phone = "+${contact.phone}", address = contact.address, lookupPhone = false)
    }

    fun openCart(id: String) {
        if (!can(ShopPermission.Checkout)) return
        cartAutosave?.cancel()
        clearCustomerLookup()
        cartDraft.value = state.value?.carts?.find { it.id == id }?.let { CartDraft(it) }
        error.value = null
    }

    fun stepCart(productId: String, delta: Int) {
        val current = cartDraft.value?.quantities?.get(productId)?.toLongOrNull() ?: return
        if (current <= 0 || (delta != -1 && delta != 1)) return
        // Recheck buffered quantity and current stock on every tap, including before recomposition.
        if (delta > 0 && state.value?.products?.find { it.id == productId }?.canIncreaseDraftQuantity(current) != true) return
        editCart(productId = productId, quantity = (current + delta).toString())
    }

    /** Remove only this draft line through the existing authorized autosave and stale/retry path. */
    fun removeCartProduct(productId: String) {
        val quantity = cartDraft.value?.quantities?.get(productId)?.toLongOrNull() ?: return
        if (quantity <= 0) return
        editCart(productId = productId, quantity = "0")
    }

    fun editCart(customer: String? = null, productId: String? = null, quantity: String? = null,
        phone: String? = null, address: String? = null) =
        updateCart(customer, productId, quantity, phone, address, lookupPhone = true)

    private fun updateCart(customer: String? = null, productId: String? = null, quantity: String? = null,
        phone: String? = null, address: String? = null, lookupPhone: Boolean) {
        if (!can(ShopPermission.Checkout)) return
        val draft = cartDraft.value ?: return
        if (checkoutRequest.value?.let { it.cartId == draft.cart.id && it.frozen } == true) return
        val snapshot = state.value ?: return
        val productEdit = productId != null && quantity != null
        val allowedAddress = address?.takeUnless { draft.cart.isForeignOrigin(snapshot.localOriginDeviceId) }
        val editedPhone = phone?.take(40)
        cartDraft.value = draft.copy(customer = customer?.filterNot { it.isISOControl() }?.take(80) ?: draft.customer,
            phone = editedPhone ?: draft.phone, touchedPhone = draft.touchedPhone || phone != null,
            address = allowedAddress?.replace(Regex("[\r\n]+"), " ")?.filterNot { it.isISOControl() }?.take(160) ?: draft.address,
            touchedAddress = draft.touchedAddress || allowedAddress != null,
            quantities = if (productEdit) draft.quantities + (productId to quantity) else draft.quantities,
            dirty = true, touchedCustomer = draft.touchedCustomer || customer != null,
            touchedProducts = if (productEdit) draft.touchedProducts + productId else draft.touchedProducts)
        error.value = null
        if (editedPhone != null) {
            if (lookupPhone) lookupCustomer(editedPhone) else clearCustomerLookup()
        }
        cartAutosave?.cancel()
        cartAutosave = viewModelScope.launch { delay(450); flushCart() }
    }

    /**
     * Hold navigation or checkout until the draft is saved, including edits typed during
     * the write. Only carry those edits onto the version this save produced. On conflict
     * or failure, keep the draft visible and drop the pending navigation.
     */
    fun flushCart(done: (() -> Unit)? = null) {
        if (!can(ShopPermission.Checkout)) return
        if (done != null) afterCartSave = done
        cartAutosave?.cancel()
        if (busy.value) return
        val draft = cartDraft.value
        if (draft == null || !draft.dirty) { finishCartSave(); return }
        val committed = state.value?.carts?.find { it.id == draft.cart.id }
        if (committed == null || committed.editVersion != draft.cart.editVersion || draft.stale) {
            if (!draft.stale) cartDraft.value = draft.copy(stale = true)
            clearCustomerLookup()
            afterCartSave = null
            return
        }
        val localOrigin = state.value?.localOriginDeviceId ?: return
        val address = draft.address.takeUnless { draft.cart.isForeignOrigin(localOrigin) }
        var committedVersion = draft.cart.editVersion
        write(ShopPermission.Checkout, {
            try {
                committedVersion = saveCart(draft.cart.id, draft.cart.editVersion, draft.customer, draft.quantities,
                    customerPhone = draft.phone, customerAddress = address)
            } catch (stale: StaleCart) {
                throw CartWriteConflict(draft.cart.id, stale)
            }
        }, {
            val committedNow = state.value?.carts?.find { it.id == draft.cart.id }
            val latest = cartDraft.value ?: draft
            // Never rebase a buffered draft over another writer's intervening edit.
            if (committedNow == null || committedNow.editVersion != committedVersion) {
                cartDraft.value = latest.copy(stale = true)
                clearCustomerLookup()
                afterCartSave = null
                return@write
            }
            val pendingCustomer = latest.customer != draft.customer
            val pendingProducts = (latest.quantities.keys + draft.quantities.keys)
                .filterTo(mutableSetOf()) { latest.quantities[it] != draft.quantities[it] }
            val pendingPhone = latest.phone != draft.phone
            val pendingAddress = latest.address != draft.address
            val pending = pendingPhone || pendingAddress || pendingCustomer || pendingProducts.isNotEmpty()
            val quantities = latest.quantities.filter { (id, value) ->
                committedNow.lines.any { it.productId == id } || id in pendingProducts
            }
            cartDraft.value = latest.copy(cart = committedNow, quantities = quantities, dirty = pending, stale = false,
                touchedPhone = pendingPhone, touchedAddress = pendingAddress,
                touchedCustomer = latest.touchedCustomer && pendingCustomer,
                touchedProducts = latest.touchedProducts intersect pendingProducts)
            if (pending) {
                cartAutosave?.cancel()
                cartAutosave = viewModelScope.launch { yield(); flushCart() }
            } else finishCartSave()
        }, failed = { afterCartSave = null })
    }

    fun retryCart() {
        if (!can(ShopPermission.Checkout)) return
        val draft = cartDraft.value ?: return
        val latest = state.value?.carts?.find { it.id == draft.cart.id }
        if (latest == null) {
            error.value = ShopError(context.getString(R.string.cart_unavailable))
            return
        }
        val customer = if (draft.touchedCustomer) draft.customer else latest.customer
        val quantities = latest.lines.associate { it.productId to it.quantity.toString() }.toMutableMap()
        draft.touchedProducts.forEach { id ->
            val value = draft.quantities[id]
            if (value == null) quantities.remove(id) else quantities[id] = value
        }
        clearCustomerLookup()
        cartDraft.value = draft.copy(cart = latest, phone = if (draft.touchedPhone) draft.phone else latest.customerPhone,
            address = if (draft.touchedAddress) draft.address else latest.customerAddress,
            customer = customer, quantities = quantities,
            stale = false, dirty = true)
        flushCart()
    }

    /**
     * Follow saved changes while the editor is clean. With unsaved input, flag a missing
     * or changed cart as stale so a snapshot refresh cannot silently replace the draft.
     */
    private fun refreshOpenCart(snapshot: ShopSnapshot) {
        val draft = cartDraft.value ?: return
        val saved = snapshot.carts.find { it.id == draft.cart.id }
        if (!draft.dirty) {
            if (saved != null && (saved != draft.cart || draft.stale)) {
                if (saved.customerPhone != draft.phone || draft.stale) clearCustomerLookup()
                cartDraft.value = CartDraft(saved)
            } else if (saved == null) clearCustomerLookup()
            return
        }
        val stale = saved == null || saved.editVersion != draft.cart.editVersion
        if (stale) clearCustomerLookup()
        if (draft.stale != stale) cartDraft.value = draft.copy(stale = stale)
    }

    private fun finishCartSave() {
        val done = afterCartSave
        afterCartSave = null
        done?.invoke()
    }

    fun reloadCart() {
        val id = cartDraft.value?.cart?.id ?: return
        cartAutosave?.cancel()
        clearCustomerLookup()
        write(ShopPermission.Checkout, { Unit }, { openCart(id) })
    }
    private val accessObserver = shopSession.observeShopAccess(::updateAccess)

    /** Explicit Admin-only storage management. The returned session is local and
     * short-lived; no OAuth code, token or attempt is persisted. */
    internal suspend fun managedPhotoAccountSession(): ManagedPhotoAccountSession? {
        if (!shopSession.managedPhotosEnabled || phoneSetup.value != PhoneSetup.Ready) return null
        val account = access.value
        val member = account.membership?.takeIf { it.role == ShopRole.Admin } ?: return null
        val current = readyShop.value ?: return null
        val dataset = state.value?.takeIf { it.managedPhotoMode }?.datasetId ?: return null
        val revision = accessRevision
        fun active() = readyShop.value === current && access.value == account && accessRevision == revision &&
            account.status == ShopAccess.Status.Verified && workspaceServerVerified.value && auth.currentUser?.uid == member.uid && shopRepository.isCurrent(current) &&
            state.value?.datasetId == dataset && phoneSetup.value == PhoneSetup.Ready
        if (!active()) return null
        val client = shopSession.managedPhotoAccountClient(dataset, member, ::active) ?: return null
        return ManagedPhotoAccountSession(client, ::active).takeIf { active() }
    }

    internal suspend fun managedPortableBackupSession(): ManagedPortableBackupSession? {
        if (!shopSession.managedPhotosEnabled || phoneSetup.value != PhoneSetup.Ready) return null
        val account = access.value
        val member = account.membership?.takeIf { it.role == ShopRole.Admin } ?: return null
        val opened = readyShop.value ?: return null
        val dataset = state.value?.takeIf { it.managedPhotoMode }?.datasetId ?: return null
        val revision = accessRevision
        fun active() = readyShop.value === opened && access.value == account && accessRevision == revision &&
            account.status == ShopAccess.Status.Verified && workspaceServerVerified.value && auth.currentUser?.uid == member.uid && shopRepository.isCurrent(opened) &&
            state.value?.datasetId == dataset && phoneSetup.value == PhoneSetup.Ready
        if (!active()) return null
        val (source, client) = shopSession.portableBackupClient(dataset, member, ::active) ?: return null
        return ManagedPortableBackupSession(source, client, opened, member, ::active).takeIf { active() }
    }

    internal fun photoAuthorizationGeneration(): String {
        val current = readyShop.value
        return "$accessRevision:${current?.let(System::identityHashCode) ?: 0}"
    }

    internal fun photoAuthorizationRequest(uid: String, datasetId: String): PhotoAuthorizationRequest? {
        if (!com.nadim.bikepart.shop.productPhotoDriveAvailable(context)) return null
        val account = access.value
        val member = account.membership ?: return null
        val current = readyShop.value ?: return null
        if (shopSession.managedPhotosEnabled && !current.legacyPhotoModeConfirmed()) return null
        if (state.value?.managedPhotoMode == true) return null
        if (member.uid != uid || member.role != ShopRole.Admin || account.status != ShopAccess.Status.Verified || !workspaceServerVerified.value ||
            state.value?.datasetId != datasetId || !shopRepository.isCurrent(current)) return null
        return PhotoAuthorizationRequest(uid, datasetId, account, current, accessRevision)
    }

    internal fun connectPrivateProductPhotos(request: PhotoAuthorizationRequest, token: String) {
        if (!com.nadim.bikepart.shop.productPhotoDriveAvailable(context)) return
        val account = access.value
        val member = account.membership ?: return
        val current = readyShop.value ?: return
        val revision = accessRevision
        if (shopSession.managedPhotosEnabled && !current.legacyPhotoModeConfirmed()) return
        if (state.value?.managedPhotoMode == true) return
        if (member.uid != request.uid || member.role != ShopRole.Admin || account.status != ShopAccess.Status.Verified || !workspaceServerVerified.value ||
            state.value?.datasetId != request.datasetId || request.revision != revision ||
            request.account != account || request.shop !== current) return
        syncCoordinator.connectPhotos(viewModelScope, current, member, request.datasetId, token) {
            readyShop.value === current && access.value == account && accessRevision == revision && workspaceServerVerified.value &&
                state.value?.datasetId == request.datasetId
        }
    }

    init {
        // Retire private supplier attachments on startup and any change of reader or shop.
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            salesReadSession.collect { com.nadim.bikepart.supplier.clearSupplierFiles(context) }
        }
        viewModelScope.launch {
            syncCoordinator.observe(readyShop, access, { accessRevision }, phoneSetup, workspaceServerVerified)
        }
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
                    ShopDatabaseFailure.Open.report()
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
        resetPhoneSetup()
        readyShop.value = null
        shop = null
        latestSnapshot = null
        _state.value = null
        writeJob?.cancel()
        syncCoordinator.reset()
        captureJob?.cancel()
        exportJob?.cancel()
        cartAutosave?.cancel()
        clearCustomerLookup()
        afterCartSave = null
        cartDraft.value = null
        clearCheckoutReceipt()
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
                    if (readyShop.value !== current) {
                        readyShop.value = current
                        refreshPhoneSetup()
                    }
                    try { automaticBackup.reconcile(current) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* Startup and periodic work reconcile missed hints. */ }
                }
            }
        } catch (_: ShopReplaced) { /* The repository publishes the next generation. */ }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            if (!shopRepository.isCurrent(current)) return
            ShopDatabaseFailure.Observe.report()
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
            { writeCatalog(actor, action) }
        } else if (permission == ShopPermission.Checkout && actor != null) {
            { withCartActor(actor.uid) { action() } }
        } else action
        writeAuthorized(can(permission), commit, done, failed)
    }

    /**
     * Use the editing member's identity for the catalog write. Room saves the change and
     * any resulting sync request together, so finishing the form need not wait for upload.
     */
    internal fun writeProduct(action: suspend Shop.(ShopMembership) -> Unit, done: () -> Unit) {
        val actor = _access.value.membership?.takeIf { it.allows(ShopPermission.EditProducts) } ?: return
        writeAuthorized(true, { writeCatalog(actor) { action(actor) } }, done, {})
    }

    /** Primary catalog form/lifecycle mutations bypass the ordinary metadata
     * outbox. The stock ledger owns their complete authoritative operation. */
    internal fun submitCatalogOpening(command: com.nadim.bikepart.sync.PrimaryCatalogOpeningCommand, done: (String) -> Unit) {
        val actor = access.value.membership?.takeIf { it.allows(ShopPermission.EditProducts) } ?: return
        val current = readyShop.value ?: return
        val revision = accessRevision
        var outcome: com.nadim.bikepart.sync.PrimaryStockOutcome? = null
        watchPrimaryStockRequest(command.operationId)
        writeAuthorized(true, {
            outcome = shopRepository.routePrimaryOpening(this, actor, checkoutAccessStatus(), {
                revision == accessRevision && readyShop.value === current && access.value.membership == actor
            }, command)
        }, {
            if (readyShop.value === current && revision == accessRevision) when (val result = outcome) {
                is com.nadim.bikepart.sync.PrimaryStockOutcome.LocalCommitted -> done(result.operationId)
                is com.nadim.bikepart.sync.PrimaryStockOutcome.Requested -> {
                    if (_stockRequest.value?.requestId != result.requestId) _stockRequest.value = com.nadim.bikepart.sync.PrimaryStockNotice(
                        result.requestId, command.operationId, "opening", result.state, result.rejectionReason)
                    syncCoordinator.scheduleOutboxRecovery()
                }
                null -> Unit
            }
        }, { syncCoordinator.scheduleOutboxRecovery() })
    }

    internal fun writePrimaryCatalog(action: suspend Shop.(ShopMembership, com.nadim.bikepart.sync.PrimaryCheckoutScope,
        com.nadim.bikepart.sync.PrimaryCheckoutDeviceSigner, () -> Boolean) -> Unit, done: () -> Unit = {}) {
        val actor = _access.value.membership?.takeIf { it.allows(ShopPermission.EditProducts) } ?: return
        val current = readyShop.value ?: return
        val revision = accessRevision
        writeAuthorized(true, {
            val activeShop = this
            shopRepository.routePrimaryCatalog(activeShop, actor, checkoutAccessStatus(), {
                revision == accessRevision && readyShop.value === current && access.value.membership == actor
            }) { scope, signer, active -> action(activeShop, actor, scope, signer, active) }
        }, done, {})
    }

    internal fun archiveProduct(id: String) {
        if (!primaryCheckoutEnabled) {
            write(ShopPermission.EditProducts, { archiveProduct(id) })
            return
        }
        submitCatalogLifecycle(id, "archive")
    }

    // Lifecycle methods own their catalog transaction and durable intent.
    internal fun deleteProduct(id: String) {
        val member = _access.value.membership?.takeIf { it.allows(ShopPermission.EditProducts) } ?: return
        if (primaryCheckoutEnabled) {
            submitCatalogLifecycle(id, "delete")
        } else writeAuthorized(true, { deleteProduct(id, member) }, {}, {})
    }

    internal fun restoreProduct(id: String) {
        val member = _access.value.membership?.takeIf { it.role == ShopRole.Admin } ?: return
        if (primaryCheckoutEnabled) {
            submitCatalogLifecycle(id, "restore")
        } else writeAuthorized(true, { restoreProduct(id, member) }, {}, {})
    }

    private fun submitCatalogLifecycle(productId: String, kind: String) {
        val operation = java.util.UUID.randomUUID().toString()
        submitStockCommand(operation, productId, stockRequestPermission(kind), {}, kind) {
            com.nadim.bikepart.sync.PrimaryStockCommand(com.nadim.bikepart.sync.SecondaryStockIntent.Lifecycle(operation, productId, kind))
        }
    }

    internal fun changeAppearance(appearance: Appearance) =
        writeAuthorized(_access.value.membership != null, { setAppearance(appearance) }, {}, {})

    internal fun deleteCategory(id: String) {
        val member = _access.value.membership?.takeIf { it.allows(ShopPermission.EditProducts) } ?: return
        writeAuthorized(true, { deleteCategory(id, member) }, {}, {})
    }

    internal fun restoreCategory(id: String) {
        val member = _access.value.membership?.takeIf { it.role == ShopRole.Admin } ?: return
        writeAuthorized(true, { restoreCategory(id, member) }, {}, {})
    }


    /**
     * Submit the version the cashier reviewed so a later edit cannot change the sale under them.
     * Watch for confirmation even if the reply is lost. Recheck cashier access on submission
     * and show the result only if the same shop is still open.
     */
    internal fun completeCheckout(cart: Cart, version: Long, cash: String, whatsappRecipient: String? = null, done: () -> Unit) {
        if (phoneSetup.value != PhoneSetup.Ready) return
        if (state.value?.carts?.none { it.id == cart.id } != false) return
        val checkoutShop = readyShop.value ?: return
        var completion: com.nadim.bikepart.sync.PrimaryCheckoutOutcome? = null
        val actor = access.value.membership ?: return
        val revision = accessRevision
        watchCheckoutReceipt(cart.id)
        val commit: suspend Shop.() -> Unit = {
            completion = shopRepository.routeCheckout(this, cart.id, version, cash, actor, checkoutAccessStatus()) {
                revision == accessRevision && access.value.membership == actor && actor.allows(ShopPermission.Checkout)
            }
        }
        write(ShopPermission.Checkout, commit, {
            if (readyShop.value === checkoutShop) {
                when (val committed = completion) {
                    is com.nadim.bikepart.sync.PrimaryCheckoutOutcome.Confirmed -> {
                        _checkoutReceipt.value = committed.sale
                        done()
                        receiptShares.committed(committed.sale, whatsappRecipient, committed.freshlyCommitted, actor.uid)
                    }
                    is com.nadim.bikepart.sync.PrimaryCheckoutOutcome.Pending -> {
                        // A faster worker may already have observed a later terminal state.
                        if (_checkoutRequest.value?.requestId != committed.requestId) {
                            _checkoutRequest.value = com.nadim.bikepart.sync.PrimaryCheckoutNotice(
                                committed.requestId, committed.cartId, committed.state)
                        }
                        syncCoordinator.scheduleOutboxRecovery()
                    }
                    null -> Unit
                }
            }
        })
    }

    internal fun cancelPrimaryCheckout(cartId: String, requestId: String) {
        val actor = access.value.membership ?: return
        val notice = checkoutRequest.value?.takeIf { it.cartId == cartId && it.requestId == requestId && it.canCancel } ?: return
        val revision = accessRevision
        write(ShopPermission.Checkout, {
            shopRepository.cancelPrimaryCheckout(this, notice.cartId, notice.requestId, actor, checkoutAccessStatus()) {
                revision == accessRevision && access.value.membership == actor
            }
        }, { syncCoordinator.scheduleOutboxRecovery() }, { syncCoordinator.scheduleOutboxRecovery() })
    }

    internal fun closeLostReviewedCheckout(cartId: String, requestId: String) {
        val actor = access.value.membership ?: return
        val notice = checkoutRequest.value?.takeIf { it.cartId == cartId && it.requestId == requestId &&
            it.state == "rejected" && it.rejectionReason == "primary-lost-review" } ?: return
        val revision = accessRevision
        if (!workspaceServerVerified.value || access.value.status != ShopAccess.Status.Verified) return
        write(ShopPermission.Checkout, {
            shopRepository.closeLostReviewedCheckout(this, notice.cartId, notice.requestId, actor, checkoutAccessStatus()) {
                revision == accessRevision && access.value.membership == actor && workspaceServerVerified.value
            }
        }, {}, {})
    }

    private fun writeAuthorized(authorized: Boolean, action: suspend Shop.() -> Unit, done: () -> Unit, failed: () -> Unit) {
        val current = shop ?: return
        if (phoneSetup.value != PhoneSetup.Ready || !authorized || busy.value || !shopRepository.isCurrent(current)) return
        val revision = accessRevision
        busy.value = true
        error.value = null
        writeJob = viewModelScope.launch {
            var successful = false
            try {
                if (revision != accessRevision || !shopRepository.isCurrent(current)) return@launch
                shopRepository.withRemoteSubmissions(current, { revision == accessRevision }) { action(current) }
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
            catch (e: ShopValidation) {
                WriteFailure.Validation.report()
                error.value = ShopError(requireNotNull(e.message), field = e.field, definitionId = e.definitionId)
            }
            catch (e: CartWriteConflict) {
                WriteFailure.CartConflict.report()
                val draft = cartDraft.value
                if (draft?.cart?.id == e.cartId && draft.dirty) {
                    clearCustomerLookup()
                    cartDraft.value = draft.copy(stale = true)
                }
            }
            catch (e: com.nadim.bikepart.sync.PrimaryCheckoutFailure) {
                error.value = ShopError(context.getString(when (e.reason) {
                    "primary-offline-secondary" -> R.string.primary_checkout_secondary_offline
                    "primary-stock-offline-secondary" -> R.string.primary_stock_secondary_offline
                    "primary-catalog-secondary" -> R.string.primary_catalog_secondary
                    "stock-changed" -> R.string.primary_stock_review_changed
                    "secondary-opening-photos-separate" -> R.string.primary_opening_photos_separate
                    "secondary-stock-price-edit-separate" -> R.string.primary_stock_price_separate
                    "secondary-stock-cost-unavailable" -> R.string.primary_stock_cost_unavailable
                    "authority-verification-pending" -> R.string.primary_checkout_verification_pending
                    "authority-device-not-enrolled" -> R.string.primary_checkout_device_not_enrolled
                    "cart-already-sold" -> R.string.primary_checkout_already_sold_detail
                    else -> R.string.primary_checkout_not_ready
                }))
            }
            catch (e: IllegalArgumentException) {
                if (e is StaleCart) WriteFailure.CartConflict.report() else WriteFailure.Validation.report()
                error.value = ShopError(e.message ?: context.getString(R.string.check_the_entered_values))
            }
            catch (e: Exception) {
                WriteFailure.Unknown.report()
                error.value = ShopError(context.getString(R.string.could_not_save_try_again))
            }
            finally { busy.value = false; if (!successful && revision == accessRevision && shopRepository.isCurrent(current)) failed() }
        }
    }
    suspend fun readPhoto(reference: PhotoReference): ByteArray? {
        val currentShop = shop ?: return null
        val managed = currentShop.managedPhotoState() != null
        fun permitted(): Boolean {
            val member = _access.value.membership ?: return false
            if (!managed) return member.role == ShopRole.Admin
            val snapshot = _state.value?.takeIf { it.managedPhotoMode } ?: return false
            if (snapshot.products.any { !it.deleted && (it.photo == reference || reference in it.additionalPhotos) }) return true
            return member.role == ShopRole.Admin && snapshot.templates.any { it.catalog.photo == reference }
        }
        if (!permitted()) return null
        val revision = accessRevision
        return currentShop.readPhoto(reference)?.takeIf { revision == accessRevision && shopRepository.isCurrent(currentShop) && permitted() }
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
        clearCustomerLookup()
        accessObserver.close()
        clearStagedRestore()
    }
}

/** The write boundary owns the rejection. Validation messages may contain shop input. */
internal enum class WriteFailure(private val reason: String) {
    CartConflict("cart_conflict"), Validation("validation"), Unknown("unknown");

    fun report() {
        val message = "step=write outcome=failed reason=$reason"
        if (this == Unknown) Timber.w(message)
        else Timber.d(message)
    }
}

/** Database exceptions may contain paths, records or SQL values. Report only fixed stage codes. */
internal enum class ShopDatabaseFailure(private val step: String) {
    Open("shop_database_open"), Observe("shop_database_observe");

    fun report() = Timber.w("step=$step outcome=failed reason=unknown")
}
