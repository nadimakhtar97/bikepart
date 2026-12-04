package com.nadim.bikepart.ui

import com.nadim.bikepart.R
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.Composable
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.key
import com.nadim.bikepart.SalesReadSession
import com.nadim.bikepart.ShopError
import com.nadim.bikepart.shop.CorrectionKind
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.SellingPriceSyncStatus

@Composable
internal fun ProductDetailRoute(
    shop: ShopSnapshot,
    product: Product?,
    salesSession: SalesReadSession?,
    busy: Boolean,
    error: ShopError?,
    loadPhoto: PhotoLoader,
    sellingPriceStatus: SellingPriceSyncStatus?,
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
) {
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
                    onReceive = onReceive,
                    onLabels = onLabels,
                )
                if (!product.archived && LocalShopMembership.current.allows(Screen.Edit)) {
                    ThresholdForm(product, busy, error, onChange = onChange, save = onThresholdSave)
                }
                if (salesSession != null) key(salesSession, product.id) { SaleStockHistory(salesSession, product.id) }
                if (LocalShopMembership.current?.role == com.nadim.bikepart.sync.ShopRole.Admin) ArrivalHistory(shop.arrivals.filter { it.productId == product.id })
            }
        }
    }
}
