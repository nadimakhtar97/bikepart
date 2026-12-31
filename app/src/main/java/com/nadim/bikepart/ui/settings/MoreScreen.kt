package com.nadim.bikepart.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.Screen
import com.nadim.bikepart.ui.allows
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopListRow
import com.nadim.bikepart.ui.components.ShopSectionHeader

@Composable
internal fun MoreScreen(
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
    val access = LocalShopMembership.current
    val showSync = access.allows(Screen.SyncStatus, primaryCheckoutEnabled)
    ShopSectionHeader(stringResource(R.string.settings_app_sync))
    val showPrinter = access.allows(Screen.PrinterSettings)
    val accountIndex = if (showPrinter) 2 else 1
    val accountRowCount = accountIndex + (if (showSync) 2 else 1) +
        (if (onApprovals != null) 1 else 0) + (if (onPermissionChange != null) 1 else 0)
    ShopListGroup {
        ShopListRow(
            title = stringResource(R.string.more_appearance),
            supporting = stringResource(R.string.settings_theme_options),
            position = ShopListPosition(0, accountRowCount),
            icon = R.drawable.ic_palette,
            enabled = !busy,
            onClick = onOpenAppearance,
            showChevron = true,
            wrapText = true,
        )

        if (showPrinter) ShopListRow(
            title = stringResource(R.string.printer_settings),
            supporting = stringResource(R.string.printer_summary),
            position = ShopListPosition(1, accountRowCount),
            icon = R.drawable.ic_settings,
            enabled = !busy,
            onClick = onOpenPrinter,
            showChevron = true,
            wrapText = true,
        )
        ShopListRow(
            title = stringResource(R.string.google_account),
            position = ShopListPosition(accountIndex, accountRowCount),
            icon = R.drawable.ic_settings,
            enabled = !busy,
            onClick = onGoogleAccount,
            showChevron = true,
            wrapText = true,
        )
        if (showSync) ShopListRow(
            title = stringResource(R.string.sync_status),
            supporting = stringResource(R.string.more_sync_status_supporting),
            position = ShopListPosition(accountIndex + 1, accountRowCount),
            icon = R.drawable.ic_cloud,
            enabled = !busy,
            onClick = onSyncStatus,
            showChevron = true,
            wrapText = true,
        )
        if (onApprovals != null) ShopListRow(
            title = stringResource(R.string.approval_notifications),
            supporting = stringResource(R.string.approval_more_supporting),
            position = ShopListPosition(accountRowCount - 1 - if (onPermissionChange != null) 1 else 0, accountRowCount),
            icon = R.drawable.ic_notifications,
            enabled = !busy,
            onClick = onApprovals,
            showChevron = true,
            wrapText = true,
        )
        if (onPermissionChange != null) ShopListRow(
            title = stringResource(R.string.permission_change_title), supporting = stringResource(R.string.permission_change_more_supporting),
            position = ShopListPosition(accountRowCount - 1, accountRowCount),icon = R.drawable.ic_person,enabled = !busy,
            onClick = onPermissionChange,showChevron = true,wrapText = true,
        )
    }
    updates()
    ShopSectionHeader(stringResource(R.string.more_shop))
    val showSales = access.allows(Screen.Sales)
    val showReports = access.allows(Screen.Reports)
    val showTemplates = access.allows(Screen.Templates)
    val reportsIndex = if (showSales) 1 else 0
    val templateIndex = reportsIndex + if (showReports) 1 else 0
    val archivedIndex = templateIndex + if (showTemplates) 1 else 0
    val shopRowCount = archivedIndex + 1
    ShopListGroup {
        if (showSales) ShopListRow(stringResource(R.string.more_sales_history), supporting = stringResource(R.string.more_sales_history_supporting), icon = R.drawable.ic_receipt,
            enabled = !busy, onClick = onSales, showChevron = true, wrapText = true, position = ShopListPosition(0, shopRowCount))
        if (showReports) ShopListRow(stringResource(R.string.more_reports), supporting = stringResource(R.string.more_reports_supporting), icon = R.drawable.ic_trending,
            enabled = !busy, onClick = onReports, showChevron = true, wrapText = true, position = ShopListPosition(reportsIndex, shopRowCount))
        if (showTemplates) ShopListRow(stringResource(R.string.more_product_templates), supporting = stringResource(R.string.more_product_templates_supporting), icon = R.drawable.ic_template,
            enabled = !busy, onClick = onTemplates, showChevron = true, wrapText = true,
            position = ShopListPosition(templateIndex, shopRowCount))
        ShopListRow(stringResource(R.string.more_archived_products), supporting = stringResource(R.string.product_lifecycle_archive_supporting), icon = R.drawable.ic_archive,
            enabled = !busy, onClick = onArchived, showChevron = true, wrapText = true, position = ShopListPosition(archivedIndex, shopRowCount))
    }
    if (access.allows(Screen.Backups)) {
        ShopSectionHeader(stringResource(R.string.more_backup_recovery))
        ShopListGroup {
            if (access.allows(Screen.Backups)) ShopListRow(stringResource(R.string.more_shop_backups), supporting = stringResource(R.string.more_shop_backups_supporting), icon = R.drawable.ic_cloud,
                enabled = !busy, onClick = onBackups, showChevron = true, wrapText = true)
        }
    }
    if (access.allows(Screen.Categories)) {
        ShopSectionHeader(stringResource(R.string.more_catalog))
        val showFindingLookups = access.allows(Screen.FindingLookups)
        val catalogRowCount = if (showFindingLookups) 2 else 1
        ShopListGroup {
            ShopListRow(
                stringResource(R.string.more_edit_categories),
                supporting = stringResource(R.string.categories_shared_fields_and_options, shop.categories.size),
                icon = R.drawable.ic_category,
                enabled = !busy, onClick = onCategories, showChevron = true, wrapText = true,
                position = ShopListPosition(0, catalogRowCount))
            if (showFindingLookups) ShopListRow(stringResource(R.string.more_manage_fitment), supporting = stringResource(R.string.makes_locations, shop.makes.size, shop.locations.size),
                icon = R.drawable.ic_two_wheeler, enabled = !busy, onClick = onFindingLookups, showChevron = true, wrapText = true,
                position = ShopListPosition(1, catalogRowCount))
        }
    }
    if (showDeveloper && access.allows(Screen.DeveloperOption)) ShopListGroup {
        ShopListRow(
            title = stringResource(R.string.developer_option),
            icon = R.drawable.ic_settings,
            enabled = !busy,
            onClick = onDeveloperOption,
            showChevron = true,
            wrapText = true,
        )
    }
    if (access?.role == com.nadim.bikepart.sync.ShopRole.Admin && onVersionTap != null) ShopListGroup {
        ShopListRow(
            title = stringResource(R.string.diagnostics_app_version),
            supporting = com.nadim.bikepart.BuildConfig.VERSION_NAME,
            wrapText = true,
            icon = R.drawable.ic_settings,
            enabled = !busy,
            onClick = onVersionTap,
        )
    }
}
