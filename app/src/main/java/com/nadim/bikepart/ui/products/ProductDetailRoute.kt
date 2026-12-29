package com.nadim.bikepart.ui.products

import com.nadim.bikepart.shop.availableForSelection
import com.nadim.bikepart.BuildConfig
import com.nadim.bikepart.R
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material3.Scaffold
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import com.nadim.bikepart.ui.theme.ShopSpacing
import androidx.compose.ui.Modifier
import com.nadim.bikepart.SalesReadSession
import com.nadim.bikepart.ShopError
import com.nadim.bikepart.StockHistoryReader
import com.nadim.bikepart.shop.CorrectionKind
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.Screen
import com.nadim.bikepart.ui.allows
import com.nadim.bikepart.ui.components.PhotoLoader
import com.nadim.bikepart.ui.components.ShopMenuAction
import com.nadim.bikepart.ui.components.ShopOverflowMenu
import com.nadim.bikepart.ui.components.ShopSectionHeader
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier
import com.nadim.bikepart.ui.corrections.CorrectionHistory
import com.nadim.bikepart.ui.receiving.ArrivalHistory
import com.nadim.bikepart.ui.sales.SaleStockHistory

@Composable
internal fun ProductDetailRoute(
    shop: ShopSnapshot,
    product: Product?,
    salesSession: SalesReadSession?,
    busy: Boolean,
    error: ShopError?,
    loadPhoto: PhotoLoader,
    stockHistory: StockHistoryReader,
    onEdit: () -> Unit,
    onManageFields: () -> Unit,
    onCopy: () -> Unit,
    onMakeTemplate: () -> Unit,
    onCorrection: (CorrectionKind) -> Unit,
    onArchive: () -> Unit,
    onReceive: () -> Unit,
    onLabels: () -> Unit,
    onChange: () -> Unit,
    onThresholdSave: (String) -> Unit,
    onDelete: () -> Unit = {},
    onRestore: () -> Unit = {},
    lifecycleRequest: com.nadim.bikepart.sync.PrimaryStockNotice? = null,
    canCancelLifecycleRequest: Boolean = false,
    onCancelLifecycleRequest: () -> Unit = {},
) {
    val lifecyclePending = lifecycleRequest?.state in setOf("unsent", "submit-pending", "pending", "claimed")
    val membership = LocalShopMembership.current
    val generation by stockHistory.shopGeneration.collectAsStateWithLifecycle()
    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = {
            ShopRouteAppBar(
                title = stringResource(R.string.title_product_details),
                showBack = true,
                enabled = !busy,
                actions = {
                    ProductDetailActions(product, busy || lifecyclePending, onEdit, onManageFields, onCopy, onMakeTemplate,
                        onArchive, onDelete, onRestore)
                },
            )
        },
    ) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            lifecycleRequest?.let {
                com.nadim.bikepart.ui.stock.PrimaryStockRequestNotice(it, busy, canCancelLifecycleRequest, onCancelLifecycleRequest)
            }
            if (product != null) {
                ProductDetails(
                    shop = shop,
                    product = product,
                    loadPhoto = loadPhoto,
                    busy = busy || lifecyclePending,
                    onCorrection = onCorrection,
                    onReceive = onReceive,
                    onLabels = onLabels,
                    threshold = {
                        if (product.availableForSelection && membership.allows(Screen.Edit)) {
                            ThresholdForm(product, busy, error, onChange = onChange, save = onThresholdSave)
                        }
                    },
                    history = {
                        val canReviewStock = membership?.role == ShopRole.Admin && generation != null
                        val canReviewSales = salesSession != null && membership.allows(Screen.Sales) &&
                            salesSession.member == membership
                        if (canReviewStock || canReviewSales) {
                            ShopSectionHeader(stringResource(R.string.product_history_section))
                            Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                                if (canReviewStock) key(membership, generation, shop.datasetId, product.id) {
                                    PagedStockHistory(
                                        observe = { stockHistory.corrections(product.id, it) },
                                        title = R.string.correction_history,
                                        newerLabel = R.string.correction_history_newer,
                                        olderLabel = R.string.correction_history_older,
                                        rows = { CorrectionHistory(it) },
                                    )
                                    PagedStockHistory(
                                        observe = { stockHistory.arrivals(product.id, it) },
                                        title = R.string.arrival_history,
                                        newerLabel = R.string.arrival_history_newer,
                                        olderLabel = R.string.arrival_history_older,
                                        rows = { ArrivalHistory(it) },
                                    )
                                }
                                if (canReviewSales) key(salesSession, product.id) {
                                    SaleStockHistory(requireNotNull(salesSession), product.id)
                                }
                            }
                        }
                    },
                )
            }
        }
    }
}

