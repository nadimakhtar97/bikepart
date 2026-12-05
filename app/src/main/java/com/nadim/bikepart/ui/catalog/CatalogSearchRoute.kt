package com.nadim.bikepart.ui.catalog

import com.nadim.bikepart.R
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.Composable
import androidx.compose.material3.Scaffold
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.components.PhotoLoader
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier
import com.nadim.bikepart.ui.scanner.ScanManualPicker

@Composable
internal fun CatalogSearchRoute(
    shop: ShopSnapshot,
    busy: Boolean,
    loadPhoto: PhotoLoader,
    onScan: () -> Unit,
    onSelect: (String) -> Unit,
    onUseTemplate: (String) -> Unit,
    onCreate: () -> Unit,
) {
    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = {
            ShopRouteAppBar(
                title = stringResource(R.string.title_find_catalog),
                showBack = true,
                enabled = !busy
            )
        },
    ) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            ScanManualPicker(
                shop, true, busy, loadPhoto,
                onScan = onScan,
                select = onSelect,
                template = onUseTemplate,
                create = onCreate,
            )
        }
    }
}
