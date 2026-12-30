package com.nadim.bikepart.ui.stock

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.nadim.bikepart.R
import com.nadim.bikepart.sync.PrimaryStockNotice
import com.nadim.bikepart.ui.components.ShopGroup
import com.nadim.bikepart.ui.components.ShopSecondaryButton

@Composable
internal fun PrimaryStockRequestNotice(request: PrimaryStockNotice, busy: Boolean, canCancel: Boolean, onCancel: () -> Unit) {
    val title = when (request.state) {
        "unsent", "submit-pending" -> R.string.primary_checkout_sending_request
        "pending" -> R.string.primary_checkout_waiting_primary
        "claimed" -> R.string.primary_checkout_processing
        "confirmed" -> R.string.primary_stock_confirmed
        "cancelled" -> R.string.primary_checkout_cancelled
        else -> R.string.primary_stock_rejected
    }
    val detail = when (request.rejectionReason) {
        "stock-changed" -> R.string.primary_stock_review_changed
        "permission-denied" -> R.string.primary_stock_permission_denied
        "product-unavailable" -> R.string.primary_stock_product_unavailable
        "insufficient-stock" -> R.string.primary_checkout_insufficient_stock
        else -> when (request.state) {
            "confirmed" -> R.string.primary_stock_confirmed_detail
            "cancelled" -> R.string.primary_stock_cancelled_detail
            "rejected" -> R.string.primary_stock_rejected_detail
            else -> R.string.primary_stock_pending_detail
        }
    }
    ShopGroup {
        Text(stringResource(title), style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        Text(stringResource(detail), style = MaterialTheme.typography.bodyMedium)
        if (request.canCancel) ShopSecondaryButton(onClick = onCancel, enabled = canCancel && !busy) {
            Text(stringResource(R.string.primary_checkout_cancel_request))
        }
    }
}
