package com.nadim.bikepart.ui


import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.microsoft.fluentui.compose.Scaffold
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.Sale

@Composable
internal fun ReceiptRoute(sale: Sale?, showSales: Boolean = true, onOpenSales: () -> Unit) {
    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = { ShopRouteAppBar(title = stringResource(R.string.title_receipt), showBack = true) },
    ) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            if (sale != null) {
                SaleReceipt(sale, showSales, onOpenSales)
            } else {
                ErrorSnackbar(stringResource(R.string.receipt_unavailable), blocking = true)
            }
        }
    }
}
