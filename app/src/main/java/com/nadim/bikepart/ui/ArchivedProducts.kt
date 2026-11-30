package com.nadim.bikepart.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.LookupNames
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.theme.ShopSpacing

@Composable
internal fun ArchivedProducts(shop: ShopSnapshot, loadPhoto: PhotoLoader, onOpen: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var limit by rememberSaveable(query) { mutableIntStateOf(40) }
    val archived = shop.products.filter { it.archived }
    if (archived.isEmpty()) ShopEmptyState(stringResource(R.string.archived_no_products_title), stringResource(R.string.archived_no_products_desc), R.drawable.ic_stock)
    else {
        ShopSearchField(query, { query = it }, stringResource(R.string.archived_search_placeholder))
        val found = archived.filter { LookupNames.key(it.title + " " + it.sku).contains(LookupNames.key(query)) }
        ShopSectionHeader(stringResource(R.string.archived_products, found.size), supporting = stringResource(R.string.archived_title_or_sku))
        if (found.isEmpty()) ShopEmptyState(stringResource(R.string.archived_no_matching_title), stringResource(R.string.archived_no_matching_desc), R.drawable.ic_stock)
        else ShopListGroup {
            found.take(limit).forEachIndexed { index, product ->
                StockProductRow(shop, product, loadPhoto) { onOpen(product.id) }
                if (index < minOf(found.size, limit) - 1) ShopListDivider()
            }
        }
        if (found.size > limit) ShopSecondaryButton(onClick = { limit += 40 }, modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ShopSpacing.touchTarget)) { Text(stringResource(R.string.archived_show_more)) }
    }
}
