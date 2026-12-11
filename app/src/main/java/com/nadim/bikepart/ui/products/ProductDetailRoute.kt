package com.nadim.bikepart.ui.products

import com.nadim.bikepart.shop.availableForSelection
import com.nadim.bikepart.R
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material3.Scaffold
import com.nadim.bikepart.SalesReadSession
import com.nadim.bikepart.ShopError
import com.nadim.bikepart.StockHistoryReader
import com.nadim.bikepart.shop.CorrectionKind
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.SellingPriceSyncStatus
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.Screen
import com.nadim.bikepart.ui.allows
import com.nadim.bikepart.ui.components.PhotoLoader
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
    sellingPriceStatus: SellingPriceSyncStatus?,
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
        topBar = { ShopRouteAppBar(title = stringResource(R.string.title_product_details), showBack = true, enabled = !busy) },
    ) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            if (product != null) {
                ProductDetails(
                    shop = shop,
                    product = product,
                    sellingPriceStatus = sellingPriceStatus,
                    onEdit = onEdit,
                    onManage = onManageFields,
                    loadPhoto = loadPhoto,
                    busy = busy,
                    onCopy = onCopy,
                    onTemplate = onMakeTemplate,
                    onCorrection = onCorrection,
                    onArchive = onArchive,
                    onDelete = onDelete,
                    onRestore = onRestore,
                    onReceive = onReceive,
                    onLabels = onLabels,
                    correctionHistory = {
                        if (membership?.role == ShopRole.Admin && generation != null) {
                            key(membership, generation, shop.datasetId, product.id) {
                                PagedStockHistory(
                                    observe = { stockHistory.corrections(product.id, it) },
                                    title = R.string.correction_history,
                                    newerLabel = R.string.correction_history_newer,
                                    olderLabel = R.string.correction_history_older,
                                    rows = { CorrectionHistory(it) },
                                )
                            }
                        }
                    },
                )
                if (product.availableForSelection && LocalShopMembership.current.allows(Screen.Edit)) {
                    ThresholdForm(product, busy, error, onChange = onChange, save = onThresholdSave)
                }
                if (salesSession != null) key(salesSession, product.id) { SaleStockHistory(salesSession, product.id) }
                if (membership?.role == ShopRole.Admin && generation != null) {
                    key(membership, generation, shop.datasetId, product.id) {
                        PagedStockHistory(
                            observe = { stockHistory.arrivals(product.id, it) },
                            title = R.string.arrival_history,
                            newerLabel = R.string.arrival_history_newer,
                            olderLabel = R.string.arrival_history_older,
                            rows = { ArrivalHistory(it) },
                        )
                    }
                }
            }
        }
    }
}
