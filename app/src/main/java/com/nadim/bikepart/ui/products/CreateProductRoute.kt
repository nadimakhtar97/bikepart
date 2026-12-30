package com.nadim.bikepart.ui.products

import com.nadim.bikepart.R
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.Composable
import androidx.compose.material3.Scaffold
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.material3.Text
import com.nadim.bikepart.sync.PrimaryStockNotice
import com.nadim.bikepart.ui.stock.PrimaryStockRequestNotice
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.shop.CatalogDraft
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier

@Composable
internal fun CreateProductRoute(context: ProductFormRouteContext, catalog: CatalogDraft?, request: PrimaryStockNotice? = null,
    canCancel: Boolean = false, onCancel: () -> Unit = {}, onOpen: () -> Unit = {}, onReview: () -> Unit = {}) {
    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = {
            ShopRouteAppBar(
                title = stringResource(R.string.title_new_product),
                showBack = true,
                enabled = !context.busy
            )
        },
    ) { padding ->
        if (request == null) {
            Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),
                contentAlignment = Alignment.TopCenter) { ProductFormRoute(context, ProductFormMode.Create, catalog) }
        } else ShopRouteColumn(contentPadding = padding) {
            PrimaryStockRequestNotice(request, context.busy, canCancel, onCancel)
            if (request.state == "confirmed") {
                val accepted = context.shop.products.any { it.id == request.productId }
                if (!accepted) Text(stringResource(R.string.primary_opening_wait_catalog))
                ShopPrimaryButton(stringResource(R.string.primary_opening_open_product), enabled = accepted && !context.busy, onClick = onOpen)
            } else if (request.state in setOf("cancelled", "rejected")) {
                ShopPrimaryButton(stringResource(R.string.primary_opening_review_product), enabled = !context.busy, onClick = onReview)
            }
        }
    }
}
