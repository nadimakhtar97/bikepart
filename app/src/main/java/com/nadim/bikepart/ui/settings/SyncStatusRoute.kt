package com.nadim.bikepart.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.nadim.bikepart.LiveSyncOverview
import com.nadim.bikepart.R
import com.nadim.bikepart.StockSyncOverview
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.sync.ProductPhotoSyncStatus
import com.nadim.bikepart.ui.components.ShopGroup
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier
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
) {
    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = { ShopRouteAppBar(stringResource(R.string.sync_status), showBack = true, enabled = !busy) },
    ) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            ShopGroup(spacing = ShopSpacing.small) {
                Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                    Text(stringResource(R.string.sync_local_first), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.sync_status_automatic_help),
                        style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.sync_connection_heading), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(if (liveSync.active) R.string.live_sync_active else R.string.live_sync_inactive))
                    Text(stringResource(if (liveSync.enrolled) R.string.live_sync_enrolled else R.string.live_sync_not_enrolled))
                    Text(stringResource(R.string.sync_confirmation_limit))
                    val photoReview = photoStatus != ProductPhotoSyncStatus.Ready &&
                        photoStatus != ProductPhotoSyncStatus.Syncing
                    if (!photoReview) Text(photoStatusText(if (shop.managedPhotoPendingCount > 0 && photoStatus == ProductPhotoSyncStatus.Ready) ProductPhotoSyncStatus.Syncing else photoStatus, shop.managedPhotoMode))

                    val edits = liveSync.edits
                    // The offline-sale total also guards reconciliation and includes conflicted sales.
                    val sales = stockSync.pendingOfflineSales - stockSync.conflicts.count { it.kind == "sale" }
                    val stock = stockSync.pending - sales
                    if (stockSync.pending > 0 || edits.held > 0 || edits.queued > 0 || edits.awaitingResult > 0 || shop.managedPhotoPendingCount > 0) {
                        Text(stringResource(R.string.sync_queue_heading), style = MaterialTheme.typography.titleMedium)
                        SyncCount(R.plurals.stock_sync_pending, stock)
                        SyncCount(R.plurals.stock_sync_offline_sales_pending, sales)
                        SyncCount(R.plurals.live_sync_held_intents, edits.held)
                        SyncCount(R.plurals.live_sync_queued, edits.queued)
                        SyncCount(R.plurals.live_sync_awaiting_result, edits.awaitingResult)
                        SyncCount(R.plurals.managed_photo_pending_updates, shop.managedPhotoPendingCount)
                    }
                    if (stockSync.conflicts.isNotEmpty() || photoReview || edits.rejected > 0) {
                        Text(stringResource(R.string.sync_review_heading), style = MaterialTheme.typography.titleMedium)
                        SyncCount(R.plurals.stock_sync_conflicts, stockSync.conflicts.size)
                        if (photoReview) Text(photoStatusText(photoStatus, shop.managedPhotoMode))
                        if (edits.rejected > 0) {
                            SyncCount(R.plurals.live_sync_rejected, edits.rejected)
                            if (edits.unsupportedRuntime) Text(stringResource(R.string.sync_unsupported_runtime))
                            Text(stringResource(R.string.sync_rejection_help))
                        }
                    }
                }
            }
            OfflineCheckoutControls(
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
private fun photoStatusText(status: ProductPhotoSyncStatus, managed: Boolean): String = stringResource(when (status) {
    ProductPhotoSyncStatus.Connect -> if (managed) R.string.managed_storage_connect_needed else R.string.private_photo_access_needed
    ProductPhotoSyncStatus.AccountMismatch -> R.string.private_photo_account_mismatch
    ProductPhotoSyncStatus.Ready -> if (managed) R.string.managed_photo_ready else R.string.private_photo_ready
    ProductPhotoSyncStatus.Syncing -> R.string.private_photo_syncing
    ProductPhotoSyncStatus.Retry -> if (managed) R.string.managed_photo_retry else R.string.private_photo_retry
    ProductPhotoSyncStatus.Conflict -> R.string.private_photo_conflict
    ProductPhotoSyncStatus.StorageFull -> R.string.managed_photo_storage_full
})

@Composable
private fun SyncCount(@androidx.annotation.PluralsRes label: Int, count: Int) {
    if (count > 0) Text(pluralStringResource(label, count, count))
}
