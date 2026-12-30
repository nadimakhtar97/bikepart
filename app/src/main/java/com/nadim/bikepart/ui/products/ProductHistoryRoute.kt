package com.nadim.bikepart.ui.products

import androidx.annotation.StringRes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nadim.bikepart.R
import com.nadim.bikepart.SalesReadSession
import com.nadim.bikepart.StockHistoryReader
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.ProductHistoryKind
import com.nadim.bikepart.ui.Screen
import com.nadim.bikepart.ui.allows
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier
import com.nadim.bikepart.ui.corrections.CorrectionHistory
import com.nadim.bikepart.ui.receiving.ArrivalHistory
import com.nadim.bikepart.ui.sales.SaleStockHistory

@get:StringRes
internal val ProductHistoryKind.menuLabel: Int get() = when (this) {
    ProductHistoryKind.Corrections -> R.string.correction_history
    ProductHistoryKind.Arrivals -> R.string.arrival_history
    ProductHistoryKind.Sales -> R.string.sale_stock_history
}

@get:StringRes
private val ProductHistoryKind.title: Int get() = when (this) {
    ProductHistoryKind.Corrections -> R.string.product_history_corrections_title
    ProductHistoryKind.Arrivals -> R.string.product_history_arrivals_title
    ProductHistoryKind.Sales -> R.string.product_history_sales_title
}

/** Each route owns just one read-only history. Bind page state to the current account,
 * open database and product, so switching account or restoring storage cannot reuse old rows. */
@Composable
internal fun ProductHistoryRoute(
    shop: ShopSnapshot,
    route: Screen.ProductHistory,
    salesSession: SalesReadSession?,
    stockHistory: StockHistoryReader,
) {
    val membership = LocalShopMembership.current
    val generation by stockHistory.shopGeneration.collectAsStateWithLifecycle()
    val product = shop.products.singleOrNull { it.id == route.productId }
    Scaffold(modifier = ShopRouteScaffoldModifier, topBar = {
        ShopRouteAppBar(stringResource(route.kind.title), showBack = true)
    }) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            when {
                !membership.allows(route) -> Text(stringResource(R.string.product_history_unavailable))
                product == null -> Text(stringResource(R.string.product_unavailable))
                else -> {
                    Text(product.title, style = MaterialTheme.typography.titleLarge)
                    when (route.kind) {
                        ProductHistoryKind.Corrections, ProductHistoryKind.Arrivals -> {
                            if (generation == null) Text(stringResource(R.string.product_history_loading))
                            else key(membership, generation, shop.datasetId, route) {
                                when (route.kind) {
                                    ProductHistoryKind.Corrections -> PagedStockHistory(
                                        observe = { stockHistory.corrections(route.productId, it) },
                                        newerLabel = R.string.correction_history_newer,
                                        olderLabel = R.string.correction_history_older,
                                        rows = { CorrectionHistory(it) },
                                    )
                                    ProductHistoryKind.Arrivals -> PagedStockHistory(
                                        observe = { stockHistory.arrivals(route.productId, it) },
                                        newerLabel = R.string.arrival_history_newer,
                                        olderLabel = R.string.arrival_history_older,
                                        rows = { ArrivalHistory(it) },
                                    )
                                    ProductHistoryKind.Sales -> Unit // handled separately below
                                }
                            }
                        }
                        ProductHistoryKind.Sales -> if (salesSession != null && salesSession.member == membership) {
                            key(salesSession, shop.datasetId, route) { SaleStockHistory(salesSession, route.productId) }
                        } else Text(stringResource(R.string.product_history_loading))
                    }
                }
            }
        }
    }
}
