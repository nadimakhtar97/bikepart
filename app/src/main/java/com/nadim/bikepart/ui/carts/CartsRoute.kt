package com.nadim.bikepart.ui.carts

import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Scaffold
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.theme.shopIconVector
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier

@Composable
internal fun CartsRoute(
    shop: ShopSnapshot,
    busy: Boolean,
    onNewCart: () -> Unit,
    onOpenCart: (String) -> Unit,
    onDeleteCarts: (Map<String, Long>) -> Unit,
) {
    var selectionMode by rememberSaveable { mutableStateOf(false) }
    val showFab = !busy && !selectionMode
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
        ShopRouteColumn(contentPadding = padding, bottomSpacing = if (showFab) 72.dp else 0.dp) {
            CartList(
                shop,
                busy,
                onOpenCart,
                onDeleteCarts,
                onSelectionModeChanged = { selectionMode = it })
        }
    }
}
