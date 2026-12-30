package com.nadim.bikepart.ui.receiving

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.nadim.bikepart.R
import com.nadim.bikepart.ShopError
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.ProductField
import com.nadim.bikepart.shop.StockArrival
import com.nadim.bikepart.shop.indianNumber
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopListRow
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopSection
import com.nadim.bikepart.ui.components.ShopTextField

@Composable
internal fun StockArrivalForm(product: Product, busy: Boolean, error: ShopError?, onChange: () -> Unit, save: (String, String, String?) -> Unit, primaryMode: Boolean = false) {
    var pieces by rememberSaveable { mutableStateOf("") }
    var cost by rememberSaveable { mutableStateOf(product.buyingPriceRupees.toString()) }
    val initialSellingPrice = rememberSaveable { product.priceRupees.toString() }
    var sellingPrice by rememberSaveable { mutableStateOf(initialSellingPrice) }
    ShopSection(stringResource(R.string.arrival_details)) {
        Text(product.title, style = MaterialTheme.typography.titleLarge)
        Text(stringResource(R.string.current_stock_pieces, indianNumber(product.quantity)), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(if (primaryMode) R.string.primary_stock_form_help else R.string.arrival_save_note), style = MaterialTheme.typography.bodyMedium)
        ShopTextField(
            pieces,
            { pieces = it; onChange() },
            stringResource(R.string.arrival_received_pieces),
            enabled = !busy,
            error = error?.takeIf { it.field == ProductField.ArrivalQuantity }?.message,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
        )
        ShopTextField(
            cost,
            { cost = it; onChange() },
            stringResource(R.string.form_buying_price_label),
            enabled = !busy,
            error = error?.takeIf { it.field == ProductField.PurchaseCost }?.message,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )

        ShopTextField(
            sellingPrice,
            { sellingPrice = it; onChange() },
            stringResource(R.string.form_selling_price_label),
            enabled = !busy,
            error = error?.takeIf { it.field == ProductField.SellingPrice }?.message,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )

        ShopPrimaryButton(stringResource(if (primaryMode) R.string.primary_stock_submit else R.string.arrival_save), enabled = !busy) {
            save(pieces, cost, sellingPrice.takeUnless { it == initialSellingPrice })
        }
    }
}

@Composable
internal fun ArrivalHistory(arrivals: List<StockArrival>) {
    ShopListGroup {
        arrivals.forEachIndexed { index, arrival ->
            ShopListRow(
                title = java.text.DateFormat.getDateTimeInstance()
                    .format(java.util.Date(arrival.recordedAt)),
                supporting = if (arrival.historyCostVerified) stringResource(
                    R.string.arrival_received_summary,
                    indianNumber(arrival.quantity),
                    indianNumber(arrival.unitCostRupees)
                ) else stringResource(R.string.arrival_received_cost_unavailable, indianNumber(arrival.quantity)),
                status = {
                    Text(
                        stringResource(
                            R.string.arrival_stock_change,
                            indianNumber(arrival.previousBalance),
                            indianNumber(arrival.resultingBalance)
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                position = ShopListPosition(index, arrivals.size),
            )
        }
    }
}
