package com.nadim.bikepart.ui.catalog

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.shop.availableForSelection
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.ui.theme.ShopSpacing
import com.nadim.bikepart.ui.theme.shopIconPainter as painterResource
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopListRow
import com.nadim.bikepart.ui.components.ShopPageHeader
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.components.ShopSectionHeader
import com.nadim.bikepart.ui.components.ShopTextField

@Composable
internal fun CategorySettings(
    shop: ShopSnapshot,
    busy: Boolean,
    onOpen: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onCreate: (String) -> Unit,
    onDelete: (String) -> Unit = {},
    onRestore: (String) -> Unit = {},
) {
    val member = LocalShopMembership.current
    val canEdit = member?.allows(ShopPermission.EditProducts) == true
    val canRestore = member?.role == ShopRole.Admin
    var creating by rememberSaveable { mutableStateOf(false) }
    ShopPageHeader(stringResource(R.string.title_categories), stringResource(R.string.open_a_category_to_manage_its))
    ShopSecondaryButton(
        onClick = { creating = true },
        enabled = !busy && canEdit,
        modifier = Modifier.heightIn(min = ShopSpacing.touchTarget),
    ) { Text(stringResource(R.string.category_add)) }
    if (creating && canEdit) LookupNameDialog(
        title = stringResource(R.string.category_create_title),
        fieldLabel = stringResource(R.string.category_name_label),
        createLabel = stringResource(R.string.category_add),
        busy = busy,
        onDismiss = { creating = false },
        onCreate = { onCreate(it); creating = false },
    )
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
                ShopListRow(
                    category.name,
                    supporting = if (category.deleted) stringResource(R.string.category_lifecycle_deleted)
                        else stringResource(R.string.active_products_shared_fields, productCount, fieldCount),
                    icon = R.drawable.ic_category,
                    trailing = {
                        Column {
                            if (!category.deleted && canEdit) {
                                IconButton(onClick = { editing = true }, enabled = !busy) {
                                    Icon(
                                        painterResource(R.drawable.ic_edit),
                                        contentDescription = stringResource(R.string.rename, category.name),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                                val deleteLabel = stringResource(R.string.category_lifecycle_delete_named, category.name)
                                TextButton(
                                    onClick = { deleting = true }, enabled = !busy,
                                    modifier = Modifier.semantics { contentDescription = deleteLabel },
                                ) { Text(stringResource(R.string.category_lifecycle_delete_short)) }
                            }
                            if (category.deleted && canRestore) {
                                val restoreLabel = stringResource(R.string.category_lifecycle_restore_named, category.name)
                                TextButton(
                                    onClick = { onRestore(category.id) }, enabled = !busy,
                                    modifier = Modifier.semantics { contentDescription = restoreLabel },
                                ) { Text(stringResource(R.string.category_lifecycle_restore_action)) }
                            }
                        }
                    },
                    showChevron = true,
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
