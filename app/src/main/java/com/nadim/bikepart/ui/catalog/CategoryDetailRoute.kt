package com.nadim.bikepart.ui.catalog

import com.nadim.bikepart.R
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.Composable
import androidx.compose.material3.Scaffold
import com.nadim.bikepart.ShopError
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier

@Composable
internal fun CategoryDetailRoute(
    shop: ShopSnapshot,
    categoryId: String,
    busy: Boolean,
    error: ShopError?,
    onChange: () -> Unit,
    actions: CategoryFieldActions,
    editable: Boolean = LocalShopMembership.current?.allows(ShopPermission.EditProducts) == true,
) {
    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = {
            ShopRouteAppBar(
                title = stringResource(R.string.category_details_title), showBack = true, enabled = !busy
            )
        },
    ) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            CategoryFieldManagement(
                shop = shop, categoryId = categoryId, busy = busy, error = error,
                onChange = onChange, actions = actions, editable = editable,
            )
        }
    }
}
