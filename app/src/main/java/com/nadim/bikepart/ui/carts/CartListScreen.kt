package com.nadim.bikepart.ui.carts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.indianNumber
import com.nadim.bikepart.shop.isForeignOrigin
import com.nadim.bikepart.ui.components.ShopEmptyState
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopListRow
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopSectionHeader
import com.nadim.bikepart.ui.components.ShopStatusChip
import com.nadim.bikepart.ui.theme.ShopSpacing

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun CartList(
    shop: ShopSnapshot,
    busy: Boolean,
    onOpen: (String) -> Unit,
    onDelete: (Map<String, Long>) -> Unit,
    onSelectionModeChanged: (Boolean) -> Unit,
) {
    var selectionMode by rememberSaveable { mutableStateOf(false) }
    var selectedIds by rememberSaveable { mutableStateOf(emptySet<String>()) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }

    if (shop.carts.isEmpty()) {
        ShopEmptyState(
            stringResource(R.string.cart_no_carts_title),
            "",
            R.drawable.ic_carts
        )
        return
    }

    val allSelected = selectedIds.size == shop.carts.size

    if (selectionMode) {
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)
        ) {
            TextButton(onClick = {
                selectedIds = if (allSelected) emptySet() else shop.carts.map { it.id }.toSet()
            }, enabled = !busy, modifier = Modifier.heightIn(min = ShopSpacing.touchTarget)) {
                Text(
                    if (allSelected) stringResource(R.string.cart_deselect_all) else stringResource(
                        R.string.cart_select_all
                    )
                )
            }
            Text(
                "${selectedIds.size} selected", style = MaterialTheme.typography.titleMedium,
                modifier = Modifier
                    .align(androidx.compose.ui.Alignment.CenterVertically)
                    .semantics { liveRegion = LiveRegionMode.Polite })
            TextButton(
                onClick = {
                    selectionMode = false; selectedIds = emptySet(); onSelectionModeChanged(
                    false
                )
                }, enabled = !busy,
                modifier = Modifier.heightIn(min = ShopSpacing.touchTarget)
            ) { Text(stringResource(R.string.cart_selection_cancel)) }
        }
    } else {
        ShopSectionHeader(
            title = pluralStringResource(
                R.plurals.cart_unfinished_count,
                shop.carts.size,
                shop.carts.size
            ),
            actionLabel = stringResource(R.string.cart_select_carts),
            onAction = { selectionMode = true; onSelectionModeChanged(true) },
            actionEnabled = !busy,
        )
    }

    ShopListGroup {
        shop.carts.forEachIndexed { index, cart ->

            val selected = cart.id in selectedIds
            val foreign = cart.isForeignOrigin(shop.localOriginDeviceId)
            val title = if (foreign) {
                stringResource(R.string.cart_number_with_origin, cart.number, stringResource(R.string.cart_origin_other_phone))
            } else {
                stringResource(R.string.cart_3, cart.number)
            }

            val toggle = {
                selectedIds = if (selected) selectedIds - cart.id else selectedIds + cart.id
            }

            ShopListRow(
                title = title,
                supporting = listOfNotNull(
                    cart.customer.ifBlank { null },
                    pluralStringResource(R.plurals.cart_line_count, cart.lines.size, cart.lines.size),
                    stringResource(R.string.cart_origin_other_phone).takeIf { foreign },
                ).joinToString(" · "),

                meta = "₹${indianNumber(cart.totalRupees)}",

                status = { ShopStatusChip(stringResource(R.string.shared_unfinished)) },

                trailing = if (selectionMode) {
                    {
                        Checkbox(
                            checked = selected,
                            onCheckedChange = { toggle() },
                            enabled = !busy,
                            modifier = Modifier.semantics { contentDescription = "Select $title" },
                        )
                    }
                } else null,
                position = ShopListPosition(index, shop.carts.size),
                selected = selected.takeIf { selectionMode },
                enabled = !busy,
                onClick = { if (selectionMode) toggle() else onOpen(cart.id) },
                onLongClick = {
                    selectionMode = true
                    onSelectionModeChanged(true)
                    selectedIds = selectedIds + cart.id
                },
            )

        }
    }

    if (selectionMode) {
        ShopPrimaryButton(
            stringResource(R.string.cart_delete_selected, selectedIds.size),
            enabled = !busy && selectedIds.isNotEmpty(), onClick = { confirmDelete = true })
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { if (!busy) confirmDelete = false },
            title = { Text(stringResource(R.string.cart_delete_selected_title, selectedIds.size)) },
            text = { Text(stringResource(R.string.cart_discard_stock_note)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    val versions = shop.carts.filter { it.id in selectedIds }
                        .associate { it.id to it.editVersion }
                    onDelete(versions)
                    selectionMode = false
                    onSelectionModeChanged(false)
                    selectedIds = emptySet()
                }, enabled = !busy) { Text(stringResource(R.string.cart_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text(
                        stringResource(
                            R.string.cart_keep
                        )
                    )
                }
            },
        )
    }
}
