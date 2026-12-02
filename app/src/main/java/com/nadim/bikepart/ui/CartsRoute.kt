package com.nadim.bikepart.ui

import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.imePadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.microsoft.fluentui.compose.Scaffold
import com.microsoft.fluentui.theme.token.controlTokens.FABSize
import com.microsoft.fluentui.theme.token.controlTokens.FABState
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.theme.shopIconVector
import com.microsoft.fluentui.tokenized.controls.FloatingActionButton as FluentFloatingActionButton

@Composable
internal fun CartsRoute(
    shop: ShopSnapshot,
    busy: Boolean,
    onNewCart: () -> Unit,
    onOpenCart: (String) -> Unit,
    onDeleteCarts: (Map<String, Long>) -> Unit,
) {
    var selectionMode by rememberSaveable { mutableStateOf(false) }
    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = { ShopRouteAppBar(title = stringResource(R.string.dest_carts), showBack = false, enabled = !busy) },
        floatingActionButton = {
            if (!busy && !selectionMode) {
                FluentFloatingActionButton(
                    onClick = onNewCart,
                    state = FABState.Expanded,
                    size = FABSize.Large,
                    icon = shopIconVector(R.drawable.ic_add),
                    text = stringResource(R.string.fab_new_sale),
                    modifier = Modifier.imePadding(),
                )
            }
        },
    ) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            CartList(
                shop,
                busy,
                onOpenCart,
                onDeleteCarts,
                onSelectionModeChanged = { selectionMode = it })
        }
    }
}
