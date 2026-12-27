package com.nadim.bikepart.ui.carts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import com.nadim.bikepart.CartDraft
import com.nadim.bikepart.R
import com.nadim.bikepart.ShopError
import com.nadim.bikepart.shop.canIncreaseDraftQuantity
import com.nadim.bikepart.shop.Cart
import com.nadim.bikepart.shop.CustomerContact
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.indianNumber
import com.nadim.bikepart.ui.components.ShopGroup
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPanel
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopListRow
import com.nadim.bikepart.ui.components.ShopMenuAction
import com.nadim.bikepart.ui.components.ShopOverflowMenu
import com.nadim.bikepart.ui.components.ShopQuantityStepper
import com.nadim.bikepart.ui.components.ShopSectionHeader
import com.nadim.bikepart.ui.components.ShopTextField
import com.nadim.bikepart.ui.theme.ShopSpacing
import java.math.BigInteger

@Composable
internal fun CartEditor(shop: ShopSnapshot, cart: Cart, draft: CartDraft, busy: Boolean, error: ShopError?,
    edit: (String) -> Unit, add: () -> Unit, retry: () -> Unit, reload: () -> Unit,
    editPhone: (String) -> Unit, step: (String, Int) -> Unit,
    editAddress: ((String) -> Unit)? = null,
    customerSuggestions: List<CustomerContact> = emptyList(),
    selectCustomerContact: (CustomerContact) -> Unit = {},
    removeProduct: (String) -> Unit,
) {
    val errorView = remember { BringIntoViewRequester() }
    LaunchedEffect(error) { if (error != null) errorView.bringIntoView() }
    if (cart.lines.isEmpty()) Text(stringResource(R.string.cart_no_products), style = MaterialTheme.typography.bodyMedium)
    else {
        val pieces = cart.lines.sumOf { it.quantity.toBigInteger() }
        ShopSectionHeader(stringResource(R.string.sales_items), supporting = stringResource(R.string.editor_summary,
            pluralStringResource(R.plurals.editor_products, cart.lines.size, cart.lines.size),
            pluralStringResource(R.plurals.editor_pieces, if (pieces == BigInteger.ONE) 1 else 2, pieces.toString())))
        ShopListGroup {
            cart.lines.forEachIndexed { index, line ->
                key(line.productId) {
                    val product = shop.products.single { it.id == line.productId }
                    val quantity = draft.quantities[product.id]?.toLongOrNull() ?: line.quantity
                    ShopListPanel(ShopListPosition(index, cart.lines.size)) {
                        Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                                Text(product.title, modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.titleMedium)
                                ShopOverflowMenu(
                                    label = stringResource(R.string.cart_product_actions, product.title),
                                    enabled = quantity > 0,
                                    actions = listOf(ShopMenuAction(
                                        stringResource(R.string.cart_remove_product), R.drawable.ic_close,
                                        onClick = { removeProduct(product.id) },
                                    )),
                                )
                            }
                            Text(stringResource(R.string.editor_price, indianNumber(line.quotedPriceRupees)))
                            if (product.deleted) Text(stringResource(R.string.product_lifecycle_cart_deleted),
                                color = MaterialTheme.colorScheme.error)
                            ShopQuantityStepper(product.title, quantity, product.canIncreaseDraftQuantity(quantity)) { delta ->
                                step(product.id, delta)
                            }
                            Text(stringResource(
                                if (quantity == line.quantity) R.string.editor_product_total else R.string.editor_saved_product_total,
                                indianNumber(line.totalRupees)), style = MaterialTheme.typography.titleSmall)
                        }
                    }
                }
            }
        }
    }
    ShopListGroup {
        ShopListRow(stringResource(R.string.cart_add_products),
            supporting = stringResource(R.string.cart_add_products_supporting), icon = R.drawable.ic_add,
            enabled = !busy && !draft.dirty, onClick = add)
    }
    ShopGroup {
        // Autosave buffers typing while a commit is pending; structural actions wait.
        ShopTextField(draft.customer, edit, stringResource(R.string.cart_customer_label))
        ShopTextField(draft.phone, editPhone, stringResource(R.string.cart_phone),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone))
        if (editAddress != null) {
            if (customerSuggestions.isNotEmpty() && !draft.stale) {
                ShopSectionHeader(stringResource(R.string.cart_contact_suggestions))
                ShopListGroup {
                    customerSuggestions.forEachIndexed { index, contact ->
                        key(contact.phone) {
                            val number = "+${contact.phone}"
                            ShopListRow(
                                title = contact.name.ifBlank { number },
                                supporting = listOf(number.takeIf { contact.name.isNotBlank() }, contact.address.takeIf { it.isNotBlank() })
                                    .filterNotNull().joinToString(" · ").ifBlank { null },
                                position = ShopListPosition(index, customerSuggestions.size),
                                onClick = { selectCustomerContact(contact) },
                            )
                        }
                    }
                }
            }
            ShopTextField(draft.address, editAddress, stringResource(R.string.cart_customer_address))
        }
        val status = when {
            draft.stale -> R.string.cart_draft_stale_status
            error != null -> R.string.cart_changes_not_saved
            busy -> R.string.cart_saving
            draft.dirty -> R.string.cart_unsaved_changes
            else -> R.string.cart_saved
        }
        Text(stringResource(status), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall,
            color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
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
            val title = shop.products.find { it.id == error.definitionId }?.title
            if (title != null) Text(title, style = MaterialTheme.typography.titleSmall)
            Text(error.message, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                TextButton(onClick = retry, enabled = !busy) { Text(stringResource(R.string.cart_retry_saving)) }
                TextButton(onClick = reload, enabled = !busy) { Text(stringResource(R.string.cart_reload_saved)) }
            }
        }
    }
}
