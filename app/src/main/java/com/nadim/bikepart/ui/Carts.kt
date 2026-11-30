package com.nadim.bikepart.ui

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.CartDraft
import com.nadim.bikepart.R
import com.nadim.bikepart.ShopError
import com.nadim.bikepart.shop.Cart
import com.nadim.bikepart.shop.CatalogSearch
import com.nadim.bikepart.shop.ProductField
import com.nadim.bikepart.shop.ProductFilter
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.indianNumber
import com.nadim.bikepart.shop.otherCartDemand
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
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current

    ShopPageHeader(
        stringResource(R.string.cart_list_header),
        stringResource(R.string.cart_list_subtitle)
    )
    if (shop.carts.isEmpty()) {
        ShopEmptyState(
            stringResource(R.string.cart_no_carts_title),
            stringResource(R.string.cart_no_carts_desc),
            R.drawable.ic_carts
        )
        return
    }

    val allSelected = selectedIds.size == shop.carts.size
    if (selectionMode) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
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
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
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
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            ShopSectionHeader(
                pluralStringResource(
                    R.plurals.cart_unfinished_count,
                    shop.carts.size,
                    shop.carts.size
                )
            )
            TextButton(
                onClick = { selectionMode = true; onSelectionModeChanged(true) }, enabled = !busy,
                modifier = Modifier.heightIn(min = ShopSpacing.touchTarget)
            ) { Text(stringResource(R.string.cart_select_carts)) }
        }
    }

    ShopListGroup(showDividers = true) {
        shop.carts.forEach { cart ->
            val selected = cart.id in selectedIds
            val toggle = {
                selectedIds = if (selected) selectedIds - cart.id else selectedIds + cart.id
            }
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .combinedClickable(
                        enabled = !busy,
                        onClick = { if (selectionMode) toggle() else onOpen(cart.id) },
                        onLongClick = {
                            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                            selectionMode = true
                            onSelectionModeChanged(true)
                            selectedIds = selectedIds + cart.id
                        },
                    ),
                shape = MaterialTheme.shapes.medium,
                color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Row(
                    Modifier.padding(
                        horizontal = ShopSpacing.content,
                        vertical = ShopSpacing.small
                    ),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(cart.name, style = MaterialTheme.typography.titleMedium)
                        Text(
                            listOfNotNull(
                                cart.customer.ifBlank { null },
                                pluralStringResource(
                                    R.plurals.cart_line_count,
                                    cart.lines.size,
                                    cart.lines.size
                                )
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        ShopStatusChip(stringResource(R.string.shared_unfinished))
                    }
                    Text(
                        "₹${indianNumber(cart.totalRupees)}",
                        style = MaterialTheme.typography.titleMedium
                    )
                    if (selectionMode) {
                        Checkbox(
                            checked = selected, onCheckedChange = { toggle() }, enabled = !busy,
                            modifier = Modifier.semantics {
                                contentDescription = "Select ${cart.name}"
                            })
                    }
                }
            }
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

@Composable
internal fun CartEditor(shop: ShopSnapshot, cart: Cart, draft: CartDraft, busy: Boolean, error: ShopError?,
    edit: (String?, String?, String?) -> Unit, add: () -> Unit, dismissStockNotice: () -> Unit,
    retry: () -> Unit, reload: () -> Unit,
    pause: () -> Unit = {}, remove: (String) -> Unit = {}, discard: () -> Unit = {}, checkout: () -> Unit = {}) {
    var confirmDiscard by rememberSaveable(cart.id) { mutableStateOf(false) }
    val errorView = remember { BringIntoViewRequester() }
    LaunchedEffect(error) { if (error != null && error.definitionId == null) errorView.bringIntoView() }
    ShopGroup {
        // Autosave buffers typing while a commit is pending; structural actions wait.
        ShopTextField(
            draft.customer,
            { edit(it, null, null) },
            stringResource(R.string.cart_customer_label)
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            Text(when { busy -> "Saving cart…"; error != null -> "Changes not saved"; draft.dirty -> "Unsaved changes…"; else -> "Saved on this phone" },
                modifier = Modifier
                    .weight(1f)
                    .semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            ShopStatusChip(when { error != null -> "Not saved"; busy -> "Saving"; draft.dirty -> "Unsaved"; else -> "Saved" },
                when { error != null -> ShopStatusTone.Danger; draft.dirty || busy -> ShopStatusTone.Warning; else -> ShopStatusTone.Success })
        }
    }
    if (error != null) ShopGroup {
        Column(Modifier.bringIntoViewRequester(errorView)) {
            Text(error.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                TextButton(onClick = retry, enabled = !busy) { Text(stringResource(R.string.cart_retry_saving)) }
                TextButton(onClick = reload, enabled = !busy) { Text(stringResource(R.string.cart_reload_saved)) }
            }
        }
    }
    if (cart.lines.isEmpty()) Text(stringResource(R.string.cart_no_products), style = MaterialTheme.typography.bodyMedium)
    else {
        ShopSectionHeader(stringResource(R.string.products), supporting = "${cart.lines.size} quoted ${if (cart.lines.size == 1) "line" else "lines"}")
        ShopListGroup(showDividers = true) {
            cart.lines.forEach { line ->
                val product = shop.products.single { it.id == line.productId }
                val quantityError = error?.field == ProductField.CartQuantity && error.definitionId == product.id
                val quantityView = remember(product.id) { BringIntoViewRequester() }
                LaunchedEffect(error) { if (quantityError) quantityView.bringIntoView() }
                Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column(Modifier
                        .fillMaxWidth()
                        .padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.Top) {
                            Column(Modifier.weight(1f)) {
                                Text(product.title, style = MaterialTheme.typography.titleMedium,
                                    maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                Text(product.sku, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(stringResource(R.string.on_hand_pieces, indianNumber(product.quantity)), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(stringResource(R.string.other_carts_pieces, shop.otherCartDemand(cart.id, product.id)), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(stringResource(R.string.quoted_unit_price, indianNumber(line.quotedPriceRupees)), style = MaterialTheme.typography.bodyMedium)
                        ShopTextField(
                            value = draft.quantities[product.id].orEmpty(),
                            onValueChange = { edit(null, product.id, it) },
                            label = stringResource(R.string.cart_pieces_label),
                            supporting = if (quantityError) stringResource(R.string.cart_invalid_quantity) else null,
                            error = if (quantityError) stringResource(R.string.cart_invalid_quantity) else null,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            contentDescription = "Pieces · ${product.title}",
                            modifier = Modifier.bringIntoViewRequester(quantityView),
                        )
                        Text(stringResource(R.string.saved_line_total, indianNumber(line.totalRupees)), style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = { remove(product.id) }, enabled = !busy && !draft.dirty,
                            modifier = Modifier.semantics { contentDescription = "Remove ${product.title}" }) { Text(stringResource(R.string.cart_remove_line)) }
                    }
                }
            }
        }
    }
    ShopGroup {
        Text(stringResource(R.string.saved_cart_total, indianNumber(cart.totalRupees)), style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { liveRegion = LiveRegionMode.Polite })
    }
    ShopListGroup {
        ShopListRow(stringResource(R.string.cart_add_products), supporting = "Search or scan another product", icon = R.drawable.ic_add,
            enabled = !busy && !draft.dirty, onClick = add)
    }
    ShopPrimaryButton(stringResource(R.string.cart_checkout), enabled = !busy && cart.lines.isNotEmpty(), onClick = checkout)
    TextButton(onClick = pause, enabled = !busy, modifier = Modifier
        .fillMaxWidth()
        .heightIn(min = ShopSpacing.touchTarget)) { Text(stringResource(R.string.cart_save_return)) }
    TextButton(onClick = { confirmDiscard = true }, enabled = !busy && !draft.dirty,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ShopSpacing.touchTarget),
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text(stringResource(R.string.cart_discard)) }
    if (confirmDiscard) AlertDialog(onDismissRequest = { if (!busy) confirmDiscard = false },
        title = { Text(stringResource(R.string.discard, cart.name)) }, text = { Text(stringResource(R.string.cart_discard_stock_note)) },
        confirmButton = { TextButton(onClick = { confirmDiscard = false; discard() }, enabled = !busy) { Text(stringResource(R.string.cart_discard_confirm)) } },
        dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text(stringResource(R.string.cart_keep)) } })
}

@Composable
internal fun CartProductPicker(shop: ShopSnapshot, cart: Cart, busy: Boolean, error: ShopError?, loadPhoto: PhotoLoader,
    onChange: () -> Unit, add: (String, String) -> Unit, onScan: () -> Unit = {}) {
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var quantity by rememberSaveable { mutableStateOf("1") }
    var limit by rememberSaveable(query) { mutableIntStateOf(30) }
    val search = remember(shop) { CatalogSearch(shop) }
    val results = remember(search, query) { search.find(ProductFilter(query = query)) }
    val product = shop.products.find { it.id == selected }
    val selectedView = remember { BringIntoViewRequester() }
    LaunchedEffect(selected) { if (selected != null) selectedView.bringIntoView() }
    if (product != null) Column(Modifier.bringIntoViewRequester(selectedView)) { ShopSection(stringResource(R.string.cart_selected_product)) {
        Text(product.title, style = MaterialTheme.typography.titleLarge, maxLines = 3,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        Text(product.sku + " · " + shop.categories.single { it.id == product.categoryId }.name,
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        StockHealthIndicator(product)
        Text(stringResource(R.string.on_hand_pieces, indianNumber(product.quantity)))
        Text(stringResource(R.string.other_carts_pieces, shop.otherCartDemand(cart.id, product.id)))
        val line = cart.lines.find { it.productId == product.id }
        Text(stringResource(R.string.unit_price, indianNumber(line?.quotedPriceRupees ?: product.priceRupees)),
            style = MaterialTheme.typography.titleMedium)
        if (line != null) Text(stringResource(R.string.already_in_this_cart_pieces, indianNumber(line.quantity)),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        ShopTextField(
            quantity,
            { quantity = it; onChange() },
            stringResource(R.string.scanner_pieces_to_add),
            enabled = !busy,
            error = error?.takeIf { it.field == ProductField.CartQuantity }?.message,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
        )
        if (error != null && error.field != ProductField.CartQuantity) Text(error.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        ShopPrimaryButton(stringResource(R.string.scanner_add_to_cart), enabled = !busy, onClick = { add(product.id, quantity) })
    } }
    ShopSearchField(query, { query = it; selected = null; onChange() }, "Search products for cart", enabled = !busy,
        scanLabel = stringResource(R.string.scan_for_sale), onScan = onScan)
    if (results.isEmpty()) Text(stringResource(R.string.manual_no_matching_title), style = MaterialTheme.typography.bodyMedium)
    else {
        ShopSectionHeader(stringResource(R.string.products), supporting = "${results.size} matching")
        ShopListGroup(showDividers = true) {
            results.take(limit).forEach { item ->
                StockProductRow(shop, item, loadPhoto, enabled = !busy) { selected = item.id; quantity = "1"; onChange() }
            }
        }
    }
    if (results.size > limit) ShopSecondaryButton(onClick = { limit += 30 }, modifier = Modifier
        .fillMaxWidth()
        .heightIn(min = ShopSpacing.touchTarget)) { Text(stringResource(R.string.search_show_more)) }
}
