package com.nadim.bikepart.ui.products

import com.nadim.bikepart.R
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.Composable
import androidx.compose.material3.Scaffold

@Composable
internal fun EditProductRoute(context: ProductFormRouteContext) {
    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = {
            ShopRouteAppBar(
                title = stringResource(R.string.title_edit_details),
                showBack = true,
                enabled = !context.busy
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),
            contentAlignment = Alignment.TopCenter) {
            ProductFormRoute(context, ProductFormMode.Edit)
        }
    }
}
