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
    onSyncStatus: () -> Unit,
    onDeveloperOption: () -> Unit,
    onCategories: () -> Unit,
    onFindingLookups: () -> Unit,
    onArchived: () -> Unit,
    onSales: () -> Unit,
    onReports: () -> Unit,
    onTemplates: () -> Unit,
    onBackups: () -> Unit,
    updates: @Composable () -> Unit,
    onOpenPrinter: () -> Unit = {},
    showDeveloper: Boolean = com.nadim.bikepart.BuildConfig.BUILD_TYPE != "release",
    onVersionTap: (() -> Unit)? = null,
    primaryCheckoutEnabled: Boolean = com.nadim.bikepart.BuildConfig.PRIMARY_CHECKOUT_RUNTIME,
    onApprovals: (() -> Unit)? = null,
    onPermissionChange: (() -> Unit)? = null,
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
                onOpenPrinter = onOpenPrinter,
                onGoogleAccount = onGoogleAccount,
                onSyncStatus = onSyncStatus,
                onDeveloperOption = onDeveloperOption,
                onCategories = onCategories,
                onFindingLookups = onFindingLookups,
                onArchived = onArchived,
                onSales = onSales,
                onReports = onReports,
                onTemplates = onTemplates,
                onBackups = onBackups,
                updates = updates,
                showDeveloper = showDeveloper,
                onVersionTap = onVersionTap,
                primaryCheckoutEnabled = primaryCheckoutEnabled,
                onApprovals = onApprovals,
                onPermissionChange = onPermissionChange,
            )
        }
    }
}
