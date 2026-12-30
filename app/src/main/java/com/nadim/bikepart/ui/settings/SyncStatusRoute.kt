package com.nadim.bikepart.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import com.nadim.bikepart.LiveSyncOverview
import com.nadim.bikepart.R
import com.nadim.bikepart.StockSyncOverview
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.indianNumber
import com.nadim.bikepart.sync.ProductPhotoSyncStatus
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.components.ShopGroup
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier
import com.nadim.bikepart.ui.components.ShopStatusChip
import com.nadim.bikepart.ui.components.ShopStatusIconTile
import com.nadim.bikepart.ui.components.ShopStatusTone
import com.nadim.bikepart.ui.components.ShopTileGrid
import com.nadim.bikepart.ui.theme.ShopSpacing

@Composable
internal fun SyncStatusRoute(
    shop: ShopSnapshot,
    stockSync: StockSyncOverview,
    photoStatus: ProductPhotoSyncStatus,
    busy: Boolean,
    deviceDesignationId: String,
    onAssignOfflineCheckout: (String, Map<String, Long>, Boolean, () -> Unit, () -> Unit) -> Unit,
    onRetryStockChange: (com.nadim.bikepart.shop.StockSyncOutboxRow) -> Unit,
    onReconcileOfflineSale: (String, () -> Unit, () -> Unit) -> Unit,
    onRetireOfflineCheckout: (Boolean, () -> Unit, () -> Unit) -> Unit,
    liveSync: LiveSyncOverview = LiveSyncOverview(),
    primaryCheckoutEnabled: Boolean = false,
    primarySetup: com.nadim.bikepart.sync.PrimaryDeviceSetupState? = null,
    primarySetupVerifiedAccess: Boolean = false,
    primarySetupError: String? = null,
    onRefreshPrimarySetup: () -> Unit = {},
    onEnrollPrimaryDevice: () -> Unit = {},
    onSelectPrimaryDevice: (String) -> Unit = {},
    onActivatePrimaryDevice: () -> Unit = {},
    onDrainPrimaryDevice: (com.nadim.bikepart.sync.PrimaryAuthorityStatus) -> Unit = {},
    lostRecovery: com.nadim.bikepart.sync.PrimaryLostRecoveryUiState? = null,
    lostRecoveryBusy: Boolean = false,
    lostRecoveryFailed: Boolean = false,
    onLostRecovery: (com.nadim.bikepart.sync.PrimaryLostRecoveryAction) -> Unit = {},
    primarySetupBlockedReason: String? = null,
    accessRechecking: Boolean = false,
    requestDashboard: com.nadim.bikepart.sync.PrimaryRequestDashboard? = null,
    onCancelDashboardRequest: (com.nadim.bikepart.sync.PrimaryRequestDashboardItem) -> Unit = {},
) {
    val member = LocalShopMembership.current
    val adminCards = !primaryCheckoutEnabled || member?.role == ShopRole.Admin
    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = { ShopRouteAppBar(stringResource(R.string.sync_status), showBack = true, enabled = !busy) },
    ) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            if (accessRechecking) ShopGroup(title = stringResource(R.string.sync_access_heading)) {
                ShopStatusChip(stringResource(R.string.sync_access_rechecking), ShopStatusTone.Neutral)
                Text(stringResource(R.string.sync_access_rechecking_help), style = MaterialTheme.typography.bodyMedium)
            }
            if (adminCards || member?.allows(ShopPermission.EditProducts) == true) ProductEditsCard(liveSync)
            ConnectionCard(liveSync)
            if (adminCards) PhotoSyncCard(photoStatus, shop.managedPhotoMode, shop.managedPhotoPendingCount)
            if (primaryCheckoutEnabled) {
                PrimaryDeviceControls(primarySetup, primarySetupVerifiedAccess, busy || lostRecoveryBusy,
                    primarySetupError, onRefreshPrimarySetup, onEnrollPrimaryDevice, onSelectPrimaryDevice, onActivatePrimaryDevice, onDrainPrimaryDevice, primarySetupBlockedReason)
                PrimaryLostRecoveryControls(primarySetup, primarySetupVerifiedAccess, busy || lostRecoveryBusy,
                    lostRecovery, lostRecoveryFailed, onLostRecovery)
                PrimaryRequestsCard(requestDashboard?.takeIf { it.member == member && it.datasetId == shop.datasetId },
                    primarySetupVerifiedAccess, busy, onCancelDashboardRequest)
            } else OfflineCheckoutControls(
                shop = shop,
                stockSync = stockSync,
                busy = busy,
                deviceDesignationId = deviceDesignationId,
                onAssignOfflineCheckout = onAssignOfflineCheckout,
                onRetryStockChange = onRetryStockChange,
                onReconcileOfflineSale = onReconcileOfflineSale,
                onRetireOfflineCheckout = onRetireOfflineCheckout,
            )
        }
    }
}

