package com.nadim.bikepart.ui

import com.nadim.bikepart.BuildConfig
import com.nadim.bikepart.shop.BarcodeTargetKind
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nadim.bikepart.R
import com.nadim.bikepart.ShopViewModel
import com.nadim.bikepart.notifications.FcmTokenRegistrar
import com.nadim.bikepart.notifications.nextApprovalNotificationPromptHistory
import com.nadim.bikepart.shop.availableForSelection
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.shop.CatalogDraft
import com.nadim.bikepart.shop.CorrectionKind
import com.nadim.bikepart.shop.ProductField
import com.nadim.bikepart.shop.SaleListEntry
import com.nadim.bikepart.shop.StockHealth
import com.nadim.bikepart.shop.copyCatalog
import com.nadim.bikepart.shop.decodeCatalog
import com.nadim.bikepart.shop.encode
import com.nadim.bikepart.shop.prefillTemplate
import com.nadim.bikepart.shop.toShopMember
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.ui.account.GoogleAccountRoute
import com.nadim.bikepart.ui.account.OnboardingGate
import com.nadim.bikepart.ui.account.OnboardingRoute
import com.nadim.bikepart.ui.account.PendingApprovalRoute
import com.nadim.bikepart.ui.account.PhoneSetupRoute
import com.nadim.bikepart.ui.account.onboardingGate
import com.nadim.bikepart.ui.account.setupGate
import com.nadim.bikepart.ui.account.shouldShowWorkspaceRecheck
import com.nadim.bikepart.ui.backups.BackupsRoute
import com.nadim.bikepart.ui.carts.CartProductsRoute
import com.nadim.bikepart.ui.carts.CartRoute
import com.nadim.bikepart.ui.carts.CartsRoute
import com.nadim.bikepart.ui.catalog.CatalogFieldsRoute
import com.nadim.bikepart.ui.catalog.CatalogSearchRoute
import com.nadim.bikepart.ui.catalog.CategoriesRoute
import com.nadim.bikepart.ui.catalog.CategoryDetailRoute
import com.nadim.bikepart.ui.catalog.CategoryFieldActions
import com.nadim.bikepart.ui.catalog.FindingLookupsRoute
import com.nadim.bikepart.ui.catalog.ProductLookups
import com.nadim.bikepart.ui.checkout.CheckoutRoute
import com.nadim.bikepart.ui.components.ErrorSnackbar
import com.nadim.bikepart.ui.components.ErrorSnackbarHost
import com.nadim.bikepart.ui.components.LocalShopRouteBack
import com.nadim.bikepart.ui.components.ShopLoadingIndicator
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopSearchField
import com.nadim.bikepart.ui.corrections.CorrectionRoute
import com.nadim.bikepart.ui.home.HomeRoute
import com.nadim.bikepart.ui.labels.LabelsRoute
import com.nadim.bikepart.ui.products.ArchivedProductsRoute
import com.nadim.bikepart.ui.products.CatalogActions
import com.nadim.bikepart.ui.products.CreateProductRoute
import com.nadim.bikepart.ui.products.EditProductRoute
import com.nadim.bikepart.ui.products.ProductDetailRoute
import com.nadim.bikepart.ui.products.ProductHistoryRoute
import com.nadim.bikepart.ui.products.ProductFormMode
import com.nadim.bikepart.ui.products.CameraRecoveryDraft
import com.nadim.bikepart.ui.products.CameraRecoveryStore
import com.nadim.bikepart.ui.products.ProductFormRouteContext
import com.nadim.bikepart.ui.receiving.ArrivalRoute
import com.nadim.bikepart.ui.receiving.ReceiveProductsRoute
import com.nadim.bikepart.ui.reports.ReportsRoute
import com.nadim.bikepart.ui.sales.ReceiptRoute
import com.nadim.bikepart.ui.sales.SalesHistoryContent
import com.nadim.bikepart.ui.sales.SalesRoute
import com.nadim.bikepart.ui.scanner.ScanCamera
import com.nadim.bikepart.ui.scanner.ScanCameraContent
import com.nadim.bikepart.ui.scanner.ScanPurpose
import com.nadim.bikepart.ui.scanner.ScanRoute
import com.nadim.bikepart.ui.scanner.canScan
import com.nadim.bikepart.ui.settings.AppearanceRoute
import com.nadim.bikepart.ui.settings.DeveloperOptionRoute
import com.nadim.bikepart.ui.settings.MoreRoute
import com.nadim.bikepart.ui.settings.SyncStatusRoute
import com.nadim.bikepart.ui.settings.UpdateControls
import com.nadim.bikepart.ui.settings.UpdateReminderDialog
import com.nadim.bikepart.ui.stock.StockRoute
import com.nadim.bikepart.ui.templates.TemplateDetailRoute
import com.nadim.bikepart.ui.templates.TemplateFormRoute
import com.nadim.bikepart.ui.templates.TemplateListRoute
import com.nadim.bikepart.ui.theme.BikepartTheme
import com.nadim.bikepart.ui.theme.ShopSpacing
import com.nadim.bikepart.ui.theme.shopIconVector
import com.nadim.bikepart.updates.AppInstaller
import com.nadim.bikepart.updates.AppUpdater
import com.nadim.bikepart.updates.DownloadState
import com.nadim.bikepart.updates.InstallResult
import com.nadim.bikepart.updates.UpdateReminders
import com.nadim.bikepart.updates.UpdateState
import com.nadim.bikepart.updates.UpdateViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch


