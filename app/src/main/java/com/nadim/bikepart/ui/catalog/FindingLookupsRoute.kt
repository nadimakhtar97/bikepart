package com.nadim.bikepart.ui.catalog

import com.nadim.bikepart.R
import com.nadim.bikepart.ShopError
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.Composable
import androidx.compose.material3.Scaffold
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier

@Composable
internal fun FindingLookupsRoute(
    shop: ShopSnapshot,
    busy: Boolean,
    onRetireMake: (String) -> Unit,
    onRetireModel: (String) -> Unit,
    onRetireLocation: (String) -> Unit,
    onCreateMake: (String, () -> Unit) -> Unit,
    onCreateModel: (String, String, () -> Unit) -> Unit,
    onCreateLocation: (String, () -> Unit) -> Unit,
    error: ShopError? = null,
    onChange: () -> Unit = {},
) {
    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = {
            ShopRouteAppBar(
                title = stringResource(R.string.title_fitment_locations),
                showBack = true,
                enabled = !busy
            )
        },
    ) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            FindingLookupSettings(
                shop = shop,
                busy = busy,
                retireMake = onRetireMake,
                retireModel = onRetireModel,
                retireLocation = onRetireLocation,
                createMake = onCreateMake,
                createModel = onCreateModel,
                createLocation = onCreateLocation,
                error = error,
                onChange = onChange,
            )
        }
    }
}
