package com.nadim.bikepart.ui.products

import androidx.annotation.StringRes
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nadim.bikepart.shop.StockHistoryCursor
import com.nadim.bikepart.shop.StockHistoryPage
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.R
import com.nadim.bikepart.ui.components.ShopHistoryDisclosure
import kotlinx.coroutines.flow.Flow

@Composable
internal fun <T> PagedStockHistory(
    observe: (StockHistoryCursor?) -> Flow<StockHistoryPage<T>?>,
    @StringRes title: Int,
    @StringRes newerLabel: Int,
    @StringRes olderLabel: Int,
    rows: @Composable (List<T>) -> Unit,
) {
    var cursors by remember { mutableStateOf(listOf<StockHistoryCursor?>(null)) }
    ShopHistoryDisclosure(stringResource(title)) {
        val before = cursors.last()
        key(before) {
            val page by remember { observe(before) }.collectAsStateWithLifecycle(initialValue = null)
            if (cursors.size > 1) {
                ShopSecondaryButton(onClick = { cursors = cursors.dropLast(1) }) {
                    Text(stringResource(newerLabel))
                }
            }
            page?.next?.let { next ->
                ShopSecondaryButton(onClick = { cursors = cursors + next }) {
                    Text(stringResource(olderLabel))
                }
            }
            val currentPage = page
            when {
                currentPage == null -> Text(stringResource(R.string.product_history_loading))
                currentPage.rows.isEmpty() -> Text(stringResource(R.string.product_history_empty))
                else -> rows(currentPage.rows)
            }
        }
    }
}