private enum class ProductLifecycleAction { Archive, Delete, Restore }

/** All product management is in one menu; lifecycle writes happen only after an explicit confirmation.
 *  Product identity, role and lifecycle changes invalidate an open menu or dialog. The owning model
 *  still rechecks current permission, stock and drafts transactionally when a confirmed action runs.
 */
@Composable
internal fun ProductDetailActions(
    product: Product?, busy: Boolean, onEdit: () -> Unit,
    onManageFields: () -> Unit = {}, onCopy: () -> Unit = {}, onMakeTemplate: () -> Unit = {},
    onArchive: () -> Unit = {}, onDelete: () -> Unit = {}, onRestore: () -> Unit = {},
) {
    if (product == null) return
    val membership = LocalShopMembership.current
    val canEdit = product.availableForSelection && membership.allows(Screen.Edit)
    val canRestore = product.deleted && membership?.role == ShopRole.Admin
    if (!canEdit && !canRestore) return
    key(product.id, membership, product.archived, product.deleted) {
        var pending by rememberSaveable { mutableStateOf<ProductLifecycleAction?>(null) }
        ShopOverflowMenu(
            label = stringResource(R.string.product_more_actions),
            actions = buildList {
                if (canEdit) {
                    add(ShopMenuAction(stringResource(R.string.product_edit_details), R.drawable.ic_edit, onClick = onEdit))
                    add(ShopMenuAction(stringResource(R.string.scanner_copy_catalog), R.drawable.ic_add, onClick = onCopy))
                    if (BuildConfig.PRODUCT_TEMPLATES_ENABLED) add(ShopMenuAction(stringResource(R.string.product_create_template), R.drawable.ic_template, onClick = onMakeTemplate))
                    add(ShopMenuAction(stringResource(R.string.product_manage_fields), R.drawable.ic_settings, onClick = onManageFields))
                    add(ShopMenuAction(stringResource(R.string.product_archive_btn), R.drawable.ic_archive, dividerBefore = true) { pending = ProductLifecycleAction.Archive })
                    add(ShopMenuAction(stringResource(R.string.product_lifecycle_delete), R.drawable.ic_delete, destructive = true) { pending = ProductLifecycleAction.Delete })
                }
                if (canRestore) add(ShopMenuAction(stringResource(R.string.product_lifecycle_restore), R.drawable.ic_check) { pending = ProductLifecycleAction.Restore })
            },
            enabled = !busy, wrapText = true,
        )
        pending?.let { action ->
            val permitted = if (action == ProductLifecycleAction.Restore) canRestore else canEdit
            if (permitted) {
                val (title, message, label) = when (action) {
                    ProductLifecycleAction.Archive -> Triple(R.string.product_archive_confirm, R.string.product_archive_desc, R.string.product_archive_btn)
                    ProductLifecycleAction.Delete -> Triple(R.string.product_lifecycle_delete_confirm, R.string.product_lifecycle_delete_desc, R.string.product_lifecycle_delete)
                    ProductLifecycleAction.Restore -> Triple(R.string.product_restore_confirm, R.string.product_restore_desc, R.string.product_lifecycle_restore)
                }
                AlertDialog(
                    onDismissRequest = { if (!busy) pending = null },
                    title = { Text(stringResource(title)) },
                    text = { Text(stringResource(message), modifier = Modifier.verticalScroll(rememberScrollState())) },
                    confirmButton = {
                        TextButton(onClick = {
                            pending = null
                            when (action) {
                                ProductLifecycleAction.Archive -> onArchive()
                                ProductLifecycleAction.Delete -> onDelete()
                                ProductLifecycleAction.Restore -> onRestore()
                            }
                        }, enabled = !busy,
                            modifier = Modifier.heightIn(min = ShopSpacing.touchTarget),
                            colors = if (action == ProductLifecycleAction.Delete) ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error) else ButtonDefaults.textButtonColors()) {
                            Text(stringResource(label))
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { pending = null }, enabled = !busy, modifier = Modifier.heightIn(min = ShopSpacing.touchTarget)) {
                            Text(stringResource(R.string.cancel))
                        }
                    },
                )
            }
        }
    }
}
