package com.nadim.bikepart.ui.labels

import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.nadim.bikepart.ui.theme.ShopSpacing
import com.nadim.bikepart.R
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.Composable
import androidx.compose.material3.Scaffold
import com.nadim.bikepart.ShopError
import com.nadim.bikepart.ShopViewModel
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.printing.LabelUsbAccess
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier

@Composable
internal fun LabelsRoute(
    shop: ShopSnapshot,
    product: Product?,
    busy: Boolean,
    error: ShopError?,
    labelUsb: (android.content.Context, () -> Boolean) -> LabelUsbAccess,
    model: ShopViewModel,
    onOpenPrinter: () -> Unit,
) {
    if (product == null) {
        LabelPage(busy, {}) {}
        return
    }
    LabelPreview(
        shop = shop,
        session = androidx.compose.runtime.remember(model, shop, product) { model.printerSession(shop, product) },
        onOpenPrinter = onOpenPrinter,
        product = product,
        busy = busy,
        error = error,
        usbAccess = labelUsb,
        createPrinter = model::createLabelPrinter,
        onChange = { model.error.value = null },
        save = { media, copies -> model.write({ setLabelPreferences(media, copies) }) },
    )
}

@Composable
internal fun LabelPage(busy: Boolean, action: @Composable () -> Unit, title: Int = R.string.title_product_labels, content: @Composable ColumnScope.() -> Unit) {
    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = { ShopRouteAppBar(title = stringResource(title), showBack = true, enabled = !busy) },
        bottomBar = {
            Box(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(
                WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)).imePadding(),
                contentAlignment = Alignment.Center) {
                Box(Modifier.widthIn(max = ShopSpacing.formWidth).padding(ShopSpacing.content)) { action() }
            }
        },
    ) { padding ->
        ShopRouteColumn(Modifier.widthIn(max = ShopSpacing.formWidth), contentPadding = padding, content = content)
    }
}
