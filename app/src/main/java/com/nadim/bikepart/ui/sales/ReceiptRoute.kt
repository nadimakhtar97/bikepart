package com.nadim.bikepart.ui.sales

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.res.stringResource
import androidx.compose.material3.Scaffold
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.Sale
import com.nadim.bikepart.ui.components.ErrorSnackbar
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier

@Composable
internal fun ReceiptRoute(sale: Sale?, showSales: Boolean = true, allowShare: Boolean = false,
    canShareNow: () -> Boolean = { false }, onOpenSales: () -> Unit) {
    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = { ShopRouteAppBar(title = stringResource(R.string.title_receipt), showBack = true) },
    ) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            if (sale != null) {
                SaleReceipt(sale, showSales, onOpenSales)
                if (allowShare) key(sale.id) { ReceiptShareActions(sale, canShareNow = canShareNow) }
            } else {
                ErrorSnackbar(stringResource(R.string.receipt_unavailable), blocking = true)
            }
        }
    }
}
