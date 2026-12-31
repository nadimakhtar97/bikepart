package com.nadim.bikepart.ui.carts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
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
import com.nadim.bikepart.ui.components.ShopStatusChip
import com.nadim.bikepart.ui.theme.shopIconVector
import com.nadim.bikepart.ui.theme.ShopSpacing
import java.math.BigInteger

@Composable
internal fun CartEditor(shop: ShopSnapshot, cart: Cart, draft: CartDraft, busy: Boolean, error: ShopError?,
    edit: (String) -> Unit, retry: () -> Unit, reload: () -> Unit,
    editPhone: (String) -> Unit, step: (String, Int) -> Unit,
    editAddress: ((String) -> Unit)? = null,
    customerSuggestions: List<CustomerContact> = emptyList(),
    selectCustomerContact: (CustomerContact) -> Unit = {},
    removeProduct: (String) -> Unit,
) {
    val errorView = remember { BringIntoViewRequester() }
    LaunchedEffect(error) { if (error != null) errorView.bringIntoView() }
    CartDraftSaveStatus(draft, busy, error)
    if (cart.stockReductions.isNotEmpty()) {
        ShopGroup(
            title = stringResource(R.string.cart_stock_changes),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            spacing = ShopSpacing.small,
        ) {
            // The saved notice includes rows reduced to zero, even when their cart lines are gone.
            cart.stockReductions.forEach { (productId, quantity) ->
                val title = shop.products.find { it.id == productId }?.title
                    ?: stringResource(R.string.cart_stock_reduced_unknown_product)
                val pieces = pluralStringResource(R.plurals.editor_pieces,
                    if (quantity == 1L) 1 else 2, indianNumber(quantity))
                Text(stringResource(R.string.cart_stock_reduced, title, pieces),
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    if (cart.lines.isEmpty()) Text(stringResource(R.string.cart_no_products), style = MaterialTheme.typography.bodyMedium)
    else {
        val pieces = cart.lines.sumOf { it.quantity.toBigInteger() }
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(ShopSpacing.tiny),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.sales_items), style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
            Text(stringResource(R.string.editor_summary,
                pluralStringResource(R.plurals.editor_products, cart.lines.size, cart.lines.size),
                pluralStringResource(R.plurals.editor_pieces, if (pieces == BigInteger.ONE) 1 else 2, pieces.toString())),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        ShopListGroup {
            cart.lines.forEachIndexed { index, line ->
                key(line.productId) {
                    val product = shop.products.single { it.id == line.productId }
                    val quantity = draft.quantities[product.id]?.toLongOrNull() ?: line.quantity
                    ShopListPanel(ShopListPosition(index, cart.lines.size)) {
                        Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(ShopSpacing.tiny)) {
                                    Text(product.title, style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold)
                                    Text(stringResource(R.string.editor_price, indianNumber(line.quotedPriceRupees)),
                                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                ShopOverflowMenu(
                                    label = stringResource(R.string.cart_product_actions, product.title),
                                    enabled = quantity > 0,
                                    actions = listOf(ShopMenuAction(
                                        stringResource(R.string.cart_remove_product), R.drawable.ic_close,
                                        onClick = { removeProduct(product.id) },
                                    )),
                                )
                            }
                            if (product.deleted) Text(stringResource(R.string.product_lifecycle_cart_deleted),
                                color = MaterialTheme.colorScheme.error)
                            CartLineQuantityAndTotal(
                                product = product.title,
                                quantity = quantity,
                                canIncrease = product.canIncreaseDraftQuantity(quantity),
                                savedQuantity = line.quantity,
                                savedTotal = line.totalRupees,
                                step = { delta -> step(product.id, delta) },
                            )
                        }
                    }
                }
            }
        }
    }
    ShopGroup(spacing = ShopSpacing.small) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small),
            verticalArrangement = Arrangement.spacedBy(ShopSpacing.tiny), itemVerticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.cart_customer_details), style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
            ShopStatusChip(stringResource(R.string.optional))
        }
        // Autosave buffers typing while a commit is pending; structural actions wait.
        ShopTextField(draft.customer, edit, stringResource(R.string.cart_customer_name_short),
            contentDescription = stringResource(R.string.cart_customer_label), leadingIcon = R.drawable.ic_person)
        ShopTextField(draft.phone, editPhone, stringResource(R.string.cart_customer_phone_short),
            contentDescription = stringResource(R.string.cart_phone), leadingIcon = R.drawable.ic_phone,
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
            ShopTextField(draft.address, editAddress, stringResource(R.string.cart_customer_address_short),
                contentDescription = stringResource(R.string.cart_customer_address), leadingIcon = R.drawable.ic_location)
        }
    }
    Text(stringResource(R.string.cart_auto_save_hint), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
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

/** The single save-state announcement stays honest even while the user is typing. */
@Composable
private fun CartDraftSaveStatus(draft: CartDraft, busy: Boolean, error: ShopError?) {
    val status = when {
        draft.stale -> R.string.cart_draft_stale_status
        error != null -> R.string.cart_changes_not_saved
        busy -> R.string.cart_saving
        draft.dirty -> R.string.cart_unsaved_changes
        else -> R.string.cart_saved
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ShopSpacing.tiny, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically) {
        if (status == R.string.cart_saved) Icon(shopIconVector(R.drawable.ic_check), contentDescription = null,
            modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        Text(stringResource(status), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium,
            color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Align the saved amount with the stepper when it fits; stack before either can be squeezed. */
@Composable
private fun CartLineQuantityAndTotal(product: String, quantity: Long, canIncrease: Boolean,
    savedQuantity: Long, savedTotal: Long, step: (Int) -> Unit) {
    val committed = quantity == savedQuantity
    val formatted = indianNumber(savedTotal)
    val label = stringResource(if (committed) R.string.cart_item_total_label else R.string.cart_saved_item_total_label)
    val amount = stringResource(R.string.rupee_amount, formatted)
    val spoken = stringResource(if (committed) R.string.editor_product_total else R.string.editor_saved_product_total, formatted)
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val amountStyle = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold)
    val labelStyle = MaterialTheme.typography.bodySmall
    val quantityStyle = MaterialTheme.typography.titleMedium
    // Match the shared stepper's two 48dp targets, 32dp value padding and dividers.
    val quantityWidth = measurer.measure(indianNumber(quantity), quantityStyle, softWrap = false).size.width
    val totalWidth = maxOf(measurer.measure(label, labelStyle, softWrap = false).size.width,
        measurer.measure(amount, amountStyle, softWrap = false).size.width)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stack = density.fontScale >= 1.5f || with(density) {
            (ShopSpacing.touchTarget * 2 + 34.dp + ShopSpacing.medium).toPx() + quantityWidth + totalWidth > maxWidth.toPx()
        }
        if (stack) Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
            ShopQuantityStepper(product, quantity, canIncrease, step)
            CartSavedAmount(label, amount, spoken)
        } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            ShopQuantityStepper(product, quantity, canIncrease, step)
            CartSavedAmount(label, amount, spoken, alignment = Alignment.End)
        }
    }
}
