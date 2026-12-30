package com.nadim.bikepart.ui.corrections

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.R
import com.nadim.bikepart.ShopError
import com.nadim.bikepart.shop.CorrectionKind
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.ProductField
import com.nadim.bikepart.shop.StockCorrection
import com.nadim.bikepart.shop.indianNumber
import com.nadim.bikepart.ui.components.ShopGroup
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopListRow
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopTextField
import java.text.DateFormat
import java.util.Date

@Composable
internal fun StockCorrectionForm(product: Product, kind: CorrectionKind, busy: Boolean, error: ShopError?, onChange: () -> Unit, save: (String, String) -> Unit, primaryMode: Boolean = false) {
    var quantity by rememberSaveable { mutableStateOf("") }
    var reason by rememberSaveable { mutableStateOf("") }
    // The app bar already names the correction, so the group starts with the product.
    ShopGroup {
        Text(product.title, style = MaterialTheme.typography.titleLarge)
        Text(stringResource(R.string.current_stock_pieces, indianNumber(product.quantity)), style = MaterialTheme.typography.titleMedium)
        Text(if (kind == CorrectionKind.PhysicalCount) stringResource(R.string.correction_physical_count_note) else stringResource(R.string.correction_remove_note, stringResource(kind.label).lowercase()), style = MaterialTheme.typography.bodyMedium)
        ShopTextField(
            quantity,
            { quantity = it; onChange() },
            label = if (kind == CorrectionKind.PhysicalCount) stringResource(R.string.correction_counted_pieces) else stringResource(R.string.correction_pieces_to_remove),
            enabled = !busy,
            error = error?.takeIf { it.field == ProductField.CorrectionQuantity }?.message,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
        )
        ShopTextField(
            reason,
            { reason = it; onChange() },
            stringResource(R.string.correction_reason),
            enabled = !busy,
            error = error?.takeIf { it.field == ProductField.CorrectionReason }?.message,
            singleLine = false,
        )
        if (primaryMode) Text(stringResource(R.string.primary_stock_form_help), style = MaterialTheme.typography.bodyMedium)
        ShopPrimaryButton(stringResource(if (primaryMode) R.string.primary_stock_submit else R.string.correction_save), enabled = !busy, onClick = { save(quantity, reason) })
    }
}

@Composable
internal fun CorrectionHistory(corrections: List<StockCorrection>) {
    ShopListGroup {
        corrections.forEachIndexed { index, event ->
            val movement = event.movement
            ShopListRow(
                title = stringResource(event.kind.label) + " · " + DateFormat.getDateTimeInstance(
                    DateFormat.MEDIUM,
                    DateFormat.SHORT
                ).format(Date(event.recordedAt)),
                supporting = event.reason,
                status = {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            stringResource(
                                R.string.arrival_stock_change,
                                indianNumber(event.previousBalance),
                                indianNumber(event.resultingBalance)
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            when {
                                movement == null -> stringResource(R.string.correction_no_stock_change, indianNumber(event.quantity))
                                movement < 0 -> stringResource(R.string.correction_removed_pieces, indianNumber(-movement))
                                else -> stringResource(R.string.correction_added_pieces, indianNumber(movement))
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                position = ShopListPosition(index, corrections.size),
                wrapText = true,
            )
        }
    }
}
