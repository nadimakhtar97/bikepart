package com.nadim.bikepart.ui.carts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.Cart
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.indianNumber
import com.nadim.bikepart.shop.isForeignOrigin
import com.nadim.bikepart.ui.components.ShopEmptyState
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopListRow
import com.nadim.bikepart.ui.components.ShopOverflowMenu
import com.nadim.bikepart.ui.components.ShopMenuAction
import com.nadim.bikepart.ui.theme.ShopSpacing

@Composable
internal fun CartList(
    shop: ShopSnapshot,
    busy: Boolean,
    onOpen: (String) -> Unit,
    selection: Set<String>?,
    onSelect: (Set<String>) -> Unit,
    onDelete: ((Map<String, Long>) -> Unit)? = null,
) {
    if (shop.carts.isEmpty()) {
        ShopEmptyState(stringResource(R.string.cart_no_carts_title), "", R.drawable.ic_carts)
        return
    }
    var pending by remember(shop.datasetId) { mutableStateOf<Map<String, Long>?>(null) }
    if (onDelete != null) pending?.let { versions ->
        ConfirmDraftDeletion(versions, busy, onDismiss = { pending = null }, onDelete = onDelete)
    }
    val occurrences = shop.carts.groupingBy { it.displayNumber }.eachCount()
    ShopListGroup {
        shop.carts.forEachIndexed { index, cart ->
            val number = draftNumber(cart, shop.localOriginDeviceId)
            val date = cart.displayDay?.takeIf { occurrences.getValue(cart.displayNumber) > 1 }
            val selected = selection?.contains(cart.id)
            val products = cart.lines.size // One saved line per product in a cart.
            val pieces = cart.lines.sumOf { it.quantity.toBigInteger() }
            // Android takes an Int for plural selection. Keep the full saved sum for display.
            val pluralCount = pieces.min(Int.MAX_VALUE.toBigInteger()).toInt()
            val summary = stringResource(
                R.string.cart_contents,
                pluralStringResource(R.plurals.cart_products, products, products),
                pluralStringResource(R.plurals.cart_pieces, pluralCount, pieces),
            )
            ShopListRow(
                counterRow = true,
                title = cart.customer.ifBlank { number },
                supporting = number.takeIf { cart.customer.isNotBlank() },
                status = {
                    Text(if (date == null) summary else stringResource(R.string.dated_draft_summary, date, summary),
                        style = MaterialTheme.typography.bodyMedium)
                },
                meta = stringResource(R.string.cart_list_total, indianNumber(cart.totalRupees)),
                metaMaxLines = Int.MAX_VALUE,
                trailing = {
                    if (selected != null) Checkbox(checked = selected, onCheckedChange = null, enabled = !busy)
                    else if (onDelete != null) ShopOverflowMenu(
                        label = stringResource(R.string.actions_for_2, number),
                        actions = listOf(ShopMenuAction(stringResource(R.string.cart_discard), R.drawable.ic_close) {
                            pending = mapOf(cart.id to cart.editVersion)
                        }),
                        enabled = !busy,
                    )
                },
                position = ShopListPosition(index, shop.carts.size),
                selected = selected,
                enabled = !busy,
                onClick = {
                    if (selection == null) onOpen(cart.id)
                    else onSelect(if (cart.id in selection) selection - cart.id else selection + cart.id)
                },
                longClickLabel = if (selection == null) stringResource(R.string.cart_select_row) else null,
                onLongClick = if (selection == null) { { onSelect(setOf(cart.id)) } } else null,
            )
        }
    }
}

@Composable
internal fun CartSelectionActions(
    selected: Set<String>,
    carts: List<Cart>,
    busy: Boolean,
    onSelect: (Set<String>?) -> Unit,
    onDelete: (Map<String, Long>) -> Unit,
) {
    var pending by remember { mutableStateOf<Map<String, Long>?>(null) }
    val danger = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
    val target = Modifier.heightIn(min = ShopSpacing.touchTarget)
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = ShopSpacing.content),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        Text(
            pluralStringResource(R.plurals.cart_selected_count, selected.size, selected.size),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        TextButton(onClick = { onSelect(null) }, modifier = target) {
            Text(stringResource(R.string.cart_selection_cancel))
        }
        val all = selected.size == carts.size
        TextButton(
            onClick = { onSelect(if (all) emptySet() else carts.map { it.id }.toSet()) },
            enabled = !busy,
            modifier = target,
        ) {
            Text(stringResource(if (all) R.string.cart_deselect_all else R.string.cart_select_all))
        }
        TextButton(
            onClick = { pending = carts.filter { it.id in selected }.associate { it.id to it.editVersion } },
            enabled = !busy && selected.isNotEmpty(),
            colors = danger,
            modifier = target,
        ) { Text(stringResource(R.string.cart_delete_selected)) }
    }

    pending?.let { versions ->
        ConfirmDraftDeletion(versions, busy, onDismiss = { pending = null }) {
            onSelect(null)
            onDelete(it)
        }
    }
}

/** Keep the versions selected before confirmation so a concurrent edit cannot be deleted. */
@Composable
private fun ConfirmDraftDeletion(
    versions: Map<String, Long>,
    busy: Boolean,
    onDismiss: () -> Unit,
    onDelete: (Map<String, Long>) -> Unit,
) {
    val danger = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
    AlertDialog(
        onDismissRequest = { onDismiss() },
        title = { Text(pluralStringResource(R.plurals.cart_delete_drafts, versions.size, versions.size)) },
        text = { Text(stringResource(R.string.cart_delete_note)) },
        confirmButton = {
            TextButton(
                onClick = {
                    onDismiss()
                    onDelete(versions)
                },
                enabled = !busy,
                colors = danger,
            ) { Text(stringResource(R.string.cart_delete)) }
        },
        dismissButton = {
            TextButton(onClick = { onDismiss() }) { Text(stringResource(R.string.cart_selection_cancel)) }
        },
    )
}

@Composable
internal fun draftNumber(cart: Cart, localOriginDeviceId: String): String =
    if (cart.isForeignOrigin(localOriginDeviceId)) {
        stringResource(R.string.cart_number_with_origin, cart.displayNumber, stringResource(R.string.cart_origin_other_phone))
    } else {
        stringResource(R.string.cart_3, cart.displayNumber)
    }
