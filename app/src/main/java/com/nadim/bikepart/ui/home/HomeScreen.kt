package com.nadim.bikepart.ui.home

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.*
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.Screen
import com.nadim.bikepart.ui.allows
import com.nadim.bikepart.ui.components.ShopActionTile
import com.nadim.bikepart.ui.components.ShopEmptyState
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopListRow
import com.nadim.bikepart.ui.components.ShopPageHeader
import com.nadim.bikepart.ui.components.ShopSectionHeader
import com.nadim.bikepart.ui.components.ShopStatCard
import com.nadim.bikepart.ui.components.ShopStatusChip
import com.nadim.bikepart.ui.components.ShopStatusIconTile
import com.nadim.bikepart.ui.components.ShopStatusTone
import com.nadim.bikepart.ui.components.ShopTileGrid


@Composable
internal fun HomeScreen(shop: ShopSnapshot, recentSales: List<SaleListEntry>, onAdd: () -> Unit, onStock: (StockHealth?) -> Unit, onNewSale: () -> Unit,
    onCarts: () -> Unit, onReceive: () -> Unit, onSales: () -> Unit, onSale: (String) -> Unit, busy: Boolean) {
    val activeProducts = shop.products.filter { it.availableForSelection }
    val lowStock = activeProducts.count { it.stockHealth == StockHealth.LowStock }
    val outOfStock = activeProducts.count { it.stockHealth == StockHealth.OutOfStock }
//    ShopPageHeader(stringResource(R.string.home_header), "Work offline. Your stock stays on this phone.")
    val access = LocalShopMembership.current
    val quickRoutes = listOf(Screen.Carts, Screen.Create, Screen.ReceiveProducts, Screen.Sales)
    if (quickRoutes.any { access.allows(it) }) {
        ShopSectionHeader(stringResource(R.string.home_quick_actions))
        ShopTileGrid { tile ->
            if (access.allows(Screen.Carts)) ShopActionTile(stringResource(R.string.home_new_sale), R.drawable.ic_cart, tile, enabled = !busy, primary = true, onClick = onNewSale)
            if (access.allows(Screen.Create)) ShopActionTile(stringResource(R.string.home_add_product), R.drawable.ic_add, tile, enabled = !busy, onClick = onAdd)
            if (access.allows(Screen.ReceiveProducts)) ShopActionTile(stringResource(R.string.product_receive_stock), R.drawable.ic_inventory, tile, enabled = !busy, onClick = onReceive)
            if (access.allows(Screen.Sales)) ShopActionTile(stringResource(R.string.more_sales_history), R.drawable.ic_receipt, tile, enabled = !busy, onClick = onSales)
        }
    }
    ShopSectionHeader(stringResource(R.string.home_shop_overview))
    ShopTileGrid { tile ->
        if (access.allows(Screen.Carts)) ShopStatCard(stringResource(R.string.cart_list_header), shop.carts.size.toString(), R.drawable.ic_pending,
            modifier = tile, enabled = !busy, onClick = onCarts)
        ShopStatCard(stringResource(R.string.home_active_products), activeProducts.size.toString(), R.drawable.ic_inventory,
            modifier = tile, enabled = !busy, onClick = { onStock(null) })
    }
    if (activeProducts.isEmpty()) {
        if (shop.products.isEmpty()) ShopEmptyState(stringResource(R.string.home_empty_title),
            stringResource(R.string.home_empty_desc), R.drawable.ic_stock)
        else ShopEmptyState(stringResource(R.string.home_no_active_title), stringResource(R.string.product_lifecycle_no_active_desc), R.drawable.ic_stock)
    }
    if (activeProducts.isNotEmpty()) {
        ShopSectionHeader(stringResource(R.string.home_stock_attention),
            supporting = if (lowStock + outOfStock == 0) stringResource(R.string.home_nothing_needs_attention) else stringResource(R.string.home_counts_at_threshold))
        ShopListGroup {
            ShopListRow(pluralStringResource(R.plurals.low_stock_product_count, lowStock, lowStock),
                supporting = stringResource(R.string.home_low_stock_supporting),
                position = ShopListPosition(0, 2),
                leading = { ShopStatusIconTile(R.drawable.ic_warning, ShopStatusTone.Warning) },
                onClick = { onStock(StockHealth.LowStock) })
            ShopListRow(pluralStringResource(R.plurals.out_of_stock_product_count, outOfStock, outOfStock),
                supporting = stringResource(R.string.home_out_of_stock_supporting),
                position = ShopListPosition(1, 2),
                leading = { ShopStatusIconTile(R.drawable.ic_no_stock, ShopStatusTone.Danger) },
                onClick = { onStock(StockHealth.OutOfStock) })
        }
    }
    if (!access.allows(Screen.Sales)) return
    ShopSectionHeader(stringResource(R.string.home_recent_sales), actionLabel = if (recentSales.isNotEmpty()) stringResource(R.string.home_view_all) else null, onAction = onSales)
    if (recentSales.isEmpty()) Text(stringResource(R.string.home_no_recent_sales), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    else ShopListGroup {
        recentSales.forEachIndexed { index, sale ->
            ShopListRow(stringResource(R.string.sale_number, sale.cartNumber),
                position = ShopListPosition(index, recentSales.size),
                supporting = listOfNotNull(sale.customer.ifBlank { null }, androidx.compose.ui.res.pluralStringResource(R.plurals.product_lines, sale.lineCount, sale.lineCount)).joinToString(" · "),
                meta = stringResource(R.string.rupee_amount, indianNumber(sale.totalRupees)), status = { ShopStatusChip(stringResource(R.string.shared_paid), ShopStatusTone.Success) },
                actionLabel = stringResource(R.string.open_receipt_cart, sale.cartNumber), onClick = { onSale(sale.cartId) })
        }
    }
}
