package com.nadim.bikepart.ui.carts

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.rememberShopLocalBackPreview
import com.nadim.bikepart.ui.shopBackPreview
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier
import com.nadim.bikepart.ui.theme.shopIconVector
import kotlinx.coroutines.launch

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
    val canReadHistory = completedContent != null
    // A new dataset or permission change resets the pager to Drafts. Unauthorized users have no second page.
    val pager = key(shop.datasetId, canReadHistory) {
        rememberPagerState(pageCount = { if (canReadHistory) 2 else 1 })
    }
    val pageScope = rememberCoroutineScope()
    val showCompleted = canReadHistory && pager.currentPage == 1
    val reserveDraftFabSpace = !busy && selection == null
    val showFab = reserveDraftFabSpace && !showCompleted && !pager.isScrollInProgress
    LaunchedEffect(selection != null, pager) {
        if (selection != null && pager.currentPage != 0) pager.scrollToPage(0)
    }
    val selectionPreview = rememberShopLocalBackPreview(enabled = selection != null, onBack = { selection = null })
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
            if (canReadHistory && selection == null) {
                PrimaryTabRow(selectedTabIndex = if (showCompleted) 1 else 0) {
                    Tab(
                        selected = !showCompleted,
                        enabled = !busy,
                        onClick = { pageScope.launch { pager.animateScrollToPage(0) } },
                        text = { Text(stringResource(R.string.cart_list_header)) },
                    )
                    Tab(
                        selected = showCompleted,
                        enabled = !busy,
                        onClick = { pageScope.launch { pager.animateScrollToPage(1) } },
                        text = { Text(stringResource(R.string.sales_completed)) },
                    )
                }
            }
            // Preserve receipt search/filter/scroll state across tab changes. Only a permitted
            // history page is present; do not collect receipt data on settled Drafts even if\n            // the pager keeps an adjacent page prefetched.
            val history = key(shop.datasetId, canReadHistory) { rememberSaveableStateHolder() }
            HorizontalPager(
                state = pager,
                userScrollEnabled = canReadHistory && !busy && selection == null,
                modifier = Modifier.weight(1f).testTag("sales-pages"),
            ) { page ->
                if (page == 1 && completedContent != null && (showCompleted || pager.isScrollInProgress)) {
                    history.SaveableStateProvider("history", completedContent)
                } else if (page == 0) {
                    Column {
                        selection?.let { selected ->
                            Box(Modifier.shopBackPreview(selectionPreview)) {
                                CartSelectionActions(
                                    selected = selected,
                                    carts = shop.carts,
                                    busy = busy,
                                    onSelect = { selection = it },
                                    onDelete = onDeleteCarts,
                                )
                            }
                        }
                        ShopRouteColumn(bottomSpacing = if (reserveDraftFabSpace) 72.dp else 0.dp) {
                            CartList(shop, busy, onOpenCart, selection, onSelect = { selection = it }, onDelete = onDeleteCarts)
                        }
                    }
                }
            }
        }
    }
}
