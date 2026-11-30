package com.nadim.bikepart.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.ShopSnapshot

@Composable
internal fun MoreScreen(
    shop: ShopSnapshot,
    busy: Boolean,
    onOpenAppearance: () -> Unit,
    onDeveloperOption: () -> Unit,
    onCategories: () -> Unit,
    onFindingLookups: () -> Unit,
    onArchived: () -> Unit,
    onSales: () -> Unit,
    onTemplates: () -> Unit,
    onBackups: () -> Unit,
    updates: @Composable () -> Unit,
) {
    ShopListGroup {
        ShopListRow(
            title = stringResource(R.string.more_appearance),
            icon = R.drawable.ic_palette,
            enabled = !busy,
            onClick = onOpenAppearance,
            showChevron = true,
        )
    }
    updates()
    ShopSectionHeader(stringResource(R.string.more_shop))
    ShopListGroup {
        ShopListRow(stringResource(R.string.more_sales_history), supporting = stringResource(R.string.more_sales_history_supporting), icon = R.drawable.ic_receipt,
            enabled = !busy, onClick = onSales, showChevron = true)
        ShopListRow(stringResource(R.string.more_product_templates), supporting = stringResource(R.string.more_product_templates_supporting), icon = R.drawable.ic_template,
            enabled = !busy, onClick = onTemplates, showChevron = true, dividerAbove = true)
        ShopListRow(stringResource(R.string.more_archived_products), supporting = stringResource(R.string.more_archived_products_supporting), icon = R.drawable.ic_archive,
            enabled = !busy, onClick = onArchived, showChevron = true, dividerAbove = true)
    }
    ShopSectionHeader(stringResource(R.string.more_backup_recovery))
    ShopListGroup {
        ShopListRow(stringResource(R.string.more_shop_backups), supporting = stringResource(R.string.more_shop_backups_supporting), icon = R.drawable.ic_cloud,
            enabled = !busy, onClick = onBackups, showChevron = true)
    }
    ShopSectionHeader(stringResource(R.string.more_catalog))
    ShopListGroup {
        ShopListRow(
            stringResource(R.string.more_edit_categories),
            supporting = stringResource(R.string.categories_shared_fields_and_options, shop.categories.size),
            icon = R.drawable.ic_category,
            enabled = !busy, onClick = onCategories, showChevron = true)
        ShopListRow(stringResource(R.string.more_manage_fitment), supporting = stringResource(R.string.makes_locations, shop.makes.size, shop.locations.size),
            icon = R.drawable.ic_two_wheeler, enabled = !busy, onClick = onFindingLookups, showChevron = true, dividerAbove = true)
    }
    ShopListGroup {
        ShopListRow(
            title = stringResource(R.string.developer_option),
            icon = R.drawable.ic_settings,
            enabled = !busy,
            onClick = onDeveloperOption,
            showChevron = true,
        )
    }
}
