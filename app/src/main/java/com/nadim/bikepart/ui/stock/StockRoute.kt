package com.nadim.bikepart.ui.stock

import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.ui.platform.LocalDensity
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

@OptIn(ExperimentalMaterial3Api::class)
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
    // A raised extended FAB covers the empty result and product actions above the keyboard.
    val keyboardOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val showFab = !keyboardOpen && !busy && LocalShopMembership.current.allows(Screen.Create)
    val scroll = rememberScrollState()
    val barState = rememberTopAppBarState()
    val bar = TopAppBarDefaults.enterAlwaysScrollBehavior(
        state = barState,
        // Filtering or collapsing can remove the last scrollable pixels. Still allow a pull to reveal the title.
        canScroll = { barState.heightOffset < 0f || scroll.canScrollForward || scroll.canScrollBackward },
    )
    Scaffold(
        modifier = ShopRouteScaffoldModifier.nestedScroll(bar.nestedScrollConnection),
        topBar = { ShopRouteAppBar(title = stringResource(R.string.dest_stock), showBack = false, enabled = !busy, scrollBehavior = bar) },
        floatingActionButton = {
            if (showFab) {
                ExtendedFloatingActionButton(
                    onClick = onAdd,
                ) {
                    Icon(shopIconVector(R.drawable.ic_add), contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.fab_add_product))
                }
            }
        },
    ) { padding ->
        ShopRouteColumn(scrollState = scroll, contentPadding = padding, bottomSpacing = if (showFab) 72.dp else 0.dp) {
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