@Composable
private fun ProductEditsCard(liveSync: LiveSyncOverview) {
    val edits = liveSync.edits
    ShopGroup(title = stringResource(R.string.sync_product_edits_heading)) {
        ShopTileGrid { tile ->
            SyncMetric(R.string.sync_metric_held, R.plurals.live_sync_held_intents, edits.held, tile, ShopStatusTone.Warning)
            SyncMetric(R.string.sync_metric_queued, R.plurals.live_sync_queued, edits.queued, tile)
            SyncMetric(R.string.sync_metric_awaiting_result, R.plurals.live_sync_awaiting_result, edits.awaitingResult, tile)
            SyncMetric(R.string.sync_metric_rejected, R.plurals.live_sync_rejected, edits.rejected, tile, ShopStatusTone.Danger)
        }
        if (edits.rejected > 0) {
            ShopStatusChip(stringResource(R.string.sync_review_heading), ShopStatusTone.Danger)
            if (edits.unsupportedRuntime) Text(stringResource(R.string.sync_unsupported_runtime),
                style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.sync_rejection_help), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun ConnectionCard(liveSync: LiveSyncOverview) {
    ShopGroup(title = stringResource(R.string.sync_connection_heading), spacing = ShopSpacing.medium) {
        SyncStateLine(
            icon = R.drawable.ic_cloud,
            title = stringResource(R.string.sync_live_status_label),
            status = stringResource(if (liveSync.active) R.string.sync_live_active_short else R.string.sync_live_inactive_short),
            description = stringResource(if (liveSync.active) R.string.live_sync_active else R.string.live_sync_inactive),
            tone = if (liveSync.active) ShopStatusTone.Success else ShopStatusTone.Warning,
        )
        SyncStateLine(
            icon = R.drawable.ic_phone,
            title = stringResource(R.string.sync_edit_upload_label),
            status = stringResource(if (liveSync.enrolled) R.string.sync_upload_ready_short else R.string.sync_upload_not_ready_short),
            description = stringResource(if (liveSync.enrolled) R.string.live_sync_enrolled else R.string.live_sync_not_enrolled),
            tone = if (liveSync.enrolled) ShopStatusTone.Success else ShopStatusTone.Warning,
        )
        Text(stringResource(R.string.sync_confirmation_limit), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(stringResource(R.string.sync_status_automatic_help), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SyncStateLine(icon: Int, title: String, status: String, description: String, tone: ShopStatusTone) {
    Row(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(ShopSpacing.medium)) {
        ShopStatusIconTile(icon, tone)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(ShopSpacing.tiny)) {
            Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(status, style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun PhotoSyncCard(initialStatus: ProductPhotoSyncStatus, managed: Boolean, pendingCount: Int) {
    // A local photo queue must not be displayed as fully ready.
    val status = if (pendingCount > 0 && initialStatus == ProductPhotoSyncStatus.Ready) ProductPhotoSyncStatus.Syncing else initialStatus
    val (badge, tone) = when (status) {
        ProductPhotoSyncStatus.Connect -> R.string.sync_photo_access_short to ShopStatusTone.Warning
        ProductPhotoSyncStatus.AccountMismatch -> R.string.sync_photo_account_short to ShopStatusTone.Danger
        ProductPhotoSyncStatus.Ready -> R.string.sync_photo_ready_short to ShopStatusTone.Success
        ProductPhotoSyncStatus.Syncing -> R.string.sync_photo_syncing_short to ShopStatusTone.Accent
        ProductPhotoSyncStatus.Retry -> R.string.sync_photo_retry_short to ShopStatusTone.Warning
        ProductPhotoSyncStatus.Conflict -> R.string.sync_photo_conflict_short to ShopStatusTone.Danger
        ProductPhotoSyncStatus.StorageFull -> R.string.sync_photo_storage_full_short to ShopStatusTone.Danger
    }
    ShopGroup(title = stringResource(R.string.sync_photo_heading), spacing = ShopSpacing.small) {
        ShopStatusChip(stringResource(badge), tone)
        Text(photoStatusText(status, managed), style = MaterialTheme.typography.bodyMedium)
        if (pendingCount > 0) Text(pluralStringResource(R.plurals.managed_photo_pending_updates, pendingCount, pendingCount),
            style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun photoStatusText(status: ProductPhotoSyncStatus, managed: Boolean): String = stringResource(when (status) {
    ProductPhotoSyncStatus.Connect -> if (managed) R.string.managed_storage_connect_needed else R.string.private_photo_access_needed
    ProductPhotoSyncStatus.AccountMismatch -> R.string.private_photo_account_mismatch
    ProductPhotoSyncStatus.Ready -> if (managed) R.string.managed_photo_ready else R.string.private_photo_ready
    ProductPhotoSyncStatus.Syncing -> R.string.private_photo_syncing
    ProductPhotoSyncStatus.Retry -> if (managed) R.string.managed_photo_retry else R.string.private_photo_retry
    ProductPhotoSyncStatus.Conflict -> R.string.private_photo_conflict
    ProductPhotoSyncStatus.StorageFull -> R.string.managed_photo_storage_full
})

/** Render a count with an explicit status, never as a server-confirmed total. TalkBack reads the full plural label. */
@Composable
internal fun SyncMetric(
    @androidx.annotation.StringRes label: Int,
    @androidx.annotation.PluralsRes description: Int,
    count: Int,
    modifier: Modifier = Modifier,
    nonzeroTone: ShopStatusTone = ShopStatusTone.Neutral,
) {
    val colors = MaterialTheme.colorScheme
    val (container, foreground) = when (nonzeroTone.takeIf { count > 0 } ?: ShopStatusTone.Neutral) {
        ShopStatusTone.Danger -> colors.errorContainer to colors.onErrorContainer
        ShopStatusTone.Warning -> colors.secondaryContainer to colors.onSecondaryContainer
        else -> colors.surfaceContainerHighest to colors.onSurface
    }
    val accessible = pluralStringResource(description, count, count)
    Surface(modifier.clearAndSetSemantics { contentDescription = accessible },
        shape = MaterialTheme.shapes.medium, color = container, contentColor = foreground) {
        Column(Modifier.fillMaxWidth().padding(ShopSpacing.medium), verticalArrangement = Arrangement.spacedBy(ShopSpacing.tiny)) {
            Text(indianNumber(count.toLong()), style = MaterialTheme.typography.headlineMedium)
            Text(stringResource(label), style = MaterialTheme.typography.bodyMedium)
        }
    }
}
