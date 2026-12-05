package com.nadim.bikepart.ui.stock

import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Scaffold
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.theme.shopIconVector
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.Screen
import com.nadim.bikepart.ui.allows
import com.nadim.bikepart.ui.components.PhotoLoader
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier

@Composable
internal fun StockRoute(
    shop: ShopSnapshot,
    busy: Boolean,
    stateHolder: SaveableStateHolder,
    session: Int,
    initialHealth: String?,
    initialQuery: String,
    loadPhoto: PhotoLoader,
    onAdd: () -> Unit,
    onOpen: (String) -> Unit,
    onScan: () -> Unit,
    onProductAction: (com.nadim.bikepart.shop.Product, String) -> Unit,
) {
    val showFab = !busy && LocalShopMembership.current.allows(Screen.Create)
    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = { ShopRouteAppBar(title = stringResource(R.string.dest_stock), showBack = false, enabled = !busy) },
        floatingActionButton = {
            if (showFab) {
                ExtendedFloatingActionButton(
                    onClick = onAdd,
                    modifier = Modifier.imePadding(),
                ) {
                    Icon(shopIconVector(R.drawable.ic_add), contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.fab_add_product))
                }
            }
        },
    ) { padding ->
        ShopRouteColumn(contentPadding = padding, bottomSpacing = if (showFab) 72.dp else 0.dp) {
            stateHolder.SaveableStateProvider("stock:$session") {
                StockScreen(
                    shop = shop,
                    onAdd = onAdd,
                    onOpen = onOpen,
                    loadPhoto = loadPhoto,
                    initialHealth = initialHealth,
                    initialQuery = initialQuery,
                    busy = busy,
                    onScan = onScan,
                    onProductAction = onProductAction,
                )
            }
        }
    }
}
