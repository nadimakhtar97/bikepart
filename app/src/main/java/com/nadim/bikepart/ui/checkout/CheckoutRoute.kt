package com.nadim.bikepart.ui.checkout

import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.nadim.bikepart.R
import com.nadim.bikepart.ShopError
import com.nadim.bikepart.shop.Cart
import com.nadim.bikepart.shop.Sale
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.Screen
import com.nadim.bikepart.ui.allows
import com.nadim.bikepart.ui.components.ErrorSnackbar
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier
import com.nadim.bikepart.ui.sales.SaleReceipt

@Composable
internal fun CheckoutRoute(
    shop: ShopSnapshot,
    cart: Cart?,
    sale: Sale?,
    busy: Boolean,
    error: ShopError?,
    onChange: () -> Unit,
    onComplete: (Cart, String, String?) -> Unit,
    onOpenSales: () -> Unit,
    allowReceiptShare: Boolean = true,
) {
    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = { ShopRouteAppBar(title = stringResource(R.string.title_cash_checkout), showBack = true, enabled = !busy) },
    ) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            when {
                sale != null -> SaleReceipt(sale, LocalShopMembership.current.allows(Screen.Sales), onOpenSales)
                cart != null -> CashCheckout(
                    shop, cart, busy, error, onChange,
                    allowReceiptShare = allowReceiptShare,
                    complete = { cash, consent -> onComplete(cart, cash, consent) },
                )

                else -> ErrorSnackbar(stringResource(R.string.cart_unavailable), blocking = true)
            }
        }
    }
}
