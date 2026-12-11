package com.nadim.bikepart.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.nadim.bikepart.CatalogSyncOverview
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
import java.text.DateFormat
import java.util.Date

@Composable
internal fun SyncStatusRoute(
    shop: ShopSnapshot,
    sync: CatalogSyncOverview,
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
            val lastSync = sync.lastSuccessfulSync?.let { DateFormat.getDateTimeInstance().format(Date(it)) }
            ShopGroup(spacing = ShopSpacing.small) {
                Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                    Text(stringResource(R.string.sync_status_automatic_help),
                        style = MaterialTheme.typography.bodySmall)
                    Text(pluralStringResource(R.plurals.catalog_pending_changes, sync.pending, sync.pending))
                    Text(stringResource(R.string.catalog_last_sync,
                        lastSync ?: stringResource(R.string.catalog_never_synced)))
                    if (sync.localOnlyProducts > 0) Text(pluralStringResource(
                        R.plurals.catalog_local_products, sync.localOnlyProducts, sync.localOnlyProducts,
                    ))
                    Text(pluralStringResource(R.plurals.stock_sync_pending, stockSync.pending, stockSync.pending))
                    Text(pluralStringResource(R.plurals.stock_sync_offline_sales_pending,
                        stockSync.pendingOfflineSales, stockSync.pendingOfflineSales))
                    Text(pluralStringResource(R.plurals.stock_sync_conflicts,
                        stockSync.conflicts.size, stockSync.conflicts.size))
                    Text(photoStatusText(photoStatus))
                    Text(stringResource(if (liveSync.active) R.string.live_sync_active else R.string.live_sync_inactive))
                    Text(stringResource(if (liveSync.enrolled) R.string.live_sync_enrolled else R.string.live_sync_not_enrolled))
                    if (liveSync.heldIntents > 0 || liveSync.legacyWritersBlocked) {
                        Text(pluralStringResource(R.plurals.live_sync_held_intents,
                            liveSync.heldIntents, liveSync.heldIntents))
                        if (liveSync.legacyWritersBlocked) Text(stringResource(R.string.live_sync_legacy_writers_blocked))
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
private fun photoStatusText(status: ProductPhotoSyncStatus): String = stringResource(when (status) {
    ProductPhotoSyncStatus.Connect -> R.string.private_photo_access_needed
    ProductPhotoSyncStatus.AccountMismatch -> R.string.private_photo_account_mismatch
    ProductPhotoSyncStatus.Ready -> R.string.private_photo_ready
    ProductPhotoSyncStatus.Syncing -> R.string.private_photo_syncing
    ProductPhotoSyncStatus.Retry -> R.string.private_photo_retry
    ProductPhotoSyncStatus.Conflict -> R.string.private_photo_conflict
})
