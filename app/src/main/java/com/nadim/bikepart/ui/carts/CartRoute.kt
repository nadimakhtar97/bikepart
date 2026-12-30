package com.nadim.bikepart.ui.carts

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Scaffold
import com.nadim.bikepart.CartDraft
import com.nadim.bikepart.R
import com.nadim.bikepart.ShopError
import com.nadim.bikepart.shop.availableForSelection
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.CustomerContact
import com.nadim.bikepart.shop.indianNumber
import com.nadim.bikepart.shop.isForeignOrigin
import com.nadim.bikepart.ui.theme.ShopSpacing
import com.nadim.bikepart.ui.theme.shopIconVector
import com.nadim.bikepart.ui.components.ErrorSnackbar
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier

@Composable
internal fun CartRoute(
    shop: ShopSnapshot,
    draft: CartDraft?,
    busy: Boolean,
    error: ShopError?,
    edit: (String) -> Unit,
    editPhone: (String) -> Unit,
    step: (String, Int) -> Unit,
    addProduct: () -> Unit,
    retry: () -> Unit,
    reload: () -> Unit,
    checkout: () -> Unit,
    editAddress: ((String) -> Unit)? = null,
    customerSuggestions: List<CustomerContact> = emptyList(),
    selectCustomerContact: (CustomerContact) -> Unit = {},
    removeProduct: (String) -> Unit,
) {
    val cart = draft?.cart
    val density = LocalDensity.current
    val needsEditingSpace = WindowInsets.ime.getBottom(density) > 0
    val originLocked = cart?.isForeignOrigin(shop.localOriginDeviceId) == true
    val unavailableLines = cart?.lines?.any { line ->
        shop.products.find { it.id == line.productId }?.availableForSelection != true
    } == true
    val cartTitle = cart?.let {
        if (it.isForeignOrigin(shop.localOriginDeviceId)) {
            stringResource(R.string.cart_number_with_origin, it.displayNumber, stringResource(R.string.cart_origin_other_phone))
        } else {
            stringResource(R.string.cart_3, it.displayNumber)
        }
    }
    val footer: @Composable () -> Unit = {
        if (cart != null && draft != null) {
            CartAddItemsAction(enabled = !busy && !draft.dirty, onAdd = addProduct)
            if (originLocked) Text(
                stringResource(R.string.cart_origin_checkout_only),
                modifier = Modifier.testTag("cart-origin-checkout-blocked").semantics { liveRegion = LiveRegionMode.Polite },
            )
            CartCheckoutBar(cart.totalRupees,
                enabled = !busy && !originLocked && cart.lines.isNotEmpty() && !unavailableLines,
                checkout = checkout)
        }
    }
    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = {
            ShopRouteAppBar(
                title = cartTitle ?: stringResource(R.string.title_unfinished_bill),
                showBack = true,
                enabled = !busy,
            )
        },
        bottomBar = { if (!needsEditingSpace) Column { footer() } },
    ) { padding ->
        ShopRouteColumn(modifier = Modifier.imePadding(), contentPadding = padding) {
            if (draft == null || cart == null) {
                ErrorSnackbar(stringResource(R.string.cart_unavailable), blocking = true)
            } else {
                if (unavailableLines) Text(
                    stringResource(R.string.product_lifecycle_checkout_blocked),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                CartEditor(shop, cart, draft, busy, error, edit, retry, reload, editPhone, step,
                    editAddress = editAddress.takeUnless { originLocked },
                    customerSuggestions = if (originLocked) emptyList() else customerSuggestions,
                    selectCustomerContact = selectCustomerContact,
                    removeProduct = removeProduct)
                if (needsEditingSpace) footer()
            }
        }
    }
}

/** Part of the measured footer, so the scrollable draft never lies under either action. */
@Composable
private fun CartAddItemsAction(enabled: Boolean, onAdd: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(
                Modifier.widthIn(max = ShopSpacing.formWidth).fillMaxWidth()
                    .padding(horizontal = ShopSpacing.content, vertical = ShopSpacing.small),
                contentAlignment = Alignment.CenterEnd,
            ) {
                val colors = MaterialTheme.colorScheme
                val container = if (enabled) colors.primary else colors.onSurface.copy(alpha = .12f)
                // Material 3 FAB has no enabled argument. Preserve the original write guard
                // and expose the disabled state to touch and accessibility users.
                ExtendedFloatingActionButton(
                    onClick = { if (enabled) onAdd() },
                    modifier = Modifier.semantics { if (!enabled) disabled() },
                    containerColor = container,
                    contentColor = if (enabled) contentColorFor(container) else colors.onSurface.copy(alpha = .38f),
                    elevation = if (enabled) FloatingActionButtonDefaults.elevation()
                        else FloatingActionButtonDefaults.elevation(defaultElevation = 0.dp, pressedElevation = 0.dp,
                            focusedElevation = 0.dp, hoveredElevation = 0.dp),
                ) {
                    // The shared content overload retains the text as the accessible
                    // label; the icon/text overload intentionally hides text semantics.
                    Icon(shopIconVector(R.drawable.ic_add), contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.cart_add_products))
                }
            }
        }
    }
}

@Composable
private fun CartCheckoutBar(totalRupees: Long, enabled: Boolean, checkout: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            BoxWithConstraints(
                Modifier.widthIn(max = ShopSpacing.formWidth).fillMaxWidth().padding(ShopSpacing.content),
            ) {
                val totalLabel = stringResource(R.string.saved_cart_total, indianNumber(totalRupees))
                val totalStyle = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold)
                val density = LocalDensity.current
                val halfWidth = (maxWidth - ShopSpacing.content) / 2
                val amountWidth = rememberTextMeasurer().measure(stringResource(R.string.rupee_amount, indianNumber(totalRupees)), totalStyle, softWrap = false).size.width
                val stack = maxWidth < 320.dp || density.fontScale >= 1.5f || amountWidth > with(density) { halfWidth.toPx() }
                val total: @Composable (Modifier) -> Unit = { modifier ->
                    CartSavedAmount(stringResource(R.string.cart_saved_total_label),
                        stringResource(R.string.rupee_amount, indianNumber(totalRupees)), totalLabel,
                        modifier = modifier, announce = true)
                }
                if (stack) {
                    Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                        total(Modifier.fillMaxWidth())
                        ShopPrimaryButton(stringResource(R.string.cart_checkout), enabled = enabled, onClick = checkout)
                    }
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ShopSpacing.content),
                    ) {
                        total(Modifier.weight(1f))
                        ShopPrimaryButton(
                            stringResource(R.string.cart_checkout),
                            modifier = Modifier.weight(1f),
                            enabled = enabled,
                            onClick = checkout,
                        )
                    }
                }
            }
        }
    }
}

/** Read each split label and value as the original complete saved-amount announcement. */
@Composable
internal fun CartSavedAmount(label: String, amount: String, spoken: String,
    modifier: Modifier = Modifier, alignment: Alignment.Horizontal = Alignment.Start, announce: Boolean = false) {
    Column(modifier.clearAndSetSemantics {
        text = AnnotatedString(spoken)
        if (announce) liveRegion = LiveRegionMode.Polite
    }, horizontalAlignment = alignment) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(amount, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
    }
}
