package com.nadim.bikepart.ui.sales

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nadim.bikepart.R
import com.nadim.bikepart.SalesReadSession
import com.nadim.bikepart.shop.Sale
import com.nadim.bikepart.shop.indianNumber
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopListRow
import com.nadim.bikepart.ui.components.ShopHistoryDisclosure
import com.nadim.bikepart.ui.components.ShopSectionHeader
import com.nadim.bikepart.ui.theme.ShopSpacing
import java.text.DateFormat
import java.util.Date

@Composable
internal fun SaleReceipt(sale: Sale, showSales: Boolean = true, history: () -> Unit) {
    Surface(shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.primary.copy(alpha = .08f).compositeOver(MaterialTheme.colorScheme.surface)) {
        Column(Modifier
            .fillMaxWidth()
            .padding(ShopSpacing.content), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.sale_saved_on_this_phone), style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            Text(stringResource(R.string.cash_sale_cart, sale.displayNumber), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(saleDate(sale.recordedAt), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (sale.customer.isNotEmpty()) Text(sale.customer, style = MaterialTheme.typography.titleMedium)
            if (sale.customerPhone.isNotBlank()) Text(stringResource(R.string.receipt_phone, sale.customerPhone))
            Text(stringResource(R.string.total, indianNumber(sale.totalRupees)), style = MaterialTheme.typography.headlineSmall)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.cash_received_2, indianNumber(sale.cashRupees)), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.change, indianNumber(sale.changeRupees)), style = MaterialTheme.typography.bodyMedium)
            }
            if (showSales) Text(stringResource(R.string.this_receipt_remains_available_offline_in_sales), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    ShopSectionHeader(stringResource(R.string.sales_items), supporting = pluralStringResource(R.plurals.cart_line_count, sale.lines.size, sale.lines.size))
    ShopListGroup {
        sale.lines.forEachIndexed { index, line ->
            ShopListRow(
                line.title,
                supporting = listOf(line.category, line.fitment, line.description)
                    .filter { it.isNotBlank() }
                    .joinToString(" · "),
                meta = stringResource(
                    R.string.pieces_2,
                    indianNumber(line.quantity),
                    indianNumber(line.quotedPriceRupees),
                    indianNumber(line.totalRupees)
                ),
                position = ShopListPosition(index, sale.lines.size),
                minHeight = 72.dp
            )
        }
    }
    if (showSales) TextButton(onClick = history, modifier = Modifier
        .fillMaxWidth()
        .heightIn(min = ShopSpacing.touchTarget)) { Text(stringResource(R.string.more_sales_history)) }
}

@Composable
internal fun SaleStockHistory(session: SalesReadSession, productId: String) {
    var pages by remember { mutableIntStateOf(1) }
    ShopHistoryDisclosure(stringResource(R.string.sale_stock_history)) {
        val results = remember(session, productId, pages) {
            session.productSales(productId, pages)
        }
        val history by results.collectAsStateWithLifecycle(initialValue = null)
        val current = history
        when {
            current == null -> Text(stringResource(R.string.product_history_loading))
            current.entries.isEmpty() -> Text(stringResource(R.string.product_history_empty))
            else -> {
                val sales = current.entries
                ShopListGroup {
                    sales.forEachIndexed { index, sale ->
                        ShopListRow(
                            stringResource(R.string.cash_sale_cart_2, sale.cartNumber, saleDate(sale.recordedAt)),
                            supporting = stringResource(
                                R.string.removed_pieces_pieces,
                                indianNumber(sale.quantity), indianNumber(sale.previousBalance), indianNumber(sale.resultingBalance),
                            ),
                            position = ShopListPosition(index, sales.size),
                            minHeight = 64.dp,
                            wrapText = true,
                        )
                    }
                }
                if (current.hasOlder) TextButton(onClick = { pages++ },
                    modifier = Modifier.heightIn(min = ShopSpacing.touchTarget)) {
                    Text(stringResource(R.string.load_older_sales))
                }
            }
        }
    }
}

private fun saleDate(timestamp: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(timestamp))
