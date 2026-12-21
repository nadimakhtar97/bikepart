package com.nadim.bikepart.ui.catalog

import com.nadim.bikepart.R
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.sync.ShopPermission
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
internal fun CategoriesRoute(
    shop: ShopSnapshot,
    busy: Boolean,
    onOpen: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onCreate: (String) -> Unit,
    onDelete: (String) -> Unit = {},
    onRestore: (String) -> Unit = {},
) {
    val canEdit = LocalShopMembership.current?.allows(ShopPermission.EditProducts) == true
    var creating by rememberSaveable { mutableStateOf(false) }
    if (creating && canEdit) LookupNameDialog(
        title = stringResource(R.string.category_create_title),
        fieldLabel = stringResource(R.string.category_name_label),
        createLabel = stringResource(R.string.category_add),
        busy = busy,
        onDismiss = { creating = false },
        onCreate = { onCreate(it); creating = false },
    )
    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        floatingActionButton = {
            if (!busy && canEdit) ExtendedFloatingActionButton(onClick = { creating = true }) {
                Icon(shopIconVector(R.drawable.ic_add), contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.category_create_title))
            }
        },
        topBar = { ShopRouteAppBar(title = stringResource(R.string.title_categories), showBack = true, enabled = !busy) },
    ) { padding ->
        ShopRouteColumn(contentPadding = padding, bottomSpacing = 80.dp) {
            CategorySettings(
                shop = shop,
                busy = busy,
                onOpen = onOpen,
                onRename = onRename,
                onDelete = onDelete,
                onRestore = onRestore,
            )
        }
    }
}
