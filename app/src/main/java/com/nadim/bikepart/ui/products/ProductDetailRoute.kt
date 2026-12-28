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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import com.nadim.bikepart.ui.theme.ShopSpacing
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import com.nadim.bikepart.ui.theme.shopIconPainter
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
) {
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
                    ProductEditAction(product, busy, onEdit)
                    if (product?.availableForSelection == true && membership.allows(Screen.Edit)) key(product.id, membership) {
                        ShopOverflowMenu(
                            label = stringResource(R.string.product_more_actions),
                            actions = buildList {
                                add(ShopMenuAction(stringResource(R.string.scanner_copy_catalog), R.drawable.ic_add, onClick = onCopy))
                                if (BuildConfig.PRODUCT_TEMPLATES_ENABLED) add(ShopMenuAction(stringResource(R.string.product_create_template), R.drawable.ic_template, onClick = onMakeTemplate))
                                add(ShopMenuAction(stringResource(R.string.product_manage_fields), R.drawable.ic_settings, onClick = onManageFields))
                            },
                            enabled = !busy, wrapText = true,
                        )
                    }
                },
            )
        },
    ) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            if (product != null) {
                ProductDetails(
                    shop = shop,
                    product = product,
                    loadPhoto = loadPhoto,
                    busy = busy,
                    onCorrection = onCorrection,
                    onArchive = onArchive,
                    onDelete = onDelete,
                    onRestore = onRestore,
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

@Composable
internal fun ProductEditAction(product: Product?, busy: Boolean, onEdit: () -> Unit) {
    if (product?.availableForSelection != true || !LocalShopMembership.current.allows(Screen.Edit)) return
    val label = AnnotatedString(stringResource(R.string.product_edit_details))
    IconButton(
        onClick = onEdit,
        enabled = !busy,
        modifier = Modifier.size(ShopSpacing.touchTarget).semantics { text = label },
    ) {
        Icon(shopIconPainter(R.drawable.ic_edit), contentDescription = null)
    }
}
