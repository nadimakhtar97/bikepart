package com.nadim.bikepart.ui.carts

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import com.nadim.bikepart.ui.components.ShopChoiceChip
import com.nadim.bikepart.ui.theme.ShopSpacing
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier
import com.nadim.bikepart.ui.theme.shopIconVector

@Composable
internal fun CartsRoute(
    shop: ShopSnapshot,
    busy: Boolean,
    onNewCart: () -> Unit,
    onOpenCart: (String) -> Unit,
    onDeleteCarts: (Map<String, Long>) -> Unit,
    onCompleted: (() -> Unit)? = null,
) {
    val ids = shop.carts.map { it.id }
    var selection by rememberSaveable(shop.datasetId, ids) { mutableStateOf<Set<String>?>(null) }
    val showFab = !busy && selection == null
    BackHandler(enabled = selection != null) { selection = null }
    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = { ShopRouteAppBar(title = stringResource(R.string.dest_carts), showBack = false, enabled = !busy) },
        floatingActionButton = {
            if (showFab) {
                ExtendedFloatingActionButton(
                    onClick = onNewCart,
                    modifier = Modifier.imePadding(),
                ) {
                    Icon(shopIconVector(R.drawable.ic_add), contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.fab_new_sale))
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding)) {
            selection?.let { selected ->
                CartSelectionActions(
                    selected = selected,
                    carts = shop.carts,
                    busy = busy,
                    onSelect = { selection = it },
                    onDelete = onDeleteCarts,
                )
            }
            ShopRouteColumn(bottomSpacing = if (showFab) 72.dp else 0.dp) {
                if (selection == null && onCompleted != null) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                        ShopChoiceChip(stringResource(R.string.cart_list_header), selected = true, onClick = {})
                        ShopChoiceChip(stringResource(R.string.sales_completed), selected = false, onClick = onCompleted)
                    }
                }
                CartList(shop, busy, onOpenCart, selection, onSelect = { selection = it }, onDelete = onDeleteCarts)
            }
        }
    }
}
