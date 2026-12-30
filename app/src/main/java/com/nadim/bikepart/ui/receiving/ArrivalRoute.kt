package com.nadim.bikepart.ui.receiving

import com.nadim.bikepart.shop.availableForSelection
import com.nadim.bikepart.R
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.material3.Scaffold
import com.nadim.bikepart.ShopError
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.sync.PrimaryStockNotice
import com.nadim.bikepart.ui.stock.PrimaryStockRequestNotice
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier

@Composable
internal fun ArrivalRoute(
    product: Product?,
    operationId: String,
    busy: Boolean,
    error: ShopError?,
    onChange: () -> Unit,
    save: (String, String, String?) -> Unit,
    primaryMode: Boolean = false,
    request: PrimaryStockNotice? = null,
    canCancelRequest: Boolean = false,
    onCancelRequest: () -> Unit = {},
) {
    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = { ShopRouteAppBar(title = stringResource(R.string.title_receive_stock), showBack = true, enabled = !busy) },
    ) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            if (primaryMode && request != null) PrimaryStockRequestNotice(request, busy, canCancelRequest, onCancelRequest)
            else if (product != null && product.availableForSelection) key(operationId) {
                StockArrivalForm(product, busy, error, onChange = onChange, save = save, primaryMode = primaryMode)
            }
        }
    }
}
