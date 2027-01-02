package com.nadim.bikepart.ui.stock

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.availableForSelection
import com.nadim.bikepart.ui.components.PhotoLoader
import com.nadim.bikepart.ui.components.ShopEmptyState
import com.nadim.bikepart.ui.components.ShopRouteLazyColumn

@Composable
internal fun StockScreen(
    shop: ShopSnapshot,
    scroll: LazyListState,
    contentPadding: PaddingValues,
    bottomSpacing: Dp,
    onOpen: (String) -> Unit,
    loadPhoto: PhotoLoader,
    initialHealth: String? = null,
    busy: Boolean = false,
    onScan: () -> Unit = {},
    onProductAction: (Product, String) -> Unit = { _, _ -> },
    initialQuery: String = "",
) {
    if (shop.products.none { it.availableForSelection }) {
        ShopRouteLazyColumn(scroll, contentPadding, bottomSpacing) {
            item(key = "stock-empty") {
                if (shop.products.isEmpty()) {
                    ShopEmptyState(stringResource(R.string.stock_no_products_title), stringResource(R.string.stock_no_products_desc), R.drawable.ic_stock)
                } else {
                    ShopEmptyState(stringResource(R.string.home_no_active_title), stringResource(R.string.product_lifecycle_no_active_desc), R.drawable.ic_stock)
                }
            }
        }
    } else {
        StockSearch(shop, initialHealth, loadPhoto, onOpen, busy, onScan, onProductAction, initialQuery, scroll, contentPadding, bottomSpacing)
    }
}
