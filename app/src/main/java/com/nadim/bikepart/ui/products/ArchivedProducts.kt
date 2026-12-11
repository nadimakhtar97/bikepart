package com.nadim.bikepart.ui.products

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
import com.nadim.bikepart.ui.components.PhotoLoader
import com.nadim.bikepart.ui.components.ShopEmptyState
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopSearchField
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.components.ShopSectionHeader
import com.nadim.bikepart.ui.stock.StockProductRow

@Composable
internal fun ArchivedProducts(shop: ShopSnapshot, loadPhoto: PhotoLoader, onOpen: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var limit by rememberSaveable(query) { mutableIntStateOf(40) }
    val archived = shop.products.filter { it.archived || it.deleted }
    if (archived.isEmpty()) ShopEmptyState(stringResource(R.string.archived_no_products_title), stringResource(R.string.product_lifecycle_empty_desc), R.drawable.ic_stock)
    else {
        ShopSearchField(query, { query = it }, stringResource(R.string.product_lifecycle_search))
        val found = archived.filter { LookupNames.key(it.title + " " + it.sku).contains(LookupNames.key(query)) }
        ShopSectionHeader(stringResource(R.string.product_lifecycle_hidden_count, found.size), supporting = stringResource(R.string.archived_title_or_sku))
        if (found.isEmpty()) ShopEmptyState(stringResource(R.string.archived_no_matching_title), stringResource(R.string.archived_no_matching_desc), R.drawable.ic_stock)
        else ShopListGroup {
            found.take(limit).forEachIndexed { index, product ->
                StockProductRow(shop, product, loadPhoto, position = ShopListPosition(index, minOf(found.size, limit))) { onOpen(product.id) }
            }
        }
        if (found.size > limit) ShopSecondaryButton(onClick = { limit += 40 }, modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ShopSpacing.touchTarget)) { Text(stringResource(R.string.archived_show_more)) }
    }
}
