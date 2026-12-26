package com.nadim.bikepart.ui.products

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.nadim.bikepart.ui.theme.ShopSpacing
import com.nadim.bikepart.R
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.Composable
import androidx.compose.material3.Scaffold
import com.nadim.bikepart.shop.CatalogDraft
import com.nadim.bikepart.ui.components.ErrorSnackbar
import com.nadim.bikepart.ui.components.ErrorSnackbarHost
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier

@Composable
internal fun CreateProductRoute(context: ProductFormRouteContext, catalog: CatalogDraft?) {
    ProductFormRoute(context, ProductFormMode.Create, catalog) { fields, action ->
        Scaffold(
            modifier = ShopRouteScaffoldModifier,
            topBar = {
                ShopRouteAppBar(
                    title = stringResource(R.string.title_new_product),
                    showBack = true,
                    enabled = !context.busy,
                )
            },
            snackbarHost = {
                Box {
                    ErrorSnackbarHost {
                        ErrorSnackbar(context.error?.message, attempt = context.error)
                    }
                }
            },
            bottomBar = {
                Box(
                    Modifier.fillMaxWidth().windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)
                    ),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.widthIn(max = ShopSpacing.formWidth).padding(ShopSpacing.content)) {
                        action()
                    }
                }
            },
        ) { padding ->
            ShopRouteColumn(contentPadding = padding) {
                context.header?.invoke()
                fields()
            }
        }
    }
}
