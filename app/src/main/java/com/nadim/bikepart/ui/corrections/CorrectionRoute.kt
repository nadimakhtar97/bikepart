package com.nadim.bikepart.ui.corrections

import com.nadim.bikepart.R

import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.imePadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.Text
import com.nadim.bikepart.ui.components.ShopGroup
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.sync.PrimaryStockNotice
import com.nadim.bikepart.ui.stock.PrimaryStockRequestNotice
import androidx.compose.ui.Modifier
import androidx.compose.material3.Scaffold
import com.nadim.bikepart.ShopError
import com.nadim.bikepart.shop.CorrectionKind
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier

@Composable
internal fun CorrectionRoute(
    product: Product?,
    operationId: String,
    kind: CorrectionKind,
    busy: Boolean,
    error: ShopError?,
    onChange: () -> Unit,
    save: (String, String) -> Unit,
    primaryMode: Boolean = false,
    request: PrimaryStockNotice? = null,
    canCancelRequest: Boolean = false,
    onCancelRequest: () -> Unit = {},
    saveReviewed: ((String, String, Long) -> Unit)? = null,
) {
    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = { ShopRouteAppBar(title = stringResource(kind.label), showBack = true, enabled = !busy) },
    ) { padding ->
        ShopRouteColumn(modifier = Modifier.imePadding(), contentPadding = padding) {
            if (primaryMode && request != null) PrimaryStockRequestNotice(request, busy, canCancelRequest, onCancelRequest)
            else if (product != null) key(operationId) {
                if (!primaryMode) StockCorrectionForm(product, kind, busy, error, onChange = onChange, save = save)
                else {
                    var reviewed by rememberSaveable(product.id) { mutableLongStateOf(product.quantity) }
                    if (reviewed != product.quantity) ShopGroup {
                        Text(stringResource(R.string.primary_stock_review_changed))
                        ShopSecondaryButton(onClick = { reviewed = product.quantity; onChange() }, enabled = !busy) {
                            Text(stringResource(R.string.primary_stock_review_latest))
                        }
                    } else key(reviewed) {
                        StockCorrectionForm(product.copy(quantity = reviewed), kind, busy, error, onChange = onChange,
                            save = { quantity, reason -> saveReviewed?.invoke(quantity, reason, reviewed) }, primaryMode = true)
                    }
                }
            }
        }
    }
}
