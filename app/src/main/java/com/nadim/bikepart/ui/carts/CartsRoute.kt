package com.nadim.bikepart.ui.carts

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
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
    completedContent: (@Composable () -> Unit)? = null,
) {
    val ids = shop.carts.map { it.id }
    var selection by rememberSaveable(shop.datasetId, ids) { mutableStateOf<Set<String>?>(null) }
    var completed by rememberSaveable(shop.datasetId, completedContent != null) { mutableStateOf(false) }
    val showCompleted = completedContent != null && completed && selection == null
    val showFab = !busy && selection == null && !showCompleted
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
        Column(Modifier.padding(padding).consumeWindowInsets(padding)) {
            if (completedContent != null) {
                // Keep search and dates without collecting receipt data on Drafts.
                val history = rememberSaveableStateHolder()
                if (selection == null) {
                    PrimaryTabRow(selectedTabIndex = if (showCompleted) 1 else 0) {
                        Tab(
                            selected = !showCompleted,
                            enabled = !busy,
                            onClick = { completed = false },
                            text = { Text(stringResource(R.string.cart_list_header)) },
                        )
                        Tab(
                            selected = showCompleted,
                            enabled = !busy,
                            onClick = { completed = true },
                            text = { Text(stringResource(R.string.sales_completed)) },
                        )
                    }
                }
                if (showCompleted) {
                    history.SaveableStateProvider("history", completedContent)
                    return@Column
                }
            }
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
                CartList(shop, busy, onOpenCart, selection, onSelect = { selection = it }, onDelete = onDeleteCarts)
            }
        }
    }
}
