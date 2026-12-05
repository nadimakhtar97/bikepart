package com.nadim.bikepart.ui.settings

import com.nadim.bikepart.R
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.Composable
import androidx.compose.material3.Scaffold
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier

@Composable
internal fun MoreRoute(
    shop: ShopSnapshot,
    busy: Boolean,
    onOpenAppearance: () -> Unit,
    onGoogleAccount: () -> Unit,
    onCatalogSync: () -> Unit,
    onDeveloperOption: () -> Unit,
    onCategories: () -> Unit,
    onFindingLookups: () -> Unit,
    onArchived: () -> Unit,
    onSales: () -> Unit,
    onTemplates: () -> Unit,
    onBackups: () -> Unit,
    updates: @Composable () -> Unit,
) {
    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = { ShopRouteAppBar(title = stringResource(R.string.dest_more), showBack = false, enabled = !busy) },
    ) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            MoreScreen(
                shop = shop,
                busy = busy,
                onOpenAppearance = onOpenAppearance,
                onGoogleAccount = onGoogleAccount,
                onCatalogSync = onCatalogSync,
                onDeveloperOption = onDeveloperOption,
                onCategories = onCategories,
                onFindingLookups = onFindingLookups,
                onArchived = onArchived,
                onSales = onSales,
                onTemplates = onTemplates,
                onBackups = onBackups,
                updates = updates,
            )
        }
    }
}
