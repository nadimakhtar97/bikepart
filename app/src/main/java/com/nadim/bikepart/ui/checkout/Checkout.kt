package com.nadim.bikepart.ui.checkout

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.R
import com.nadim.bikepart.ShopError
import com.nadim.bikepart.shop.availableForSelection
import com.nadim.bikepart.shop.Cart
import com.nadim.bikepart.shop.ProductField
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.indianNumber
import com.nadim.bikepart.ui.components.ShopGroup
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopListRow
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.components.ShopTextField
import com.nadim.bikepart.ui.theme.ShopSpacing

@Composable
internal fun CashCheckout(
    shop: ShopSnapshot,
    cart: Cart, busy: Boolean,
    error: ShopError?,
    onChange: () -> Unit,
    allowReceiptShare: Boolean,
    complete: (String, String?) -> Unit
) {

    val unavailableLines = cart.lines.any { line ->
        shop.products.find { it.id == line.productId }?.availableForSelection != true
    }
    var cash by rememberSaveable(cart.id) { mutableStateOf("") }
    val recipient = if (allowReceiptShare) com.nadim.bikepart.receipt.whatsappRecipient(cart.customerPhone) else null
    // Consent is for this exact recipient and this explicit checkout, not a saved preference.
    var whatsappConsent by remember(cart.id, recipient) { mutableStateOf(false) }
    val tender = cash.trim().takeIf { it.matches(Regex("[0-9]+")) }?.toLongOrNull()
    val tenderError = error?.takeIf { it.field == ProductField.CashReceived }?.message
        ?: if (tender != null && tender < cart.totalRupees) {
            stringResource(R.string.cash_received_must_cover_the_whole)
        } else {
            null
        }

    ShopGroup(spacing = ShopSpacing.small) {
        if (cart.customer.isNotEmpty()) Text(cart.customer, style = MaterialTheme.typography.titleMedium)
        ShopListGroup {
            cart.lines.forEachIndexed { index, line ->
                val product = shop.products.single { it.id == line.productId }
                ShopListRow(
                    product.title,
                    supporting = stringResource(
                        R.string.checkout_quantity_price,
                        pluralStringResource(R.plurals.editor_pieces, if (line.quantity == 1L) 1 else 2, indianNumber(line.quantity)),
                        indianNumber(line.quotedPriceRupees),
                    ),
                    meta = stringResource(R.string.rupee_amount, indianNumber(line.totalRupees)),
                    position = ShopListPosition(index, cart.lines.size),
                    minHeight = 72.dp
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text(stringResource(R.string.cart_total, indianNumber(cart.totalRupees)), style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }

    if (unavailableLines) Text(
        stringResource(R.string.product_lifecycle_checkout_blocked),
        color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
    ShopGroup(stringResource(R.string.cash_payment)) {
        ShopTextField(
            value = cash,
            onValueChange = { cash = it; onChange() },
            label = stringResource(R.string.cash_received),
            enabled = !busy,
            supporting = tenderError,
            error = tenderError,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        ShopSecondaryButton(onClick = { cash = cart.totalRupees.toString(); onChange() }, enabled = !busy,
            modifier = Modifier.heightIn(min = ShopSpacing.touchTarget)) { Text(stringResource(R.string.exact_amount)) }
        if (tenderError == null) {
            Text(
                if (tender != null && tender >= cart.totalRupees) {
                    stringResource(R.string.change, indianNumber(Math.subtractExact(tender, cart.totalRupees)))
                } else {
                    stringResource(R.string.enter_enough_cash_to_calculate_change)
                },
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.titleMedium,
            )
        }
    }

    if (recipient != null) {
        ShopGroup {
            Row(
                Modifier.fillMaxWidth().heightIn(min = ShopSpacing.touchTarget)
                    .toggleable(value = whatsappConsent, enabled = !busy, role = Role.Checkbox,
                        onValueChange = { whatsappConsent = it }),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small),
            ) {
                Checkbox(checked = whatsappConsent, enabled = !busy, onCheckedChange = null)
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.receipt_whatsapp_consent), style = MaterialTheme.typography.bodyLarge)
                    Text(stringResource(R.string.receipt_whatsapp_consent_details, "+$recipient"),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    } else if (allowReceiptShare && cart.customerPhone.isNotBlank()) {
        Text(stringResource(R.string.receipt_whatsapp_invalid_phone),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    ShopPrimaryButton(if (busy) stringResource(R.string.saving_sale) else stringResource(R.string.complete_cash_sale), enabled = !busy && !unavailableLines,
        onClick = { complete(cash, recipient.takeIf { whatsappConsent }) })
}
