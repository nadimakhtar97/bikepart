package com.nadim.bikepart.ui.checkout

import androidx.compose.material3.Scaffold
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.nadim.bikepart.sync.PrimaryCheckoutNotice
import com.nadim.bikepart.ui.components.ShopGroup
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.nadim.bikepart.R
import com.nadim.bikepart.ShopError
import com.nadim.bikepart.shop.Cart
import com.nadim.bikepart.shop.Sale
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.Screen
import com.nadim.bikepart.ui.allows
import com.nadim.bikepart.ui.components.ErrorSnackbar
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier
import com.nadim.bikepart.ui.sales.SaleReceipt

@Composable
internal fun CheckoutRoute(
    shop: ShopSnapshot,
    cart: Cart?,
    sale: Sale?,
    busy: Boolean,
    error: ShopError?,
    onChange: () -> Unit,
    onComplete: (Cart, String, String?) -> Unit,
    onOpenSales: () -> Unit,
    allowReceiptShare: Boolean = true,
    request: PrimaryCheckoutNotice? = null,
    canCancelRequest: Boolean = false,
    onCancelRequest: () -> Unit = {},
    canCloseLostReview: Boolean = false,
    onCloseLostReview: () -> Unit = {},
) {
    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = { ShopRouteAppBar(title = stringResource(R.string.title_cash_checkout), showBack = true, enabled = !busy) },
    ) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            when {
                sale != null -> SaleReceipt(sale, LocalShopMembership.current.allows(Screen.Sales), onOpenSales)
                request != null && (request.frozen || request.state == "terminal-closed") -> {
                    CheckoutRequestNotice(request, busy, canCancelRequest, onCancelRequest, canCloseLostReview, onCloseLostReview)
                    ErrorSnackbar(error?.message)
                }
                cart != null -> {
                    if (request != null && request.state in setOf("rejected", "cancelled"))
                        CheckoutRequestNotice(request, busy, false, {})
                    CashCheckout(shop, cart, busy, error, onChange,
                        allowReceiptShare = allowReceiptShare,
                        complete = { cash, consent -> onComplete(cart, cash, consent) })
                }

                else -> ErrorSnackbar(stringResource(R.string.cart_unavailable), blocking = true)
            }
        }
    }
}

@Composable
private fun CheckoutRequestNotice(request: PrimaryCheckoutNotice, busy: Boolean,
    canCancelRequest: Boolean, onCancelRequest: () -> Unit, canCloseLostReview: Boolean = false, onCloseLostReview: () -> Unit = {}) {
    val title = when (request.state) {
        "unsent", "submit-pending" -> R.string.primary_checkout_sending_request
        "pending" -> R.string.primary_checkout_waiting_primary
        "claimed" -> R.string.primary_checkout_processing
        "confirmed", "applied" -> R.string.primary_checkout_recovering_receipt
        "terminal-closed" -> if (request.rejectionReason == "primary-lost-review") R.string.primary_lost_review_closed else R.string.primary_checkout_already_sold
        "cancelled" -> R.string.primary_checkout_cancelled
        else -> when (request.rejectionReason) {
            "cart-already-sold" -> R.string.primary_checkout_already_sold
            "primary-lost-review" -> R.string.primary_request_lost_review
            else -> R.string.primary_checkout_rejected
        }
    }
    val detail = when (request.rejectionReason) {
        "insufficient-stock" -> R.string.primary_checkout_insufficient_stock
        "permission-denied" -> R.string.primary_checkout_permission_denied
        "cart-already-sold" -> R.string.primary_checkout_already_sold_detail
        "primary-lost-review" -> if (request.state == "terminal-closed") R.string.primary_lost_review_closed_detail else R.string.primary_checkout_lost_review_detail
        "never-admitted" -> R.string.primary_request_never_admitted
        else -> when (request.state) {
            "cancelled" -> R.string.primary_checkout_cancelled_detail
            "rejected" -> R.string.primary_checkout_rejected_detail
            "terminal-closed" -> R.string.primary_checkout_already_sold_detail
            else -> R.string.primary_checkout_pending_detail
        }
    }
    var confirmLostReview by remember(request.requestId, request.state, request.rejectionReason) { mutableStateOf(false) }
    ShopGroup {
        Text(stringResource(title), style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        Text(stringResource(detail), style = MaterialTheme.typography.bodyMedium)
        if (request.canCancel) ShopSecondaryButton(onClick = onCancelRequest,
            enabled = canCancelRequest && !busy) { Text(stringResource(R.string.primary_checkout_cancel_request)) }
        if (request.state == "rejected" && request.rejectionReason == "primary-lost-review")
            ShopSecondaryButton(onClick = { confirmLostReview = true }, enabled = canCloseLostReview && !busy) {
                Text(stringResource(R.string.primary_lost_review_close))
            }
    }
    if (confirmLostReview) AlertDialog(onDismissRequest = { confirmLostReview = false },
        title = { Text(stringResource(R.string.primary_lost_review_close)) },
        text = { Text(stringResource(R.string.primary_lost_review_close_confirmation)) },
        confirmButton = { TextButton(onClick = { confirmLostReview = false; onCloseLostReview() }, enabled = canCloseLostReview && !busy) {
            Text(stringResource(R.string.primary_lost_review_confirm_close))
        } }, dismissButton = { TextButton(onClick = { confirmLostReview = false }) { Text(stringResource(R.string.cancel)) } })
}
