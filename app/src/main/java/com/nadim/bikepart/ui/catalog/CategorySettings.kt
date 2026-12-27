package com.nadim.bikepart.ui.catalog

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import com.nadim.bikepart.shop.availableForSelection
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopListRow
import com.nadim.bikepart.ui.components.ShopOverflowMenu
import com.nadim.bikepart.ui.components.ShopMenuAction
import com.nadim.bikepart.ui.components.ShopSectionHeader
import com.nadim.bikepart.ui.components.ShopTextField

@Composable
internal fun CategorySettings(
    shop: ShopSnapshot,
    busy: Boolean,
    onOpen: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String) -> Unit = {},
    onRestore: (String) -> Unit = {},
) {
    val member = LocalShopMembership.current
    val canEdit = member?.allows(ShopPermission.EditProducts) == true
    val canRestore = member?.role == ShopRole.Admin
    ShopSectionHeader(stringResource(R.string.more_catalog))
    ShopListGroup {
        shop.categories.forEachIndexed { index, category ->
            key(category.id) {
                var editing by rememberSaveable(category.id) { mutableStateOf(false) }
                var deleting by rememberSaveable(category.id) { mutableStateOf(false) }
                var name by rememberSaveable(category.name) { mutableStateOf(category.name) }
                val productCount = shop.products.count { it.categoryId == category.id && it.availableForSelection }
                val fieldCount =
                    shop.attributes.count { it.categoryId == category.id && it.productId == null && !it.retired }
                val actions = buildList {
                    if (!category.deleted && canEdit) {
                        add(ShopMenuAction(stringResource(R.string.rename, category.name), R.drawable.ic_edit) { editing = true })
                        add(ShopMenuAction(stringResource(R.string.category_lifecycle_delete_short), R.drawable.ic_close) { deleting = true })
                    } else if (category.deleted && canRestore) {
                        add(ShopMenuAction(stringResource(R.string.category_lifecycle_restore_named, category.name), R.drawable.ic_check) {
                            onRestore(category.id)
                        })
                    }
                }
                ShopListRow(
                    category.name,
                    supporting = if (category.deleted) stringResource(R.string.category_lifecycle_deleted)
                        else listOf(
                            pluralStringResource(R.plurals.category_active_products, productCount, productCount),
                            pluralStringResource(R.plurals.category_shared_fields, fieldCount, fieldCount),
                        ).joinToString(" · "),
                    icon = R.drawable.ic_category,
                    trailing = if (actions.isEmpty()) null else ({
                        ShopOverflowMenu(
                            label = stringResource(R.string.actions_for_2, category.name),
                            actions = actions,
                            enabled = !busy,
                        )
                    }),
                    wrapText = true,
                    enabled = !busy,
                    actionLabel = stringResource(R.string.manage_fields_for, category.name),
                    onClick = { onOpen(category.id) },
                    position = ShopListPosition(index, shop.categories.size),
                )
                if (deleting && !category.deleted && canEdit) AlertDialog(
                    onDismissRequest = { if (!busy) deleting = false },
                    title = { Text(stringResource(R.string.category_lifecycle_delete_title)) },
                    text = { Text(stringResource(R.string.category_lifecycle_delete_note)) },
                    confirmButton = {
                        TextButton(enabled = !busy, onClick = { deleting = false; onDelete(category.id) }) {
                            Text(stringResource(R.string.category_lifecycle_delete_action))
                        }
                    },
                    dismissButton = {
                        TextButton(enabled = !busy, onClick = { deleting = false }) { Text(stringResource(R.string.cancel)) }
                    },
                )
                if (editing && !category.deleted && canEdit) AlertDialog(
                    onDismissRequest = { if (!busy) editing = false },
                    title = { Text(stringResource(R.string.rename, category.name)) },
                    text = {
                        ShopTextField(
                            name,
                            { name = it },
                            stringResource(R.string.category_name_label),
                            enabled = !busy
                        )
                    },
                    confirmButton = {
                        TextButton(enabled = !busy && name != category.name, onClick = {
                            editing = false
                            onRename(category.id, name)
                        }) { Text(stringResource(R.string.save, category.name)) }
                    },
                    dismissButton = { TextButton(onClick = { editing = false }) { Text(stringResource(R.string.cancel)) } },
                )
            }
        }
    }
}
