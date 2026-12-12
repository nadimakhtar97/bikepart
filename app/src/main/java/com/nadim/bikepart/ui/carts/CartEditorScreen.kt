package com.nadim.bikepart.ui.carts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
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
import com.nadim.bikepart.shop.availableForSelection
import com.nadim.bikepart.shop.Cart
import com.nadim.bikepart.shop.ProductField
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.indianNumber
import com.nadim.bikepart.shop.otherCartDemand
import com.nadim.bikepart.ui.components.ShopGroup
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPanel
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopListRow
import com.nadim.bikepart.ui.components.ShopSectionHeader
import com.nadim.bikepart.ui.components.ShopStatusChip
import com.nadim.bikepart.ui.components.ShopStatusTone
import com.nadim.bikepart.ui.components.ShopTextField
import com.nadim.bikepart.ui.theme.ShopSpacing

@Composable
internal fun CartEditor(shop: ShopSnapshot, cart: Cart, draft: CartDraft, busy: Boolean, error: ShopError?,
    edit: (String?, String?, String?) -> Unit, add: () -> Unit, dismissStockNotice: () -> Unit,
    retry: () -> Unit, reload: () -> Unit,
    pause: () -> Unit = {}, remove: (String) -> Unit = {}, discard: () -> Unit = {}, checkout: () -> Unit = {},
    showCartTotal: Boolean = true) {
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
            Text(when {
                draft.stale -> stringResource(R.string.cart_draft_stale_status)
                busy -> "Saving cart…"
                error != null -> "Changes not saved"
                draft.dirty -> "Unsaved changes."
                else -> "Saved on this phone"
            },
                modifier = Modifier
                    .weight(1f)
                    .semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            ShopStatusChip(when {
                draft.stale -> stringResource(R.string.cart_draft_stale_status)
                error != null -> "Not saved"
                busy -> "Saving"
                draft.dirty -> "Unsaved"
                else -> "Saved"
            }, when {
                draft.stale -> ShopStatusTone.Warning
                error != null -> ShopStatusTone.Danger
                draft.dirty || busy -> ShopStatusTone.Warning
                else -> ShopStatusTone.Success
            })
        }
    }
    if (draft.stale) ShopGroup {
        Column(
            Modifier.testTag("cart-draft-stale").semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(ShopSpacing.small),
        ) {
            Text(
                stringResource(R.string.cart_draft_stale_remote_changed),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                TextButton(onClick = retry, enabled = !busy, modifier = Modifier.testTag("cart-draft-retry")) {
                    Text(stringResource(R.string.cart_retry_saving))
                }
                TextButton(onClick = reload, enabled = !busy, modifier = Modifier.testTag("cart-draft-reload")) {
                    Text(stringResource(R.string.cart_reload_saved))
                }
            }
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
        ShopListGroup {
            cart.lines.forEachIndexed { index, line ->
                key(line.productId) {
                    val product = shop.products.single { it.id == line.productId }
                    val quantityError = error?.field == ProductField.CartQuantity && error.definitionId == product.id
                    val quantityView = remember(product.id) { BringIntoViewRequester() }
                    LaunchedEffect(error) { if (quantityError) quantityView.bringIntoView() }
                    ShopListPanel(ShopListPosition(index, cart.lines.size)) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.Top) {
                                Column(Modifier.weight(1f)) {
                                    Text(product.title, style = MaterialTheme.typography.titleMedium,
                                        maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                }
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(stringResource(R.string.on_hand_pieces, indianNumber(product.quantity)), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(stringResource(R.string.other_carts_pieces, shop.otherCartDemand(cart.id, product.id)), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text(stringResource(R.string.quoted_unit_price, indianNumber(line.quotedPriceRupees)), style = MaterialTheme.typography.bodyMedium)
                            if (product.deleted) Text(
                                stringResource(R.string.product_lifecycle_cart_deleted),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                            ShopTextField(
                                enabled = product.availableForSelection,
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
                            val removeLabel = stringResource(R.string.product_lifecycle_remove, product.title)
                            TextButton(onClick = { remove(product.id) }, enabled = !busy && !draft.dirty,
                                modifier = Modifier.semantics { contentDescription = removeLabel }) { Text(stringResource(R.string.cart_remove_line)) }
                        }
                    }
                }
            }
        }
    }

    if (showCartTotal) ShopGroup {
        Text(stringResource(R.string.saved_cart_total, indianNumber(cart.totalRupees)), style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { liveRegion = LiveRegionMode.Polite })
    }

    ShopListGroup {
        ShopListRow(stringResource(R.string.cart_add_products), supporting = "Search or scan another product", icon = R.drawable.ic_add,
            enabled = !busy && !draft.dirty, onClick = add)
    }

    if (confirmDiscard) AlertDialog(onDismissRequest = { if (!busy) confirmDiscard = false },
        title = { Text(stringResource(R.string.discard, cart.name)) }, text = { Text(stringResource(R.string.cart_discard_stock_note)) },
        confirmButton = { TextButton(onClick = { confirmDiscard = false; discard() }, enabled = !busy) { Text(stringResource(R.string.cart_discard_confirm)) } },
        dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text(stringResource(R.string.cart_keep)) } })
}
