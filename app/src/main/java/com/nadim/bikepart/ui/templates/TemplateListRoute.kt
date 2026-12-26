package com.nadim.bikepart.ui.templates

import com.nadim.bikepart.R
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.Composable
import androidx.compose.material3.Scaffold
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.ui.theme.shopIconVector
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier

@Composable
internal fun TemplateListRoute(
    shop: ShopSnapshot,
    busy: Boolean,
    onCreate: () -> Unit,
    onOpen: (String) -> Unit,
    onUse: (String) -> Unit,
) {
    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        floatingActionButton = {
            if (!busy) ExtendedFloatingActionButton(onClick = onCreate) {
                Icon(shopIconVector(R.drawable.ic_add), contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.title_new_template))
            }
        },
        topBar = { ShopRouteAppBar(title = stringResource(R.string.title_product_templates), showBack = true, enabled = !busy) },
    ) { padding ->
        ShopRouteColumn(contentPadding = padding, bottomSpacing = 80.dp) {
            TemplateList(
                shop = shop,
                busy = busy,
                onOpen = onOpen,
                onUse = onUse,
            )
        }
    }
}
