package com.nadim.bikepart.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.indianNumber

@Composable
internal fun ShopQuantityStepper(
    product: String, quantity: Long, canIncrease: Boolean, onStep: (Int) -> Unit,
) {
    val less = stringResource(R.string.cart_decrease_quantity, product)
    val more = stringResource(R.string.cart_increase_quantity, product)
    val pieces = pluralStringResource(R.plurals.editor_pieces, if (quantity == 1L) 1 else 2, indianNumber(quantity))
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton({ onStep(-1) }, Modifier.size(48.dp).semantics { contentDescription = less },
                enabled = quantity > 0) {
                Text(stringResource(R.string.decrease_quantity), style = MaterialTheme.typography.titleLarge)
            }
            VerticalDivider(Modifier.height(24.dp))
            Text(indianNumber(quantity), style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f, fill = false).padding(horizontal = 16.dp)
                    .semantics { contentDescription = pieces })
            VerticalDivider(Modifier.height(24.dp))
            IconButton({ onStep(1) }, Modifier.size(48.dp).semantics { contentDescription = more },
                enabled = canIncrease && quantity in 1 until Long.MAX_VALUE) {
                Text(stringResource(R.string.increase_quantity), style = MaterialTheme.typography.titleLarge)
            }
        }
    }
}