private data class MainDestination(val screen: Screen, val label: Int, val outlined: Int, val filled: Int)
private val destinations = listOf(
    MainDestination(Screen.Home, R.string.dest_home, R.drawable.ic_home, R.drawable.ic_home_filled),
    MainDestination(Screen.Stock, R.string.dest_stock, R.drawable.ic_stock, R.drawable.ic_stock_filled),
    MainDestination(Screen.Carts, R.string.dest_carts, R.drawable.ic_carts, R.drawable.ic_carts_filled),
    MainDestination(Screen.More, R.string.dest_more, R.drawable.ic_more, R.drawable.ic_more_filled),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShopApp(model: ShopViewModel = viewModel(), camera: ScanCameraContent = { result, failed -> ScanCamera(result, failed) },
    labelUsb: (android.content.Context, () -> Boolean) -> com.nadim.bikepart.printing.LabelUsbAccess = { _, cancelled ->
        model.usbLabelPrinterFactory.create(cancelled)
    },
    updater: @Composable () -> AppUpdater = { viewModel<UpdateViewModel>().updater },
    reminders: @Composable () -> UpdateReminders = { viewModel<UpdateViewModel>().reminders },
    installer: @Composable () -> AppInstaller = { viewModel<UpdateViewModel>().installer },
    openMemberReview: Boolean = false, onMemberReviewHandled: () -> Unit = {},
    openApprovalHint: Map<String, String>? = null, onApprovalHintHandled: (Map<String, String>) -> Unit = {}) {
    val access by model.access.collectAsStateWithLifecycle()
    val membership = access.membership
    val ownProfileRow by model.ownMemberProfile.collectAsStateWithLifecycle()
    val ownProfile = ownProfileRow?.takeIf { it.uid == access.uid }
    val ownRole = ownProfile?.let { row ->
        ShopRole.entries.firstOrNull { it.wireName == row.role }
    }
    val context = LocalContext.current
    LaunchedEffect(access.uid) {
        if (access.uid != null) FcmTokenRegistrar.register(context)
    }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(membership?.role) {
        if (BuildConfig.BUILD_TYPE != "staging" && membership?.role == ShopRole.Admin &&
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    // Keep the legacy Release/Admin prompt unchanged. An opted-in Staging
    // member receives at most one prompt per account during this UI session;
    // denial or repeated access rechecks do not restart the prompt.
    var approvalPromptedUids by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    LaunchedEffect(membership?.uid, access.status) {
        val member = membership
        if (BuildConfig.APPROVAL_HUB_STAGING && model.approvalHubEnabled && member != null &&
            access.status == com.nadim.bikepart.sync.ShopAccess.Status.Verified && member.role in
                setOf(ShopRole.Admin, ShopRole.Owner, ShopRole.Staff) &&
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            nextApprovalNotificationPromptHistory(approvalPromptedUids, member.uid)?.let { updated ->
                approvalPromptedUids = updated
                notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
    val gate = onboardingGate(access, ownRole)
    val snapshot by model.state.collectAsStateWithLifecycle()
    val workspaceKey = snapshot?.datasetId?.takeIf(String::isNotBlank)?.let { datasetId ->
        membership?.let {
            listOf(datasetId, it.uid, it.role.wireName, it.permissions.map { permission -> permission.wireName }
                .sorted().joinToString(",")).joinToString(":")
        }
    }
    val discardWorkspace = when (gate) {
        OnboardingGate.Onboarding, OnboardingGate.PendingApproval -> true
        OnboardingGate.SignIn -> access.status != com.nadim.bikepart.sync.ShopAccess.Status.Checking
        else -> false
    }
    val workspaceState = rememberAuthorizedWorkspaceState(workspaceKey, discardWorkspace)
    val cameraRecovery = remember(context) { CameraRecoveryStore(context) }
    LaunchedEffect(workspaceKey, discardWorkspace, access.status, membership) {
        cameraRecovery.discardIfForeign(workspaceKey, discardWorkspace ||
            membership == null && access.status == com.nadim.bikepart.sync.ShopAccess.Status.Failed)
    }
    key(access.uid, membership) {
        when (gate) {
            OnboardingGate.Authorized -> {
                val authorized = membership!!
                val phoneSetup by model.phoneSetup.collectAsStateWithLifecycle()
                val setupFailure by model.setupFailure.collectAsStateWithLifecycle()
                val photoMode by model.managedPhotoMode.collectAsStateWithLifecycle()
                val photoMetadataReady = snapshot?.takeIf { it.managedPhotoMode }?.managedPhotoMetadataReady
                    ?: (!model.managedPhotosEnabled || photoMode == com.nadim.bikepart.sync.ManagedPhotoMode.Legacy)
                CompositionLocalProvider(LocalShopMembership provides authorized,
                    com.nadim.bikepart.ui.components.LocalManagedPhotoCacheRevision provides snapshot?.takeIf { it.managedPhotoMode }?.managedPhotoCacheRevision,
                    com.nadim.bikepart.ui.components.LocalManagedPhotoMetadataReady provides photoMetadataReady) {
                    var hadReadyWorkspace by remember(workspaceKey) { mutableStateOf(false) }
                    val ready = setupGate(phoneSetup ?: com.nadim.bikepart.sync.PhoneSetup.NeedsSetup, setupFailure) ==
                        com.nadim.bikepart.ui.account.SetupGate.Ready
                    if (ready && workspaceKey != null) SideEffect { hadReadyWorkspace = true }
                    if (ready) {
                        val shopContent: @Composable () -> Unit = {
                            AuthorizedShopApp(model, authorized, camera, labelUsb, updater, reminders, installer, openMemberReview, onMemberReviewHandled, workspaceKey, cameraRecovery, openApprovalHint, onApprovalHintHandled)
                        }
                        // Use the normal loading/error content before the dataset is known.
                        if (workspaceKey == null) shopContent()
                        else workspaceState.SaveableStateProvider(workspaceKey, shopContent)
                    } else {
                        // A proof recheck is still an authorization gate. Keep the
                        // theme stable, but never render the previous shop contents.
                        BikepartTheme(appearance = snapshot?.appearance ?: Appearance.System) {
                            if (shouldShowWorkspaceRecheck(phoneSetup, setupFailure, hadReadyWorkspace && workspaceKey != null)) {
                                ShopWorkspaceRecheckSurface()
                            } else PhoneSetupRoute(model)
                        }
                    }
                }
            }
            OnboardingGate.PendingApproval -> BikepartTheme {
                PendingApprovalRoute(model, access.pendingMember ?: ownProfile?.toShopMember())
            }
            OnboardingGate.Onboarding -> BikepartTheme { OnboardingRoute(model) }
            OnboardingGate.SignIn, OnboardingGate.Checking -> BikepartTheme {
                GoogleAccountRoute(null, access, model, showBack = false)
            }
        }
    }
}

/** A previously ready workspace can be checking again. This non-sensitive
 * surface replaces the entire shop immediately; no stale pixels or actions.
 */
@Composable
internal fun ShopWorkspaceRecheckSurface() {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(ShopSpacing.content)) {
            ShopLoadingIndicator()
            Text(stringResource(R.string.phone_setup_checking), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    }
}

/** Preserve the last verified workspace across transient gates without composing it. */
@Composable
internal fun rememberAuthorizedWorkspaceState(
    workspaceKey: String?,
    discardWorkspace: Boolean,
): androidx.compose.runtime.saveable.SaveableStateHolder {
    val workspaceState = rememberSaveableStateHolder()
    var retainedWorkspaceKey by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(workspaceKey, discardWorkspace) {
        val previous = retainedWorkspaceKey
        if (previous != null && (discardWorkspace || workspaceKey != null && previous != workspaceKey)) {
            workspaceState.removeState(previous)
            retainedWorkspaceKey = null
        }
        if (workspaceKey != null && !discardWorkspace) retainedWorkspaceKey = workspaceKey
    }
    return workspaceState
}

@OptIn(ExperimentalMaterial3Api::class)
@Suppress("DEPRECATION")
@Composable
private fun AuthorizedShopApp(
    model: ShopViewModel,
    membership: ShopMembership,
    camera: ScanCameraContent,
    labelUsb: (android.content.Context, () -> Boolean) -> com.nadim.bikepart.printing.LabelUsbAccess,
    updater: @Composable () -> AppUpdater,
    reminders: @Composable () -> UpdateReminders,
    installer: @Composable () -> AppInstaller,
    openMemberReview: Boolean,
    onMemberReviewHandled: () -> Unit,
    cameraWorkspaceKey: String?,
    cameraRecovery: CameraRecoveryStore,
    openApprovalHint: Map<String, String>?,
    onApprovalHintHandled: (Map<String, String>) -> Unit,
) {
    val unlock = remember(membership.uid, membership.role) { com.nadim.bikepart.diagnostics.DiagnosticUnlock() }
    var diagnosticsUnlocked by remember(membership.uid, membership.role) { mutableStateOf(false) }
    var diagnosticExporting by remember { mutableStateOf(false) }
    var capturedBugReportUri by rememberSaveable { mutableStateOf<String?>(null) }
    var systemBugReportOutcome by rememberSaveable {
        mutableStateOf<com.nadim.bikepart.diagnostics.SystemBugReportOutcome?>(null)
    }
    val diagnosticAvailable = com.nadim.bikepart.diagnostics.diagnosticAllowed(membership.role, BuildConfig.BUILD_TYPE, diagnosticsUnlocked)
    fun testToolsAllowed() = com.nadim.bikepart.diagnostics.diagnosticTestToolsAllowed(
        model.access.value.membership?.role, BuildConfig.BUILD_TYPE, BuildConfig.CONNECTED_STAGING,
    )
    val availableDestinations = destinations.filter { membership.allows(it.screen) }
    val updateService = updater()
    val reminderService = reminders()
    val installService = installer()
    val updateState by updateService.state.collectAsStateWithLifecycle()
    val downloadState by updateService.downloadState.collectAsStateWithLifecycle()
    val updateScope = rememberCoroutineScope()
    var updateJob by remember { mutableStateOf<Job?>(null) }
    val invalidApkMsg = stringResource(R.string.update_install_invalid)
    val permissionNeededMsg = stringResource(R.string.update_install_permission_needed)
    val installFailedMsg = stringResource(R.string.update_install_failed)
    var installError by remember { mutableStateOf<String?>(null) }
    var installing by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val photoUnavailable = stringResource(R.string.photo_unavailable_choose_it_again_or)
    val diagnosticShareTitle = stringResource(R.string.diagnostics_export)
    val lifecycle = LocalLifecycleOwner.current.lifecycle


    DisposableEffect(lifecycle, updateService, reminderService) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) {
                if (BuildConfig.BUILD_TYPE != "staging" && reminderService.shouldCheckAutomatically() && updateJob?.isActive != true) {
                    reminderService.recordCheckAttempt()
                    updateJob = updateScope.launch {
                        try { updateService.check() } catch (_: Exception) {}
                    }
                }
            } else if (event == Lifecycle.Event.ON_STOP) {
                updateJob?.cancel()
                if (context.findActivity()?.isChangingConfigurations != true) updateService.cancelDownload()
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); updateJob?.cancel() }
    }
    val stockState = rememberSaveableStateHolder()
    val resolver = androidx.compose.ui.platform.LocalContext.current.contentResolver
    val state by model.state.collectAsStateWithLifecycle()
    val error by model.error.collectAsStateWithLifecycle()
    val shopOpenError by model.shopOpenError.collectAsStateWithLifecycle()
    val busy by model.busy.collectAsStateWithLifecycle()
    val cartDraft by model.cartDraft.collectAsStateWithLifecycle()
    val customerSuggestions by model.customerSuggestions.collectAsStateWithLifecycle()
    val localCapture by model.localCapture.collectAsStateWithLifecycle()
    val recoveryCapture by model.recoveryCapture.collectAsStateWithLifecycle()
    val backupBusy by model.backupBusy.collectAsStateWithLifecycle()
    val backupError by model.backupError.collectAsStateWithLifecycle()
    val backupSaved by model.backupSaved.collectAsStateWithLifecycle()
    val exportedCaptureId by model.exportedCaptureId.collectAsStateWithLifecycle()
    val recoveryExport = exportedCaptureId != null && exportedCaptureId == recoveryCapture?.id
    val backStack = rememberSaveable(saver = screenBackStackSaver) {
        mutableStateListOf<Screen>(Screen.Home)
    }
    var stockQuery by rememberSaveable { mutableStateOf("") }
    var stockHealth by rememberSaveable { mutableStateOf<String?>(null) }
    var stockSession by rememberSaveable { mutableIntStateOf(0) }
    var destination by rememberSaveable(stateSaver = screenSaver) { mutableStateOf<Screen>(Screen.Home) }
    var route by rememberSaveable(stateSaver = screenSaver) { mutableStateOf<Screen>(Screen.Home) }
    var selectedId by rememberSaveable { mutableStateOf("") }
    var recoveredCameraDraft by remember { mutableStateOf<CameraRecoveryDraft?>(null) }
    fun discardCameraDraft() {
        cameraRecovery.discard()
        recoveredCameraDraft = null
    }
    val checkoutReceipt by model.checkoutReceipt.collectAsStateWithLifecycle()
    val checkoutRequest by model.checkoutRequest.collectAsStateWithLifecycle()
    val stockRequest by model.stockRequest.collectAsStateWithLifecycle()
    val primaryCheckoutEnabled = model.primaryCheckoutEnabled
    val approvalHubEnabled = model.approvalHubEnabled
    val approvalBusy by model.approvalBusy.collectAsStateWithLifecycle()
    val primaryCheckoutStatus by model.primaryCheckoutStatus.collectAsStateWithLifecycle()
    val checkoutAccess by model.access.collectAsStateWithLifecycle()
    val remoteAccessVerified by model.verifiedWorkspaceAccess.collectAsStateWithLifecycle()
    val approvalNotificationContext = LocalContext.current
    LaunchedEffect(approvalHubEnabled, remoteAccessVerified, checkoutAccess.status, membership.uid, lifecycle) {
        if (!approvalHubEnabled || !remoteAccessVerified || checkoutAccess.status != com.nadim.bikepart.sync.ShopAccess.Status.Verified) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (BuildConfig.APPROVAL_HUB_STAGING &&
                !com.nadim.bikepart.notifications.ApprovalSystemNotifications.allowed(approvalNotificationContext)) return@repeatOnLifecycle
            FcmTokenRegistrar.refreshApprovalToken()
            FcmTokenRegistrar.approvalToken.collectLatest { token ->
                if (token != null && (!BuildConfig.APPROVAL_HUB_STAGING ||
                    com.nadim.bikepart.notifications.ApprovalSystemNotifications.allowed(approvalNotificationContext))) try { model.registerApprovalNotificationToken(token) }
                catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { /* The authoritative in-app inbox remains available. */ }
            }
        }
    }
    val readSession by model.salesReadSession.collectAsStateWithLifecycle()
    val salesSession = readSession?.takeIf { it.member == membership }
    fun mayOpen(screen: Screen): Boolean = if (screen == Screen.DeveloperOption) diagnosticAvailable
        else if (screen == Screen.AdminPermissions) model.adminGrantEnabled && remoteAccessVerified &&
            checkoutAccess.status == com.nadim.bikepart.sync.ShopAccess.Status.Verified && membership.role == ShopRole.Admin
        else membership.allows(screen, primaryCheckoutEnabled, approvalHubEnabled) ||
            (screen == Screen.Receipt && model.checkoutReceipt.value?.cartId == selectedId)

    fun selectTab(screen: Screen) {
        if (!mayOpen(screen)) return
        if (backStack.any { it in listOf(Screen.Create, Screen.Edit, Screen.TemplateForm) }) discardCameraDraft()
        model.error.value = null
        Snapshot.withMutableSnapshot {
            destination = screen
            route = screen
            backStack.clear()
            backStack.add(screen)
        }
    }
    fun navigateTo(targetRoute: Screen) {
        if (!mayOpen(targetRoute)) return
        model.error.value = null
        Snapshot.withMutableSnapshot {
            route = targetRoute
            if (backStack.lastOrNull() != targetRoute) backStack.add(targetRoute)
        }
    }
    fun openHistoryReceipt(cartId: String) {
        selectedId = cartId
        navigateTo(Screen.Receipt)
    }
    LaunchedEffect(openMemberReview, membership.role) {
        if (openMemberReview && membership.role == ShopRole.Admin) {
            navigateTo(if (approvalHubEnabled) Screen.Approvals else Screen.GoogleAccount)
        }
        if (openMemberReview) onMemberReviewHandled()
    }
    LaunchedEffect(openApprovalHint, membership, approvalHubEnabled, remoteAccessVerified, checkoutAccess.status, busy, approvalBusy) {
        val data = openApprovalHint ?: return@LaunchedEffect
        if (!approvalHubEnabled) { onApprovalHintHandled(data); return@LaunchedEffect }
        if (!remoteAccessVerified || checkoutAccess.status != com.nadim.bikepart.sync.ShopAccess.Status.Verified || busy || approvalBusy) return@LaunchedEffect
        val hint = com.nadim.bikepart.notifications.ApprovalNotificationHint.parse(data)
        try {
            val id = hint?.let { model.resolveApprovalNotification(it) }
            if (id != null) navigateTo(Screen.ApprovalRequest(id))
            onApprovalHintHandled(data)
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { onApprovalHintHandled(data) }
    }
    val currentRoute by rememberUpdatedState(route)
    val currentReceiptShareId by rememberUpdatedState(selectedId)
    val currentReceiptShareMember by rememberUpdatedState(membership)
    val receiptShareLauncher = remember(context) { com.nadim.bikepart.receipt.AndroidReceiptShareLauncher(context) }
    LaunchedEffect(model, lifecycle, receiptShareLauncher) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            model.checkoutReceiptShares.collect { event ->
                if (event.cartId == currentReceiptShareId &&
                    currentRoute in listOf(Screen.Checkout, Screen.Receipt) &&
                    currentReceiptShareMember.uid == event.actorUid &&
                    currentReceiptShareMember.allows(ShopPermission.Checkout) &&
                    model.access.value.membership?.uid == event.actorUid &&
                    model.access.value.membership?.allows(ShopPermission.Checkout) == true) {
                    val message = when {
                        event.request == null -> R.string.receipt_share_text_too_large
                        !receiptShareLauncher.openText(event.request) -> R.string.receipt_whatsapp_unavailable
                        else -> null
                    }
                    message?.let { android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_LONG).show() }
                }
            }
        }
    }
    val currentDestination by rememberUpdatedState(destination)
    val currentBusy by rememberUpdatedState(busy)
    val currentBackupBusy by rememberUpdatedState(backupBusy)
    val currentDownloadState by rememberUpdatedState(downloadState)
    var correctionKind by rememberSaveable { mutableStateOf(CorrectionKind.PhysicalCount.name) }
    var correctionOperation by rememberSaveable { mutableStateOf("") }
    var newCartId by rememberSaveable { mutableStateOf("") }
    var scanPurpose by rememberSaveable { mutableStateOf(ScanPurpose.Catalog.name) }
    var scanReturn by rememberSaveable { mutableStateOf<Screen>(Screen.Create) }
    var arrivalOperation by rememberSaveable { mutableStateOf("") }
    fun canScan(purpose: ScanPurpose) = membership.canScan(purpose)
    fun scan(purpose: ScanPurpose, returnRoute: Screen) {
        if (!canScan(purpose)) return
        scanPurpose = purpose.name
        scanReturn = returnRoute
        navigateTo(Screen.Scan)
    }
    fun receive(id: String) { selectedId = id; arrivalOperation = java.util.UUID.randomUUID().toString(); navigateTo(Screen.Arrival) }
    var checkoutVersion by rememberSaveable { mutableLongStateOf(0L) }
    var attemptedCheckoutCart by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(route, selectedId, attemptedCheckoutCart, state != null, membership) {
        if (state != null && selectedId.isNotEmpty() &&
            ((primaryCheckoutEnabled && route in listOf(Screen.Cart, Screen.Checkout)) ||
                (route == Screen.Checkout && selectedId == attemptedCheckoutCart))) {
            model.watchCheckoutReceipt(selectedId)
        }
    }
    val currentCheckoutReceipt = checkoutReceipt?.takeIf { it.cartId == selectedId }
    val currentCheckoutRequest = checkoutRequest?.takeIf { it.cartId == selectedId }
    LaunchedEffect(route, currentCheckoutRequest) {
        if (primaryCheckoutEnabled && route == Screen.Cart &&
            currentCheckoutRequest?.let { it.frozen || it.state == "terminal-closed" } == true) navigateTo(Screen.Checkout)
    }
    val historicalReceipt = if (
        salesSession != null && selectedId.isNotBlank() &&
        (route == Screen.Receipt || (!primaryCheckoutEnabled && route in listOf(Screen.Cart, Screen.Checkout))) && currentCheckoutReceipt == null
    ) key(salesSession, selectedId) {
        val results = remember(salesSession, selectedId) {
            salesSession.receipt(selectedId)
        }
        results.collectAsStateWithLifecycle(initialValue = null).value
    } else null
    val selectedSale = currentCheckoutReceipt ?: historicalReceipt
    LaunchedEffect(route, selectedSale) {
        if (!mayOpen(route) || route == Screen.Scan && !canScan(ScanPurpose.valueOf(scanPurpose))) selectTab(Screen.Home)
    }
    LaunchedEffect(route, selectedSale) {
        if (route in listOf(Screen.Cart, Screen.Checkout) && selectedSale != null) { navigateTo(Screen.Receipt) }
    }
    LaunchedEffect(route, selectedId) {
        if (route != Screen.Cart) model.clearCustomerLookup()
    }
    LaunchedEffect(state != null, route) {
        if (state != null && (route in listOf(Screen.Cart, Screen.CartProducts) || route is Screen.Scan && scanPurpose == ScanPurpose.Sale.name) && cartDraft == null) model.openCart(selectedId)
    }
    var catalogPayload by rememberSaveable { mutableStateOf<String?>(null) }
    var formSession by rememberSaveable { mutableIntStateOf(0) }
    var createOperation by rememberSaveable(formSession) { mutableStateOf(java.util.UUID.randomUUID().toString()) }
    var templateId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedCategoryId by rememberSaveable { mutableStateOf("") }
    val catalog = catalogPayload?.let { decodeCatalog(it) }
    val template = if (BuildConfig.PRODUCT_TEMPLATES_ENABLED) state?.templates?.find { it.id == templateId } else null
    fun beginCatalog(draft: CatalogDraft, target: Screen, id: String? = null) {
        if (!mayOpen(target)) return
        discardCameraDraft()
        formSession++; catalogPayload = draft.encode(); templateId = id; navigateTo(target)
    }
    val product = state?.products?.find { it.id == selectedId }

    // A new process might be started by FileProvider before the old Activity
    // result returns. Only an authorized Ready workspace can reopen its form.
    LaunchedEffect(cameraWorkspaceKey, state?.datasetId) {
        val shop = state ?: return@LaunchedEffect
        val workspace = cameraWorkspaceKey ?: return@LaunchedEffect
        // FileProvider can start a process while the camera is still writing.
        // Wait until our Activity is foreground before examining that output.
        lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
        if (model.access.value.membership != membership ||
            model.phoneSetup.value != com.nadim.bikepart.sync.PhoneSetup.Ready ||
            model.state.value?.datasetId != shop.datasetId) return@LaunchedEffect
        val recovered = cameraRecovery.forRestart(workspace, System.currentTimeMillis()) ?: return@LaunchedEffect
        if (membership.role != ShopRole.Admin || !membership.allows(ShopPermission.EditProducts)) {
            discardCameraDraft(); return@LaunchedEffect
        }
        val screen = when (recovered.mode) {
            ProductFormMode.Create -> Screen.Create
            ProductFormMode.Edit -> Screen.Edit
            ProductFormMode.Template -> Screen.TemplateForm
        }
        if (!mayOpen(screen) ||
            recovered.mode == ProductFormMode.Edit && shop.products.none { it.id == recovered.productId && it.availableForSelection } ||
            recovered.mode == ProductFormMode.Template && recovered.templateId != null &&
                shop.templates.none { it.id == recovered.templateId && !it.retired }) {
            discardCameraDraft(); return@LaunchedEffect
        }
        if (recovered.initialCatalog != null && runCatching { decodeCatalog(recovered.initialCatalog) }.isFailure) {
            discardCameraDraft(); return@LaunchedEffect
        }
        // Claim for this process at the route transition. A subsequent process
        // still sees the pending file; transient gates in this process do not
        // reapply an older snapshot. Do not change the original expiry.
        cameraRecovery.claim(recovered)
        recoveredCameraDraft = recovered
        selectedId = recovered.productId
        templateId = recovered.templateId
        catalogPayload = recovered.initialCatalog
        formSession++
        Snapshot.withMutableSnapshot {
            destination = if (screen == Screen.TemplateForm) Screen.More else Screen.Stock
            backStack.clear()
            backStack.add(destination)
            if (screen == Screen.Edit) backStack.add(Screen.Detail)
            if (screen == Screen.TemplateForm) backStack.add(Screen.Templates)
            route = screen
            backStack.add(screen)
        }
        model.error.value = null
        timber.log.Timber.d("step=product_camera outcome=recovered")
    }

    fun back() {
        if (approvalBusy && (route == Screen.Approvals || route is Screen.ApprovalRequest || route == Screen.PrimaryReplacementRequest || route == Screen.PermissionChangeRequest)) return
        if (route in listOf(Screen.Create, Screen.Edit, Screen.TemplateForm)) discardCameraDraft()
        if (route is Screen.Scan) {
            if (backStack.getOrNull(backStack.lastIndex - 1) == scanReturn) {
                Snapshot.withMutableSnapshot {
                    backStack.removeLastOrNull()
                    route = scanReturn
                }
                model.error.value = null
            } else {
                navigateTo(scanReturn)
            }
            return
        }
        if (route is Screen.Cart) {
            val draft = cartDraft
            val isUntouchedNewCart = newCartId == selectedId && draft != null &&
                draft.cart.editVersion == 0L && draft.customer.isBlank() && draft.phone.isBlank() && draft.address.isBlank() && draft.quantities.isEmpty()
            if (isUntouchedNewCart) {
                model.write(ShopPermission.Checkout, { discardCart(draft.cart.id, draft.cart.editVersion) }, {
                    newCartId = ""; selectTab(Screen.Carts)
                })
            } else {
                model.flushCart { newCartId = ""; selectTab(Screen.Carts) }
            }
            return
        }
        if (primaryCheckoutEnabled && route == Screen.Checkout &&
            currentCheckoutRequest?.let { it.frozen || it.state == "terminal-closed" } == true) {
            attemptedCheckoutCart = ""
            selectedId = ""
            selectTab(Screen.Carts)
            return
        }
        if (route == Screen.Receipt && backStack.getOrNull(backStack.lastIndex - 1) in
            listOf(Screen.Cart, Screen.Checkout)
        ) {
            // This receipt closed a draft. Popping to that draft or its checkout would
            // immediately reopen the receipt through the completed-sale recovery effect.
            attemptedCheckoutCart = ""
            newCartId = ""
            selectedId = ""
            selectTab(if (mayOpen(Screen.Carts)) Screen.Carts else Screen.Home)
            return
        }
        val target = when (route) {
            Screen.Checkout, Screen.CartProducts -> Screen.Cart
            Screen.Receipt -> Screen.Sales
            Screen.Detail -> if (product?.let { it.archived || it.deleted } == true) Screen.ArchivedProducts else destination
            Screen.Edit, Screen.Fields, Screen.Correction, Screen.Labels, is Screen.ProductHistory -> Screen.Detail
            Screen.Arrival -> Screen.ReceiveProducts
            Screen.TemplateDetail, Screen.TemplateForm -> Screen.Templates
            is Screen.CategoryDetail -> Screen.Categories
            else -> destination
        }
        model.error.value = null
        Snapshot.withMutableSnapshot {
            if (backStack.size > 1) backStack.removeLastOrNull()
            route = backStack.lastOrNull() ?: target
        }
    }
    fun newCart() { model.write(ShopPermission.Checkout, { selectedId = createSaleDraft() }, { newCartId = selectedId; model.openCart(selectedId); destination = Screen.Carts; navigateTo(Screen.Cart) }) }
    fun formStateKey(screen: Screen) = "form:$formSession:$screen:$selectedId:$catalogPayload"
    // A fresh Edit must not restore a discarded or previously saved draft.
    fun editProductDetails() {
        discardCameraDraft()
        stockState.removeState(formStateKey(Screen.Edit))
        navigateTo(Screen.Edit)
    }
    fun addProduct() { discardCameraDraft(); catalogPayload = null; formSession++; navigateTo(Screen.Create) }
    fun openStock(health: StockHealth?, query: String = "") {
        stockState.removeState("stock:$stockSession")
        stockSession++
        stockHealth = health?.name
        stockQuery = query
        selectTab(Screen.Stock)
    }
    fun selectPrimaryTab(screen: Screen) {
        if (!shouldSelectPrimaryTab(route, destination, screen)) return
        if (screen == Screen.Stock) openStock(null) else selectTab(screen)
    }
    // Only the neutral loading surface needs a fallback handler. Loaded
    // destinations have exactly one Navigation 3 gesture/commit owner.
    rememberShopLocalBackPreview(
        enabled = state == null && backStack.size > 1,
        onBack = { if (!busy) back() },
    )
    val selectedCart = state?.carts?.find { it.id == selectedId }

    var searchQuery by rememberSaveable { mutableStateOf("") }
    val searchBarContent: @Composable RowScope.() -> Unit = {
        ShopSearchField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            label = stringResource(R.string.search_products),
            enabled = !busy,
            onSubmit = {
                val query = searchQuery.trim()
                if (query.isNotEmpty()) openStock(null, query)
            },
            scanLabel = stringResource(R.string.search_scan_stock),
            onScan = { scan(ScanPurpose.Catalog, Screen.Home) },
        )
    }

    BikepartTheme(appearance = state?.appearance ?: Appearance.System) {
        val canvas = MaterialTheme.colorScheme.surface
        BoxWithConstraints(Modifier
            .fillMaxSize()
            .background(canvas)) {
            val useRail = maxWidth >= 600.dp && route in listOf(Screen.Home, Screen.Stock, Screen.Carts, Screen.More)
            Scaffold(
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                bottomBar = {
                    if (route in listOf(Screen.Home, Screen.Stock, Screen.Carts, Screen.More) && !useRail) {
                        ShopBottomBar(membership, destination, busy, ::selectPrimaryTab)
                    }
                },
            ) { padding ->
                Row(Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .consumeWindowInsets(padding)
                    .imePadding()) {
                    if (useRail) {
                        NavigationRail {
                            availableDestinations.forEach { item ->
                                val selected = item.screen == destination
                                NavigationRailItem(
                                    selected = selected,
                                    enabled = !busy,
                                    onClick = { selectPrimaryTab(item.screen) },
                                    icon = { Icon(shopIconVector(if (selected) item.filled else item.outlined), null) },
                                    label = { DestinationLabel(stringResource(item.label)) },
                                )
                            }
                        }
                    }
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        ErrorSnackbarHost(route) {
                            // Keep errors at the editable field when its route can show them.
                            // A duplicate snackbar can cover Exact amount at large font sizes.
                            val inlineCashError = route == Screen.Checkout && error?.field == ProductField.CashReceived &&
                                selectedSale == null && state?.carts?.any { it.id == selectedId } == true &&
                                currentCheckoutRequest?.let { it.frozen || it.state == "terminal-closed" } != true
                            val displayedError = shopOpenError ?: error.takeUnless {
                                (route == Screen.Cart && cartDraft != null) || inlineCashError
                            }
                            ErrorSnackbar(displayedError?.message, blocking = state == null, attempt = displayedError)
                            val shop = state
                            if (shop == null) {
                                Scaffold(
                                    modifier = Modifier.fillMaxSize(),
                                    topBar = { ShopRouteAppBar(title = stringResource(R.string.dest_home), showBack = false) },
                                ) { loadingPadding ->
                                    Box(
                                        Modifier
                                            .fillMaxSize()
                                            .padding(loadingPadding)
                                            .consumeWindowInsets(loadingPadding),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (displayedError == null) {
                                            Column(
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                                verticalArrangement = Arrangement.spacedBy(
                                                    ShopSpacing.content
                                                ),
                                            ) {
                                                ShopLoadingIndicator()
                                                Text(
                                                    stringResource(R.string.opening_shop),
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.semantics {
                                                        liveRegion = LiveRegionMode.Polite
                                                    },
                                                )
                                            }
                                        }
                                    }
                                }
                                return@ErrorSnackbarHost
                            }
                            val formContext = ProductFormRouteContext(
                                shop = shop,
                                product = product,
                                busy = busy,
                                error = error,
                                stateHolder = stockState,
                                stateKey = formStateKey(route),
                                routeKey = "$route:$selectedId:$catalogPayload",
                                lookups = ProductLookups(
                                    option = { definition, name, selected ->
                                        model.write(ShopPermission.EditProducts, { selected(createOption(definition, name)) })
                                    },
                                ),
                                loadPhoto = model::readPhoto,
                                onManageCategory = { id ->
                                    selectedCategoryId = id
                                    navigateTo(Screen.CategoryDetail(id))
                                },
                                onChange = { model.error.value = null },
                                recoveredCameraDraft = recoveredCameraDraft,
                                persistCameraDraft = if (cameraWorkspaceKey != null && membership.role == ShopRole.Admin &&
                                    mayOpen(route) && route in listOf(Screen.Create, Screen.Edit, Screen.TemplateForm)) { form, pendingName, replacement ->
                                    val mode = when (route) {
                                        Screen.Edit -> ProductFormMode.Edit
                                        Screen.TemplateForm -> ProductFormMode.Template
                                        else -> ProductFormMode.Create
                                    }
                                    if (model.access.value.membership != membership ||
                                        model.phoneSetup.value != com.nadim.bikepart.sync.PhoneSetup.Ready ||
                                        model.state.value?.datasetId != shop.datasetId) false
                                    else {
                                        val ok = cameraRecovery.write(CameraRecoveryDraft(cameraWorkspaceKey, mode,
                                            selectedId.takeIf { mode == ProductFormMode.Edit }.orEmpty(),
                                            templateId.takeIf { mode == ProductFormMode.Template }, catalogPayload,
                                            form, pendingName, replacement, System.currentTimeMillis(), cameraRecovery.process))
                                        // After a cancelled/received result, don't leave a stale pending capture if disk is full.
                                        if (!ok && pendingName == null) cameraRecovery.clear(keepPhotos = true)
                                        ok
                                    }
                                } else null,
                                onSave = save@ { mode, input ->
                                    if (mode == ProductFormMode.Template && !BuildConfig.PRODUCT_TEMPLATES_ENABLED) return@save
                                    // Never revive a Create that might already have committed if the process dies after Save.
                                    cameraRecovery.clear(keepPhotos = true)
                                    recoveredCameraDraft = null
                                    val editing =
                                        if (mode == ProductFormMode.Edit) product else null
                                    val importPhoto = { uri: String ->
                                        com.nadim.bikepart.shop.PhotoChange.Import {
                                            resolver.openInputStream(uri.toUri())
                                                ?: throw com.nadim.bikepart.shop.ShopValidation(
                                                    com.nadim.bikepart.shop.ProductField.Photo,
                                                    photoUnavailable,
                                                )
                                        }
                                    }
                                    val selectedPhotos = input.photoUris.map(importPhoto)
                                    val keepCatalogPhoto = input.catalog.photo != null && !input.photoRemoved
                                    val photo = if (mode == ProductFormMode.Create && keepCatalogPhoto) {
                                        com.nadim.bikepart.shop.PhotoChange.Keep
                                    } else selectedPhotos.firstOrNull() ?: if (input.photoRemoved) {
                                        com.nadim.bikepart.shop.PhotoChange.Remove
                                    } else {
                                        com.nadim.bikepart.shop.PhotoChange.Keep
                                    }
                                    val saved: () -> Unit = {
                                        val draftUris = input.photoUris + input.photoDraft?.items.orEmpty().mapNotNull { it.uri }
                                        draftUris.distinct().forEach { uri ->
                                            com.nadim.bikepart.ui.components.deleteSavedCameraDraft(context, uri.toUri())
                                        }
                                        if (mode == ProductFormMode.Edit && backStack.lastOrNull() == Screen.Edit) {
                                            backStack.removeLastOrNull()
                                        }
                                        navigateTo(
                                            if (mode == ProductFormMode.Template) {
                                                Screen.TemplateDetail
                                            } else {
                                                Screen.Detail
                                        }
                                        )
                                    }
                                    if (mode == ProductFormMode.Create && primaryCheckoutEnabled) {
                                        model.submitCatalogOpening(com.nadim.bikepart.sync.PrimaryCatalogOpeningCommand(
                                            createOperation, input.catalog, input.openingPieces, input.priceRupees, input.allowSimilar,
                                            input.locationIds, photo, if (keepCatalogPhoto) selectedPhotos else selectedPhotos.drop(1),
                                            input.buyingPriceRupees)) { id -> selectedId = id; saved() }
                                        return@save
                                    }
                                    model.writeProduct(
                                        { actor ->
                                            when (mode) {
                                                ProductFormMode.Template -> {
                                                    templateId = saveTemplate(
                                                        input.catalog,
                                                        templateId,
                                                        photo
                                                    )
                                                }

                                                ProductFormMode.Edit -> {
                                                    val existing = requireNotNull(editing)
                                                    editProduct(
                                                        existing.id,
                                                        input.catalog.title,
                                                        input.catalog.categoryId,
                                                        input.catalog.description,
                                                        input.catalog.attributes,
                                                        input.categoryMappings,
                                                        input.catalog.modelIds,
                                                        input.locationIds,
                                                        photo,
                                                        buyingPriceRupees = input.buyingPriceRupees.takeIf { actor.role == ShopRole.Admin },
                                                        sellingPriceRupees = input.sellingPriceEditRupees,
                                                        photoActorUid = actor.uid.takeIf { actor.role == ShopRole.Admin },
                                                        photoEdit = input.photoDraft?.takeIf { actor.role == ShopRole.Admin }?.let {
                                                            com.nadim.bikepart.shop.ProductPhotoEdit(it, importPhoto)
                                                        },
                                                    )
                                                }

                                                ProductFormMode.Create -> {
                                                    selectedId = createFromCatalog(
                                                        input.catalog,
                                                        input.openingPieces,
                                                        input.priceRupees,
                                                        input.allowSimilar,
                                                        input.locationIds,
                                                        photo,
                                                        additionalPhotos = if (keepCatalogPhoto) selectedPhotos else selectedPhotos.drop(1),
                                                        buyingPriceRupees = if (actor.role == ShopRole.Admin) input.buyingPriceRupees else "0",
                                                        photoActorUid = actor.uid.takeIf { actor.role == ShopRole.Admin },
                                                    )
                                                }
                                            }
                                        },
                                        saved,
                                    )
                                },
                            )
                            androidx.compose.runtime.CompositionLocalProvider(
                                LocalShopRouteBack provides ::back,
                            ) {
                                ShopNavigationDisplay(
                                    backStack = backStack,
                                    onBack = { if (!busy && !approvalBusy && backStack.size > 1) back() },
                                    modifier = Modifier.fillMaxSize(),
                                    motionAllowed = !busy,
                                    backBlocked = busy || approvalBusy || !mayOpen(route) ||
                                        (route == Screen.Scan && !canScan(ScanPurpose.valueOf(scanPurpose))),
                                    content = { key ->
                                    if (!mayOpen(key) || key == Screen.Scan && !canScan(ScanPurpose.valueOf(scanPurpose))) {
                                        return@ShopNavigationDisplay
                                    }
                                    when (key) {
                                        is Screen.Home -> {
                                            val recentSales = if (salesSession != null) key(salesSession) {
                                                val results = remember(salesSession) {
                                                    salesSession.recentSales()
                                                }
                                                results.collectAsStateWithLifecycle(initialValue = emptyList<SaleListEntry>()).value
                                            } else emptyList()
                                            HomeRoute(
                                                shop = shop,
                                                recentSales = recentSales,
                                                busy = busy,
                                                onAdd = ::addProduct,
                                                onStock = { openStock(it) },
                                                onNewSale = ::newCart,
                                                onCarts = { selectTab(Screen.Carts) },
                                                onReceive = { navigateTo(Screen.ReceiveProducts) },
                                                onSales = { navigateTo(Screen.Sales) },
                                                onSale = {
                                                    selectedId = it
                                                    model.error.value = null
                                                    navigateTo(Screen.Receipt)
                                                },
                                                searchBar = searchBarContent,
                                            )
                                        }
                                        is Screen.Stock -> {
                                            StockRoute(
                                                shop = shop,
                                                busy = busy,
                                                stateHolder = stockState,
                                                session = stockSession,
                                                initialHealth = stockHealth,
                                                initialQuery = stockQuery,
                                                loadPhoto = model::readPhoto,
                                                onAdd = ::addProduct,
                                                onOpen = {
                                                    selectedId = it; navigateTo(Screen.Detail)
                                                },
                                                onScan = { scan(ScanPurpose.Catalog, Screen.Stock) },
                                                onProductAction = { item, action ->
                                                    selectedId = item.id
                                                    model.error.value = null
                                                    when (action) {
                                                        "edit" -> editProductDetails()
                                                        "copy" -> beginCatalog(
                                                            shop.copyCatalog(item.id),
                                                            Screen.Create
                                                        )

                                                        "labels" -> navigateTo(Screen.Labels)
                                                        "receive" -> receive(item.id)
                                                    }
                                                },
                                            )
                                        }
                                        is Screen.Carts -> {
                                            CartsRoute(
                                                shop = shop,
                                                busy = busy,
                                                onNewCart = ::newCart,
                                                completedContent = if (membership.allows(Screen.Sales)) {
                                                    { SalesHistoryContent(salesSession, onOpenReceipt = ::openHistoryReceipt) }
                                                } else null,
                                                onOpenCart = { cartId ->
                                                    newCartId = ""
                                                    selectedId = cartId
                                                    model.openCart(cartId)
                                                    navigateTo(Screen.Cart)
                                                },
                                                onDeleteCarts = { versions ->
                                                    // Match the Checkout-authorized draft editor deletion; keep version checks in Room.
                                                    model.write(ShopPermission.Checkout, {
                                                        versions.forEach { (id, version) -> discardCart(id, version) }
                                                    })
                                                },
                                            )
                                        }
                                        is Screen.More -> {
                                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ShopSpacing.content)) {
                                                MoreRoute(
                                                    shop = shop,
                                                    busy = busy,
                                                    onOpenAppearance = { navigateTo(Screen.AppearanceSettings) },
                                                    onOpenPrinter = { navigateTo(Screen.PrinterSettings) },
                                                    onGoogleAccount = { navigateTo(Screen.GoogleAccount) },
                                                    onSyncStatus = { navigateTo(Screen.SyncStatus) },
                                                    primaryCheckoutEnabled = primaryCheckoutEnabled,
                                                    onApprovals = if (approvalHubEnabled) { { navigateTo(Screen.Approvals) } } else null,
                                                    onPermissionChange = if (approvalHubEnabled && membership.role in setOf(com.nadim.bikepart.sync.ShopRole.Owner,com.nadim.bikepart.sync.ShopRole.Staff)) { { navigateTo(Screen.PermissionChangeRequest) } } else null,
                                                    onDeveloperOption = { navigateTo(Screen.DeveloperOption) },
                                                    showDeveloper = diagnosticAvailable,
                                                    onVersionTap = if (BuildConfig.BUILD_TYPE == "release" && membership.role == ShopRole.Admin) {
                                                        {
                                                            if (!diagnosticsUnlocked && unlock.tap()) {
                                                                diagnosticsUnlocked = true
                                                                android.widget.Toast.makeText(context, R.string.diagnostics_unlocked, android.widget.Toast.LENGTH_SHORT).show()
                                                            }
                                                        }
                                                    } else null,
                                                    onCategories = { navigateTo(Screen.Categories) },
                                                    onFindingLookups = { navigateTo(Screen.FindingLookups) },
                                                    onArchived = { navigateTo(Screen.ArchivedProducts) },
                                                    onSales = { navigateTo(Screen.Sales) },
                                                    onReports = { navigateTo(Screen.Reports) },
                                                    onTemplates = { navigateTo(Screen.Templates) }, onBackups = { navigateTo(Screen.Backups) },
                                                    updates = { if (BuildConfig.BUILD_TYPE != "staging") UpdateControls(updateService.installed, updateState, downloadState, {
                                                        if (updateJob?.isActive != true && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                                                            updateJob = updateScope.launch { updateService.check() }
                                                        }
                                                    }, { installError = null; updateService.startDownload() }, updateService::cancelDownload,
                                                    installError = installError, installing = installing, installNow = {
                                                        val ready = downloadState as? DownloadState.Ready
                                                        if (ready != null && !busy && !installing) {
                                                            installing = true
                                                            installError = null
                                                            updateScope.launch {
                                                                try {
                                                                    when (installService.install(ready.apk, ready.release) {
                                                                        currentRoute in listOf(Screen.Home, Screen.Stock, Screen.Carts, Screen.More) && currentDestination == Screen.More && !currentBusy && !currentBackupBusy &&
                                                                            lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && currentDownloadState == ready
                                                                    }) {
                                                                        InstallResult.InvalidApk -> {
                                                                            updateService.discardInvalidDownload()
                                                                            installError = invalidApkMsg
                                                                        }
                                                                        InstallResult.PermissionRequired -> installError = permissionNeededMsg
                                                                        InstallResult.Failed -> installError = installFailedMsg
                                                                        InstallResult.Success, InstallResult.Cancelled -> Unit
                                                                    }
                                                                } finally { installing = false }
                                                            }
                                                        }
                                                    },
                                                    installLater = {
                                                        // Retain completed file in ready state, keeping it accessible in More
                                                    }) })
                                            }
                                        }
                                        Screen.PrinterSettings -> {
                                            com.nadim.bikepart.ui.labels.PrinterSettingsRoute(shop, model, busy)
                                        }
                                        is Screen.AppearanceSettings -> {
                                            AppearanceRoute(
                                                appearance = shop.appearance,
                                                busy = busy,
                                                onAppearance = model::changeAppearance,
                                            )
                                        }
                                        // The legacy key only reaches here defensively after state restore.
                                        Screen.Approvals -> com.nadim.bikepart.ui.approval.VerifiedApprovalCenterRoute(
                                            model, membership, remoteAccessVerified && checkoutAccess.status == com.nadim.bikepart.sync.ShopAccess.Status.Verified,
                                            onOpen = { navigateTo(Screen.ApprovalRequest(it)) },
                                        )
                                        is Screen.ApprovalRequest -> com.nadim.bikepart.ui.approval.VerifiedApprovalRequestRoute(
                                            model, membership, remoteAccessVerified && checkoutAccess.status == com.nadim.bikepart.sync.ShopAccess.Status.Verified, key.requestId,
                                            onViewSync = { navigateTo(Screen.SyncStatus) }, onViewRequests = { navigateTo(Screen.Approvals) },
                                        )
                                        Screen.PermissionChangeRequest -> com.nadim.bikepart.ui.approval.VerifiedPermissionChangeRequestRoute(
                                            model, membership, remoteAccessVerified && checkoutAccess.status == com.nadim.bikepart.sync.ShopAccess.Status.Verified,
                                            onSubmitted = { navigateTo(Screen.ApprovalRequest(it)) }, onCancel = ::back,
                                        )
                                        Screen.PrimaryReplacementRequest -> com.nadim.bikepart.ui.approval.VerifiedPrimaryReplacementRequestRoute(
                                            model, membership, remoteAccessVerified && checkoutAccess.status == com.nadim.bikepart.sync.ShopAccess.Status.Verified,
                                            onSubmitted = { navigateTo(Screen.ApprovalRequest(it)) }, onCancel = ::back,
                                        )
                                        is Screen.CatalogSync, is Screen.SyncStatus -> {
                                            val photoStatus by model.photoSyncStatus.collectAsStateWithLifecycle()
                                            val liveSync by model.liveSync.collectAsStateWithLifecycle()
                                            val primarySetup by model.primaryDeviceSetup.collectAsStateWithLifecycle()
                                            val primarySetupError by model.primaryDeviceSetupError.collectAsStateWithLifecycle()
                                            val accessRechecking by model.setupBusy.collectAsStateWithLifecycle()
                                            val requestDashboard by model.primaryRequestDashboard.collectAsStateWithLifecycle()
                                            val lostRecovery by model.primaryLostRecovery.collectAsStateWithLifecycle()
                                            val lostRecoveryBusy by model.primaryLostRecoveryBusy.collectAsStateWithLifecycle()
                                            val lostRecoveryFailed by model.primaryLostRecoveryFailed.collectAsStateWithLifecycle()
                                            LaunchedEffect(primaryCheckoutEnabled, checkoutAccess, remoteAccessVerified, primaryCheckoutStatus?.state, busy) {
                                                if (primaryCheckoutEnabled && !busy) model.refreshPrimaryDeviceSetup()
                                            }
                                            val intent by model.primaryApprovalIntent.collectAsStateWithLifecycle()
                                            val intentReady by model.primaryApprovalIntentReady.collectAsStateWithLifecycle()
                                            val pendingApproval = intent?.takeIf { remoteAccessVerified &&
                                                it.actorUid == membership.uid && it.request.scope == primarySetup?.scope &&
                                                it.request.installationId == primarySetup?.deviceCode }?.request
                                            SyncStatusRoute(shop, photoStatus, busy || approvalBusy,
                                                liveSync, primaryCheckoutEnabled = primaryCheckoutEnabled,
                                                approvalEnabled = approvalHubEnabled,
                                                pendingApproval = pendingApproval,
                                                approvalIntentReady = intentReady,
                                                onRequestPrimaryApproval = if (approvalHubEnabled) { { reason ->
                                                    model.requestPrimaryApproval(reason) { navigateTo(Screen.ApprovalRequest(it)) }
                                                } } else null,
                                                onOpenApprovals = if (approvalHubEnabled) { { navigateTo(Screen.Approvals) } } else null,
                                                onOpenReplacementRequest = if (approvalHubEnabled) { { navigateTo(Screen.PrimaryReplacementRequest) } } else null,
                                                primarySetup = primarySetup,
                                                primarySetupVerifiedAccess = checkoutAccess.status == com.nadim.bikepart.sync.ShopAccess.Status.Verified && remoteAccessVerified,
                                                accessRechecking = accessRechecking,
                                                requestDashboard = requestDashboard,
                                                onCancelDashboardRequest = model::cancelDashboardRequest,
                                                primarySetupError = primarySetupError,
                                                onRefreshPrimarySetup = { model.refreshPrimaryDeviceSetup(clearError = true) },
                                                onEnrollPrimaryDevice = { model.changePrimaryDeviceSetup(com.nadim.bikepart.sync.PrimaryDeviceSetupAction.Enroll) },
                                                onSelectPrimaryDevice = { model.changePrimaryDeviceSetup(com.nadim.bikepart.sync.PrimaryDeviceSetupAction.Select, it) },
                                                onActivatePrimaryDevice = { model.changePrimaryDeviceSetup(com.nadim.bikepart.sync.PrimaryDeviceSetupAction.Activate) },
                                                onDrainPrimaryDevice = { model.changePrimaryDeviceSetup(com.nadim.bikepart.sync.PrimaryDeviceSetupAction.Drain, expectedAuthority = it) },
                                                primarySetupBlockedReason = primaryCheckoutStatus?.blockedReason,
                                                lostRecovery = lostRecovery, lostRecoveryBusy = lostRecoveryBusy,
                                                lostRecoveryFailed = lostRecoveryFailed, onLostRecovery = model::changePrimaryLostRecovery)
                                        }
                                        is Screen.GoogleAccount -> {
                                            val access by model.access.collectAsStateWithLifecycle()
                                            GoogleAccountRoute(shop, access, model,
                                                onAdminPermissions = if (mayOpen(Screen.AdminPermissions)) { { navigateTo(Screen.AdminPermissions) } } else null)
                                        }
                                        Screen.AdminPermissions -> {
                                            com.nadim.bikepart.ui.account.AdminPermissionsRoute(
                                                checkoutAccess.takeIf { remoteAccessVerified } ?: com.nadim.bikepart.sync.ShopAccess(),
                                                approvalHubEnabled, model::adminGrantSnapshot, model::submitAdminGrant,
                                                onApprovalHub = { navigateTo(Screen.Approvals) },
                                            )
                                        }
                                        is Screen.DeveloperOption -> {
                                            if (diagnosticAvailable) {
                                                DeveloperOptionRoute(
                                                    busy = busy || diagnosticExporting,
                                                    onFill = { onAdded ->
                                                        if (testToolsAllowed()) model.write(action = { addDummyData() }, done = onAdded)
                                                    },
                                                    allowTestTools = testToolsAllowed(),
                                                    onExport = {
                                                        val member = model.access.value.membership
                                                        fun authorized() = model.access.value.membership == member &&
                                                            member == membership &&
                                                            com.nadim.bikepart.diagnostics.diagnosticAllowed(member.role, BuildConfig.BUILD_TYPE, diagnosticsUnlocked)
                                                        if (authorized() && !diagnosticExporting) {
                                                            diagnosticExporting = true
                                                            updateScope.launch {
                                                                try {
                                                                    val uri = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                                                        val diagnostic = com.nadim.bikepart.diagnostics.captureDiagnosticState(
                                                                            context, model.access.value.status, model.primaryDiagnosticState(),
                                                                            model.liveSync.value, model.photoSyncStatus.value,
                                                                        )
                                                                        com.nadim.bikepart.diagnostics.diagnosticShareUri(context, diagnostic)
                                                                    }
                                                                    if (authorized()) context.startActivity(android.content.Intent.createChooser(
                                                                        com.nadim.bikepart.diagnostics.diagnosticShareIntent(uri),
                                                                        diagnosticShareTitle,
                                                                    ))
                                                                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                                                    throw cancelled
                                                                } catch (_: Exception) {
                                                                    android.widget.Toast.makeText(context, R.string.diagnostics_failed, android.widget.Toast.LENGTH_SHORT).show()
                                                                } finally {
                                                                    diagnosticExporting = false
                                                                }
                                                            }
                                                        }
                                                    },
                                                    onCaptureSystemBugReport = {
                                                        fun authorized() = model.access.value.membership == membership &&
                                                            com.nadim.bikepart.diagnostics.diagnosticAllowed(
                                                                membership.role, BuildConfig.BUILD_TYPE, diagnosticsUnlocked,
                                                            )
                                                        if (authorized() && !diagnosticExporting) {
                                                            diagnosticExporting = true
                                                            capturedBugReportUri = null
                                                            systemBugReportOutcome = null
                                                            updateScope.launch {
                                                                try {
                                                                    systemBugReportOutcome = com.nadim.bikepart.diagnostics.prepareSystemBugReport(
                                                                        authorized = ::authorized,
                                                                        capture = {
                                                                            val accessStatus = model.access.value.status
                                                                            val primary = model.primaryDiagnosticState()
                                                                            val live = model.liveSync.value
                                                                            val photos = model.photoSyncStatus.value
                                                                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                                                                val diagnostic = com.nadim.bikepart.diagnostics.captureDiagnosticState(
                                                                                    context, accessStatus, primary, live, photos,
                                                                                )
                                                                                com.nadim.bikepart.diagnostics.diagnosticShareUri(context, diagnostic)
                                                                            }
                                                                        },
                                                                        onCaptured = { capturedBugReportUri = it.toString() },
                                                                        openSettings = {
                                                                            com.nadim.bikepart.diagnostics.openSystemBugReportSettings(
                                                                                model.access.value.membership?.takeIf { it == membership }?.role,
                                                                                BuildConfig.BUILD_TYPE, diagnosticsUnlocked,
                                                                                context.findActivity()?.let { activity -> { intent -> activity.startActivity(intent) } },
                                                                            )
                                                                        },
                                                                    )
                                                                } finally {
                                                                    diagnosticExporting = false
                                                                }
                                                            }
                                                        }
                                                    },
                                                    systemBugReportOutcome = systemBugReportOutcome,
                                                    onShareCaptured = capturedBugReportUri?.let { savedUri ->
                                                        {
                                                            if (model.access.value.membership == membership &&
                                                                com.nadim.bikepart.diagnostics.diagnosticAllowed(
                                                                    membership.role, BuildConfig.BUILD_TYPE, diagnosticsUnlocked,
                                                                ) && !diagnosticExporting
                                                            ) {
                                                                val uri = android.net.Uri.parse(savedUri)
                                                                if (!com.nadim.bikepart.diagnostics.diagnosticSnapshotAvailable(context, uri)) {
                                                                    capturedBugReportUri = null
                                                                    systemBugReportOutcome = com.nadim.bikepart.diagnostics.SystemBugReportOutcome.SnapshotUnavailable
                                                                } else try {
                                                                    context.startActivity(android.content.Intent.createChooser(
                                                                        com.nadim.bikepart.diagnostics.diagnosticShareIntent(uri),
                                                                        diagnosticShareTitle,
                                                                    ))
                                                                } catch (_: Exception) {
                                                                    android.widget.Toast.makeText(context, R.string.diagnostics_failed, android.widget.Toast.LENGTH_SHORT).show()
                                                                }
                                                            }
                                                        }
                                                    },
                                                )
                                            }
                                        }
                                        is Screen.Backups -> {
                                            if (shop.managedPhotoMode && model.managedPhotosEnabled) {
                                                com.nadim.bikepart.ui.backups.ManagedPortableBackupRoute(model)
                                            } else BackupsRoute(
                                                model = model,
                                                shop = shop,
                                                localCapture = localCapture,
                                                recoveryCapture = recoveryCapture,
                                                busy = backupBusy,
                                                error = backupError,
                                                saved = backupSaved,
                                                recoveryExport = recoveryExport,
                                            )
                                        }
                                        is Screen.Scan -> {
                                            ScanRoute(
                                                shop = shop,
                                                purpose = ScanPurpose.valueOf(scanPurpose),
                                                visible = { route == Screen.Scan },
                                                barcodeHistory = model.barcodeHistory,
                                                busy = busy,
                                                error = error,
                                                camera = camera,
                                                manual = {
                                                    navigateTo(
                                                        when (ScanPurpose.valueOf(scanPurpose)) {
                                                            ScanPurpose.Sale -> Screen.CartProducts
                                                            ScanPurpose.Receiving -> Screen.ReceiveProducts
                                                            ScanPurpose.Catalog, ScanPurpose.ProductDetail -> Screen.CatalogSearch
                                                        },
                                                    )
                                                },
                                                onChange = { model.error.value = null },
                                                add = { id, pieces ->
                                                    cartDraft?.let { draft ->
                                                        model.write(
                                                            ShopPermission.Checkout,
                                                            {
                                                                addCartProduct(
                                                                    draft.cart.id,
                                                                    draft.cart.editVersion,
                                                                    id,
                                                                    pieces
                                                                )
                                                            },
                                                            {
                                                                model.openCart(draft.cart.id); navigateTo(
                                                                Screen.Cart
                                                            )
                                                            },
                                                        )
                                                    }
                                                },
                                                receive = ::receive,
                                                open = {
                                                    selectedId = it; navigateTo(Screen.Detail)
                                                },
                                                copy = { beginCatalog(it, Screen.Create) },
                                                cart = cartDraft?.cart,
                                                link = link@ { code, target, revision, done ->
                                                    if (!BuildConfig.PRODUCT_TEMPLATES_ENABLED && target.kind == BarcodeTargetKind.Template) return@link
                                                    model.write(ShopPermission.EditProducts, {
                                                        linkBarcode(
                                                            code,
                                                            target,
                                                            expectedAssignmentRevision = revision
                                                        )
                                                    }, done)
                                                },
                                            )
                                        }

                                        is Screen.ReceiveProducts -> {
                                            ReceiveProductsRoute(
                                                shop = shop,
                                                busy = busy,
                                                loadPhoto = model::readPhoto,
                                                onScan = {
                                                    scan(
                                                        ScanPurpose.Receiving,
                                                        Screen.ReceiveProducts
                                                    )
                                                },
                                                onSelect = ::receive,
                                                onUseTemplate = {
                                                    if (BuildConfig.PRODUCT_TEMPLATES_ENABLED) beginCatalog(
                                                        shop.prefillTemplate(
                                                            it
                                                        ), Screen.Create
                                                    )
                                                },
                                            )
                                        }

                                        is Screen.CatalogSearch -> {
                                            CatalogSearchRoute(
                                                shop = shop,
                                                busy = busy,
                                                loadPhoto = model::readPhoto,
                                                onScan = {
                                                    scan(
                                                        ScanPurpose.Catalog,
                                                        Screen.CatalogSearch
                                                    )
                                                },
                                                onSelect = {
                                                    selectedId = it
                                                    navigateTo(Screen.Detail)
                                                },
                                                onUseTemplate = {
                                                    if (BuildConfig.PRODUCT_TEMPLATES_ENABLED) beginCatalog(
                                                        shop.prefillTemplate(
                                                            it
                                                        ), Screen.Create
                                                    )
                                                },
                                            )
                                        }
                                        is Screen.Arrival -> {
                                            LaunchedEffect(primaryCheckoutEnabled, arrivalOperation, membership) {
                                                if (primaryCheckoutEnabled) model.watchPrimaryStockRequest(arrivalOperation)
                                            }
                                            val request = stockRequest?.takeIf { it.requestId == arrivalOperation }
                                            ArrivalRoute(
                                                product = product,
                                                operationId = arrivalOperation,
                                                busy = busy,
                                                error = error,
                                                onChange = { model.error.value = null },
                                                save = { pieces, cost, sellingPrice ->
                                                    product?.let { selected -> model.submitStockArrival(arrivalOperation, selected.id, pieces, cost, sellingPrice) {
                                                        navigateTo(Screen.Detail)
                                                    } }
                                                },
                                                primaryMode = primaryCheckoutEnabled,
                                                request = request,
                                                canCancelRequest = request?.let { it.state == "unsent" || (checkoutAccess.status == com.nadim.bikepart.sync.ShopAccess.Status.Verified && remoteAccessVerified) } == true,
                                                onCancelRequest = { request?.let { model.cancelStockRequest(it.requestId) } },
                                            )
                                        }
                                        is Screen.Cart -> {
                                            CartRoute(
                                                shop = shop,
                                                draft = cartDraft,
                                                busy = busy,
                                                error = error,
                                                edit = { model.editCart(customer = it) },
                                                editPhone = { model.editCart(phone = it) },
                                                editAddress = { model.editCart(address = it) },
                                                customerSuggestions = customerSuggestions,
                                                selectCustomerContact = model::selectCustomerContact,
                                                step = model::stepCart,
                                                removeProduct = model::removeCartProduct,
                                                addProduct = { navigateTo(Screen.CartProducts) },
                                                retry = { model.retryCart() },
                                                reload = model::reloadCart,
                                                checkout = {
                                                    model.flushCart {
                                                        val saved = requireNotNull(model.cartDraft.value).cart
                                                        if (saved.lines.isNotEmpty() && saved.lines.all { line ->
                                                                model.state.value?.products?.find { it.id == line.productId }?.availableForSelection == true
                                                            }) {
                                                            checkoutVersion = saved.editVersion
                                                            model.error.value = null
                                                            navigateTo(Screen.Checkout)
                                                        }
                                                    }
                                                },
                                            )
                                        }
                                        is Screen.Checkout -> {
                                            CheckoutRoute(
                                                shop = shop,
                                                cart = shop.carts.find { it.id == selectedId },
                                                sale = selectedSale,
                                                busy = busy,
                                                error = error,
                                                onChange = { model.error.value = null },
                                                onComplete = { cart, cash, consent ->
                                                    attemptedCheckoutCart = cart.id
                                                    model.completeCheckout(cart, checkoutVersion, cash, consent) {
                                                        navigateTo(Screen.Receipt)
                                                    }
                                                },
                                                onOpenSales = {
                                                    model.error.value = null
                                                    navigateTo(Screen.Sales)
                                                },
                                                allowReceiptShare = !primaryCheckoutEnabled || primaryCheckoutStatus?.state == "primary",
                                                request = currentCheckoutRequest,
                                                canCancelRequest = currentCheckoutRequest?.let {
                                                    it.state == "unsent" || (checkoutAccess.status == com.nadim.bikepart.sync.ShopAccess.Status.Verified && remoteAccessVerified)
                                                } == true,
                                                onCancelRequest = { currentCheckoutRequest?.let { model.cancelPrimaryCheckout(it.cartId, it.requestId) } },
                                                canCloseLostReview = checkoutAccess.status == com.nadim.bikepart.sync.ShopAccess.Status.Verified && remoteAccessVerified,
                                                onCloseLostReview = { currentCheckoutRequest?.let { model.closeLostReviewedCheckout(it.cartId, it.requestId) } },
                                            )
                                        }
                                        Screen.Sales, is Screen.SalesForRange -> {
                                            val range = key as? Screen.SalesForRange
                                            SalesRoute(
                                                session = salesSession,
                                                initialFrom = range?.from?.let(java.time.LocalDate::parse),
                                                initialUntil = range?.until?.let(java.time.LocalDate::parse),
                                                onOpenReceipt = ::openHistoryReceipt,
                                            )
                                        }
                                        is Screen.Reports -> {
                                            ReportsRoute(
                                                session = salesSession,
                                                canShare = model::canShareSupplierRequest,
                                                onOpenReceiptDay = { fromDay, untilDay ->
                                                    navigateTo(Screen.SalesForRange(fromDay.toString(), untilDay.toString()))
                                                },
                                                onOpenProduct = {
                                                    selectedId = it
                                                    model.error.value = null
                                                    navigateTo(Screen.Detail)
                                                },
                                                onOpenStockHealth = { openStock(it) },
                                            )
                                        }
                                        is Screen.Receipt -> {
                                            ReceiptRoute(
                                                selectedSale,
                                                showSales = membership.allows(Screen.Sales),
                                                allowShare = mayOpen(Screen.Receipt),
                                                canShareNow = {
                                                    val active = model.access.value.membership
                                                    active != null && active.uid == membership.uid &&
                                                        model.state.value?.datasetId == shop.datasetId &&
                                                        (active.allows(ShopPermission.ReadSales) ||
                                                            active.allows(ShopPermission.Checkout) &&
                                                            model.checkoutReceipt.value?.id == selectedSale?.id)
                                                },
                                            ) {
                                                model.error.value = null
                                                if (membership.allows(Screen.Sales)) navigateTo(Screen.Sales) else selectTab(Screen.Carts)
                                            }
                                        }
                                        is Screen.CartProducts -> {
                                            CartProductsRoute(
                                                shop = shop,
                                                draft = cartDraft,
                                                busy = busy,
                                                error = error,
                                                loadPhoto = model::readPhoto,
                                                onScan = {
                                                    scan(
                                                        ScanPurpose.Sale,
                                                        Screen.CartProducts
                                                    )
                                                },
                                                onChange = { model.error.value = null },
                                                onAdd = { productId, pieces ->
                                                    val draft =
                                                        cartDraft ?: return@CartProductsRoute
                                                    model.write(
                                                        ShopPermission.Checkout,
                                                        {
                                                            addCartProduct(
                                                                draft.cart.id,
                                                                draft.cart.editVersion,
                                                                productId,
                                                                pieces
                                                            )
                                                        },
                                                        {
                                                            model.openCart(draft.cart.id); navigateTo(
                                                            Screen.Cart
                                                        )
                                                        },
                                                    )
                                                },
                                            )
                                        }

                                        is Screen.Create -> {
                                            LaunchedEffect(primaryCheckoutEnabled, createOperation, membership) {
                                                if (primaryCheckoutEnabled) model.watchPrimaryStockRequest(createOperation)
                                            }
                                            val request = stockRequest?.takeIf { it.requestId == createOperation && it.kind == "opening" }
                                            CreateProductRoute(formContext, catalog, request,
                                                canCancel = request?.let { it.state == "unsent" || (checkoutAccess.status == com.nadim.bikepart.sync.ShopAccess.Status.Verified && remoteAccessVerified) } == true,
                                                onCancel = { request?.let { model.cancelStockRequest(it.requestId) } },
                                                onOpen = { selectedId = createOperation; navigateTo(Screen.Detail) },
                                                onReview = { createOperation = java.util.UUID.randomUUID().toString() })
                                        }

                                        is Screen.Edit -> {
                                            EditProductRoute(formContext)
                                        }

                                        is Screen.TemplateForm -> {
                                            TemplateFormRoute(
                                                formContext,
                                                catalog,
                                                editing = templateId != null
                                            )
                                        }
                                        is Screen.Templates -> {
                                            TemplateListRoute(
                                                shop = shop,
                                                busy = busy,
                                                onCreate = {
                                                    beginCatalog(
                                                        CatalogDraft(),
                                                        Screen.TemplateForm
                                                    )
                                                },
                                                onOpen = {
                                                    templateId =
                                                        it; navigateTo(Screen.TemplateDetail)
                                                },
                                                onUse = {
                                                    if (BuildConfig.PRODUCT_TEMPLATES_ENABLED) beginCatalog(
                                                        shop.prefillTemplate(it),
                                                        Screen.Create
                                                    )
                                                },
                                            )
                                        }
                                        is Screen.TemplateDetail -> {
                                            TemplateDetailRoute(
                                                shop = shop,
                                                template = template,
                                                busy = busy,
                                                loadPhoto = model::readPhoto,
                                                onEdit = {
                                                    template?.let {
                                                        beginCatalog(
                                                            it.catalog,
                                                            Screen.TemplateForm,
                                                            it.id
                                                        )
                                                    }
                                                },
                                                onUse = {
                                                    if (BuildConfig.PRODUCT_TEMPLATES_ENABLED) template?.let {
                                                        beginCatalog(
                                                            shop.prefillTemplate(
                                                                it.id
                                                            ), Screen.Create
                                                        )
                                                    }
                                                },
                                                onRetire = {
                                                    if (BuildConfig.PRODUCT_TEMPLATES_ENABLED) template?.let { selected ->
                                                        model.write(ShopPermission.EditProducts, {
                                                            retireTemplate(
                                                                selected.id
                                                            )
                                                        })
                                                    }
                                                },
                                            )
                                        }
                                        is Screen.Correction -> {
                                            LaunchedEffect(primaryCheckoutEnabled, correctionOperation, membership) {
                                                if (primaryCheckoutEnabled) model.watchPrimaryStockRequest(correctionOperation)
                                            }
                                            val request = stockRequest?.takeIf { it.requestId == correctionOperation }
                                            CorrectionRoute(
                                                product = product,
                                                operationId = correctionOperation,
                                                kind = CorrectionKind.valueOf(correctionKind),
                                                busy = busy,
                                                error = error,
                                                onChange = { model.error.value = null },
                                                save = { quantity, reason -> product?.let { selected ->
                                                    model.submitStockCorrection(correctionOperation, selected.id, CorrectionKind.valueOf(correctionKind), quantity, reason, selected.quantity) {
                                                        navigateTo(Screen.Detail)
                                                    }
                                                } },
                                                primaryMode = primaryCheckoutEnabled,
                                                request = request,
                                                canCancelRequest = request?.let { it.state == "unsent" || (checkoutAccess.status == com.nadim.bikepart.sync.ShopAccess.Status.Verified && remoteAccessVerified) } == true,
                                                onCancelRequest = { request?.let { model.cancelStockRequest(it.requestId) } },
                                                saveReviewed = { quantity, reason, reviewed -> product?.let { selected ->
                                                    model.submitStockCorrection(correctionOperation, selected.id, CorrectionKind.valueOf(correctionKind), quantity, reason, reviewed) {
                                                        navigateTo(Screen.Detail)
                                                    }
                                                } },
                                            )
                                        }
                                        is Screen.ArchivedProducts -> {
                                            ArchivedProductsRoute(shop, model::readPhoto) {
                                                selectedId = it
                                                navigateTo(Screen.Detail)
                                            }
                                        }
                                        is Screen.Labels -> {
                                            LabelsRoute(shop, product, busy, error, labelUsb, model) {
                                                navigateTo(Screen.PrinterSettings)
                                            }
                                        }
                                        is Screen.ProductHistory -> ProductHistoryRoute(shop, key, salesSession, model.stockHistory)
                                        is Screen.Detail -> {
                                            val lifecycle = stockRequest?.takeIf { it.productId == product?.id &&
                                                it.kind in com.nadim.bikepart.sync.catalogLifecycleRequestKinds }
                                            ProductDetailRoute(
                                                shop = shop,
                                                product = product,
                                                salesSession = salesSession,
                                                busy = busy,
                                                error = error,
                                                loadPhoto = model::readPhoto,
                                                stockHistory = model.stockHistory,
                                                onHistory = ::navigateTo,
                                                lifecycleRequest = lifecycle,
                                                canCancelLifecycleRequest = lifecycle?.let { it.state == "unsent" ||
                                                    (checkoutAccess.status == com.nadim.bikepart.sync.ShopAccess.Status.Verified && remoteAccessVerified) } == true,
                                                onCancelLifecycleRequest = { lifecycle?.let { model.cancelStockRequest(it.requestId) } },
                                                onEdit = ::editProductDetails,
                                                onManageFields = { navigateTo(Screen.Fields) },
                                                onCopy = {
                                                    product?.let {
                                                        beginCatalog(
                                                            shop.copyCatalog(
                                                                it.id
                                                            ), Screen.Create
                                                        )
                                                    }
                                                },
                                                onMakeTemplate = {
                                                    if (BuildConfig.PRODUCT_TEMPLATES_ENABLED) product?.let {
                                                        beginCatalog(
                                                            shop.copyCatalog(
                                                                it.id
                                                            ), Screen.TemplateForm
                                                        )
                                                    }
                                                },
                                                onCorrection = { kind ->
                                                    model.error.value = null
                                                    correctionKind = kind.name
                                                    correctionOperation =
                                                        java.util.UUID.randomUUID().toString()
                                                    navigateTo(Screen.Correction)
                                                },
                                                onDelete = { product?.let { model.deleteProduct(it.id) } },
                                                onRestore = { product?.let { model.restoreProduct(it.id) } },
                                                onArchive = { product?.let { model.archiveProduct(it.id) } },
                                                onReceive = { product?.let { receive(it.id) } },
                                                onLabels = { navigateTo(Screen.Labels) },
                                                onChange = { model.error.value = null },
                                                onThresholdSave = { pieces ->
                                                    product?.let {
                                                        model.write(ShopPermission.EditProducts, {
                                                            setLowStockThreshold(
                                                                it.id,
                                                                pieces
                                                            )
                                                        })
                                                    }
                                                },
                                            )
                                        }
                                        is Screen.Fields -> {
                                            CatalogFieldsRoute(
                                                shop = shop,
                                                product = product,
                                                busy = busy,
                                                error = error,
                                                onChange = { model.error.value = null },
                                                actions = CatalogActions(
                                                    custom = { input, done ->
                                                        product?.let { selected ->
                                                            model.write(ShopPermission.EditProducts, {
                                                                createCustomAttribute(
                                                                    selected.id,
                                                                    input.name,
                                                                    input.type,
                                                                    input.required,
                                                                    input.unit
                                                                )
                                                            }, done)
                                                        }
                                                    },
                                                    promote = { id, name -> model.write(ShopPermission.EditProducts, { promoteCustomAttribute(id, name) }) },
                                                    retire = { id -> model.write(ShopPermission.EditProducts, { retireAttribute(id) }) },
                                                    retireOption = { id -> model.write(ShopPermission.EditProducts, { retireOption(id) }) },
                                                    required = { id, required -> model.write(ShopPermission.EditProducts, { setAttributeRequired(id, required) }) },
                                                    replace = { id, input, done ->
                                                        model.write(ShopPermission.EditProducts, {
                                                            replaceAttribute(
                                                                id,
                                                                input.name,
                                                                input.type,
                                                                input.required,
                                                                input.unit
                                                            )
                                                        }, done)
                                                    },
                                                ),
                                            )
                                        }
                                        is Screen.FindingLookups -> {
                                            FindingLookupsRoute(
                                                shop = shop,
                                                busy = busy,
                                                onRetireMake = { model.write(ShopPermission.EditProducts, { retireMake(it) }) },
                                                onRetireModel = { model.write(ShopPermission.EditProducts, { retireModel(it) }) },
                                                onRetireLocation = { model.write(ShopPermission.EditProducts, { retireLocation(it) }) },
                                                onCreateMake = { name, done -> model.write(ShopPermission.EditProducts, { createMake(name) }, done) },
                                                onCreateModel = { make, name, done ->
                                                    model.write(ShopPermission.EditProducts, {
                                                        createModel(
                                                            make,
                                                            name
                                                        )
                                                    }, done)
                                                },
                                                onCreateLocation = { name, done -> model.write(ShopPermission.EditProducts, { createLocation(name) }, done) },
                                                error = error,
                                                onChange = { model.error.value = null },
                                            )
                                        }
                                        is Screen.Categories -> {
                                            CategoriesRoute(
                                                shop = shop,
                                                busy = busy,
                                                onDelete = model::deleteCategory,
                                                onRestore = model::restoreCategory,
                                                onOpen = { id ->
                                                    selectedCategoryId = id
                                                    navigateTo(Screen.CategoryDetail(id))
                                                },
                                                onRename = { id, name ->
                                                    model.write(ShopPermission.EditProducts, { renameCategory(id, name) })
                                                },
                                                onCreate = { name ->
                                                    model.write(ShopPermission.EditProducts, {
                                                        createCategory(
                                                            name
                                                        )
                                                    })
                                                },
                                            )
                                        }

                                        is Screen.CategoryDetail -> {
                                            CategoryDetailRoute(
                                                shop = shop,
                                                categoryId = selectedCategoryId,
                                                busy = busy,
                                                error = error,
                                                onChange = { model.error.value = null },
                                                actions = CategoryFieldActions(
                                                    create = { input, done ->
                                                        model.write(ShopPermission.EditProducts, {
                                                            createAttribute(
                                                                categoryId = input.categoryId,
                                                                name = input.name,
                                                                type = input.type,
                                                                required = input.required,
                                                                unit = input.unit,
                                                            )
                                                        }, done)
                                                    },
                                                    createOption = { fieldId, name, done ->
                                                        model.write(
                                                            ShopPermission.EditProducts,
                                                            { createOption(fieldId, name) },
                                                            done
                                                        )
                                                    },
                                                    retire = { model.write(ShopPermission.EditProducts, { retireAttribute(it) }) },
                                                    retireOption = { model.write(ShopPermission.EditProducts, { retireOption(it) }) },
                                                    required = { id, required ->
                                                        model.write(ShopPermission.EditProducts, {
                                                            setAttributeRequired(
                                                                id,
                                                                required
                                                            )
                                                        })
                                                    },
                                                    replace = { id, input, done ->
                                                        model.write(ShopPermission.EditProducts, {
                                                            replaceAttribute(
                                                                id,
                                                                input.name,
                                                                input.type,
                                                                input.required,
                                                                input.unit,
                                                            )
                                                        }, done)
                                                    },
                                                ),
                                            )
                                        }
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }

            var reminderRevision by remember { mutableIntStateOf(0) }
            val availableUpdate = (updateState as? UpdateState.Available)?.release
            val isIdle = route in listOf(Screen.Home, Screen.Stock, Screen.Carts, Screen.More) && destination == Screen.Home && !busy && !backupBusy && error == null
            if (isIdle && availableUpdate != null &&
                reminderRevision >= 0 && reminderService.shouldShowReminder(availableUpdate) && downloadState !is DownloadState.Downloading &&
                downloadState !is DownloadState.Verifying) {
                UpdateReminderDialog(
                    release = availableUpdate,
                    onUpdate = {
                        reminderService.dismissReminder(availableUpdate)
                        reminderRevision++
                        selectTab(Screen.More)
                        updateService.startDownload()
                    },
                    onDismiss = {
                        reminderService.dismissReminder(availableUpdate)
                        reminderRevision++
                    }
                )
            }
        }
    }
}


/** Configuration changes recreate the activity but must not stop an active transfer. */
private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
internal fun ShopBottomBar(
    membership: ShopMembership,
    destination: Screen,
    busy: Boolean,
    onSelect: (Screen) -> Unit,
) {
    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
        destinations.filter { membership.allows(it.screen) }.forEach { item ->
            val selected = item.screen == destination
            NavigationBarItem(
                selected = selected,
                enabled = !busy,
                onClick = { onSelect(item.screen) },
                icon = { Icon(shopIconVector(if (selected) item.filled else item.outlined), null) },
                label = { DestinationLabel(stringResource(item.label)) },
            )
        }
    }
}

@Composable
private fun DestinationLabel(label: String) {
    Text(
        label,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
    )
}
