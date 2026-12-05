package com.nadim.bikepart.ui.templates

import com.nadim.bikepart.R
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.Composable
import androidx.compose.material3.Scaffold
import com.nadim.bikepart.shop.CatalogDraft
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier
import com.nadim.bikepart.ui.products.ProductFormMode
import com.nadim.bikepart.ui.products.ProductFormRoute
import com.nadim.bikepart.ui.products.ProductFormRouteContext

@Composable
internal fun TemplateFormRoute(
    context: ProductFormRouteContext,
    catalog: CatalogDraft?,
    editing: Boolean,
) {
    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = {
            ShopRouteAppBar(
                title = if (editing) stringResource(R.string.title_edit_template) else stringResource(R.string.title_new_template),
                showBack = true,
                enabled = !context.busy,
            )
        },
    ) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            ProductFormRoute(context, ProductFormMode.Template, catalog)
        }
    }
}
