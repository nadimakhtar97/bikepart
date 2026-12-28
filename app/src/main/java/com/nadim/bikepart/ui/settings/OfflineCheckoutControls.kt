package com.nadim.bikepart.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.nadim.bikepart.R
import com.nadim.bikepart.StockSyncOverview
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.indianNumber
import com.nadim.bikepart.sync.canResumeAfterStockGrant
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.components.ShopGroup
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPanel
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.components.ShopStatusTone
import com.nadim.bikepart.ui.components.ShopTileGrid
import com.nadim.bikepart.ui.components.ShopTextField
import com.nadim.bikepart.ui.theme.ShopSpacing
import org.json.JSONObject

@Composable
internal fun OfflineCheckoutControls(
    shop: ShopSnapshot,
    stockSync: StockSyncOverview,
    busy: Boolean,
    deviceDesignationId: String,
    onAssignOfflineCheckout: (String, Map<String, Long>, Boolean, () -> Unit, () -> Unit) -> Unit,
    onRetryStockChange: (com.nadim.bikepart.shop.StockSyncOutboxRow) -> Unit,
    onReconcileOfflineSale: (String, () -> Unit, () -> Unit) -> Unit,
    onRetireOfflineCheckout: (Boolean, () -> Unit, () -> Unit) -> Unit,
) {
    val activeProducts = shop.products.filterNot { it.archived }.sortedBy { it.title.lowercase() }
    val context = LocalContext.current
    val existingDesignation = stockSync.activeOfflineDesignationId
        ?: shop.offlineStockAllocations.values.firstOrNull { it.designationId.isNotBlank() }?.designationId.orEmpty()
    var targetDesignation by rememberSaveable(shop.datasetId, existingDesignation) { mutableStateOf(existingDesignation) }
    val quantities = remember(shop.revision) {
        mutableStateMapOf<String, String>().apply {
            activeProducts.forEach { product ->
                put(product.id, (shop.offlineStockAllocations[product.id]?.remaining ?: 0L).toString())
            }
        }
    }
    var showAllocationSettings by rememberSaveable(shop.datasetId) { mutableStateOf(false) }
    var confirmReplacement by rememberSaveable { mutableStateOf(false) }
    var confirmRetirement by rememberSaveable { mutableStateOf(false) }

    val waitingSales = stockSync.pendingOfflineSales - stockSync.conflicts.count { it.kind == "sale" }
    val waitingStock = stockSync.pending - waitingSales
    ShopGroup(title = stringResource(R.string.stock_sync_title), spacing = ShopSpacing.medium) {
        ShopTileGrid { tile ->
            SyncMetric(R.string.sync_metric_stock, R.plurals.stock_sync_pending, waitingStock, tile)
            SyncMetric(R.string.sync_metric_offline_sales, R.plurals.stock_sync_offline_sales_pending, waitingSales, tile)
        }
        SyncMetric(R.string.sync_metric_stock_conflicts, R.plurals.stock_sync_conflicts,
            stockSync.conflicts.size, Modifier.fillMaxWidth(), ShopStatusTone.Danger)
        Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
            if (stockSync.conflicts.isEmpty()) {
                Text(stringResource(R.string.stock_sync_no_conflicts))
            } else {
                val member = LocalShopMembership.current
                ShopListGroup {
                    stockSync.conflicts.forEachIndexed { index, row ->
                        ShopListPanel(ShopListPosition(index, stockSync.conflicts.size)) {
                            val title = shop.products.firstOrNull { it.id == row.productId }?.title
                                ?: if (row.kind == "sale") stringResource(R.string.stock_sync_sale)
                                else stringResource(R.string.product_unavailable)
                            Text(title, style = MaterialTheme.typography.titleSmall)
                            Text(stockSyncConflictReason(row.conflict), style = MaterialTheme.typography.bodyMedium)
                            Text(stringResource(R.string.sync_remote_stock, row.remoteBalance?.takeIf { it >= 0 }?.let(::indianNumber)
                                ?: stringResource(R.string.stock_sync_balance_unknown)), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (row.canResumeAfterStockGrant(member)) ShopSecondaryButton(
                                onClick = { onRetryStockChange(row) }, enabled = !busy,
                            ) {
                                Text(stringResource(R.string.stock_sync_retry_after_access))
                            }
                        }
                    }
                }
                Text(stringResource(R.string.stock_sync_conflict_help), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    if (stockSync.offlineSaleReviews.isNotEmpty()) ShopGroup(title = stringResource(R.string.stock_sync_offline_review_title), spacing = ShopSpacing.small) {
        Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
            ShopListGroup {
                stockSync.offlineSaleReviews.forEachIndexed { index, review ->
                    ShopListPanel(ShopListPosition(index, stockSync.offlineSaleReviews.size)) {
                        val payload = remember(review.saleId, review.payloadJson) {
                            runCatching { JSONObject(review.payloadJson) }.getOrNull()
                        }
                        Text(stringResource(R.string.stock_sync_offline_review_receipt, review.saleId),
                            style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(R.string.stock_sync_offline_review_origin))
                        payload?.optJSONArray("lines")?.let { lines ->
                            for (index in 0 until lines.length()) {
                                val line = lines.optJSONObject(index) ?: continue
                                val productId = line.optString("productId")
                                val title =
                                    shop.products.firstOrNull { it.id == productId }?.title
                                        ?: stringResource(R.string.product_unavailable)
                                Text(stringResource(R.string.stock_sync_offline_review_line,
                                    title, indianNumber(line.optLong("quantity"))))
                            }
                            Text(stringResource(R.string.stock_sync_offline_review_total,
                                indianNumber(payload.optLong("totalRupees"))))
                        }
                        ShopPrimaryButton(stringResource(R.string.stock_sync_offline_review_confirm), enabled = !busy) {
                            onReconcileOfflineSale(review.saleId, {}, {})
                        }
                    }
                }
            }
        }
    }
    ShopGroup(title = stringResource(R.string.offline_stock_allocation_title), spacing = ShopSpacing.small) {
        Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
            Text(stringResource(R.string.offline_stock_allocation_help), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (shop.products.size > 450) Text(stringResource(R.string.offline_stock_product_limit))
            when (val active = stockSync.activeOfflineDesignationId) {
                null -> Text(stringResource(R.string.offline_stock_active_loading))
                "" -> Text(stringResource(R.string.offline_stock_active_none))
                else -> {
                    Text(stringResource(R.string.offline_stock_active_phone, active))
                    ShopSecondaryButton(onClick = { confirmRetirement = true },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy && stockSync.offlineSaleReviews.isEmpty()) {
                        Text(stringResource(R.string.offline_stock_retire_phone))
                    }
                    if (stockSync.offlineSaleReviews.isNotEmpty()) {
                        Text(stringResource(R.string.offline_stock_review_before_retire))
                    }
                }
            }
            ShopSecondaryButton(
                onClick = { showAllocationSettings = !showAllocationSettings },
                enabled = !busy,
            ) {
                Text(stringResource(
                    if (showAllocationSettings) R.string.offline_stock_hide_allocation
                    else R.string.offline_stock_edit_allocation,
                ))
            }
            if (showAllocationSettings) {
                Text(stringResource(R.string.offline_stock_this_phone, deviceDesignationId))
                ShopSecondaryButton(onClick = {
                    val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("phone code", deviceDesignationId))
                }, enabled = !busy) {
                    Text(stringResource(R.string.offline_stock_copy_phone_code))
                }
                ShopSecondaryButton(onClick = { targetDesignation = deviceDesignationId }, enabled = !busy) {
                    Text(stringResource(R.string.offline_stock_use_this_phone))
                }
                ShopTextField(
                    value = targetDesignation,
                    onValueChange = { targetDesignation = it.trim() },
                    label = stringResource(R.string.offline_stock_target_phone),
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    singleLine = true,
                )
                ShopListGroup {
                    activeProducts.forEachIndexed { index, product ->
                        ShopListPanel(ShopListPosition(index, activeProducts.size)) {
                            ShopTextField(
                                value = quantities[product.id].orEmpty(),
                                onValueChange = { value -> if (value.isEmpty() || value.all(Char::isDigit)) quantities[product.id] = value },
                                label = stringResource(R.string.offline_stock_quantity_label, product.title),
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !busy,
                                supporting = stringResource(R.string.offline_stock_on_hand, indianNumber(product.quantity)),
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            )
                        }
                    }
                }
                ShopPrimaryButton(stringResource(R.string.offline_stock_save_allocation),
                    enabled = !busy && shop.products.size <= 450 && targetDesignation.isNotBlank() && activeProducts.all { product ->
                        quantities[product.id]?.toLongOrNull()?.let { it <= product.quantity } == true
                    }) {
                    val values = activeProducts.associate { it.id to requireNotNull(quantities[it.id]?.toLongOrNull()) }
                    val reducesHeldStock = activeProducts.any { product ->
                        (shop.offlineStockAllocations[product.id]?.remaining ?: 0L) > values.getValue(product.id)
                    }
                    if (shop.offlineStockAllocations.values.any {
                            it.remaining > 0 && it.designationId != targetDesignation
                        } || reducesHeldStock || stockSync.pendingOfflineSales > 0
                    ) confirmReplacement = true
                    else onAssignOfflineCheckout(targetDesignation, values, false, {}, {})
                }
            }
        }
    }
    if (confirmRetirement) AlertDialog(
        onDismissRequest = { if (!busy) confirmRetirement = false },
        title = { Text(stringResource(R.string.offline_stock_retire_confirmation_title)) },
        text = { Text(stringResource(R.string.offline_stock_retire_confirmation_help)) },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                confirmRetirement = false
                onRetireOfflineCheckout(true, {}, {})
            }) { Text(stringResource(R.string.offline_stock_retire_confirmation_confirm)) }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = { confirmRetirement = false }) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
    if (confirmReplacement) AlertDialog(
        onDismissRequest = { if (!busy) confirmReplacement = false },
        title = { Text(stringResource(R.string.offline_stock_replace_title)) },
        text = { Text(stringResource(R.string.offline_stock_replace_help)) },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                confirmReplacement = false
                val values = activeProducts.associate { it.id to requireNotNull(quantities[it.id]?.toLongOrNull()) }
                onAssignOfflineCheckout(targetDesignation, values, true, {}, {})
            }) { Text(stringResource(R.string.offline_stock_continue)) }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = { confirmReplacement = false }) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun stockSyncConflictReason(reason: String?): String = stringResource(when (reason) {
    "insufficient-stock" -> R.string.stock_sync_conflict_insufficient_stock
    "stock-count-changed" -> R.string.stock_sync_conflict_stock_count_changed
    "stock-below-offline-allocation" -> R.string.stock_sync_conflict_stock_below_offline_allocation
    "quantity-overflow" -> R.string.stock_sync_conflict_quantity_overflow
    "operation-id-reused" -> R.string.stock_sync_conflict_operation_reused
    "missing-stock-head" -> R.string.stock_sync_conflict_missing_head
    "invalid-stock-head" -> R.string.stock_sync_conflict_invalid_head
    "different-dataset" -> R.string.stock_sync_conflict_different_dataset
    "unknown-operation" -> R.string.stock_sync_conflict_unknown_operation
    "permission-revoked" -> R.string.stock_sync_conflict_permission_revoked
    "invalid-receipt" -> R.string.stock_sync_conflict_invalid_receipt
    "offline-device-unavailable" -> R.string.stock_sync_conflict_offline_device_unavailable
    "product-lifecycle-changed" -> R.string.stock_sync_conflict_product_lifecycle_changed
    "stock-held" -> R.string.stock_sync_conflict_stock_held
    else -> R.string.stock_sync_conflict_remote_changed
})
