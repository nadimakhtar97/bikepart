package com.nadim.bikepart.ui.carts

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.nadim.bikepart.shop.availableForDraftPicker
import com.nadim.bikepart.shop.availableForSelection
import com.nadim.bikepart.R
import com.nadim.bikepart.ShopError
import com.nadim.bikepart.shop.Cart
import com.nadim.bikepart.shop.CatalogSearch
import com.nadim.bikepart.shop.ProductFilter
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.ui.components.PhotoLoader
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopSearchField
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.components.ShopSectionHeader
import com.nadim.bikepart.ui.stock.StockProductRow
import com.nadim.bikepart.ui.theme.ShopSpacing

@Composable
internal fun CartProductPicker(shop: ShopSnapshot, cart: Cart, busy: Boolean, error: ShopError?, loadPhoto: PhotoLoader,
    onChange: () -> Unit, add: (String, String) -> Unit, onScan: () -> Unit = {}) {
    ShopSectionHeader(
        stringResource(R.string.draft_destination),
        supporting = listOfNotNull(
            draftNumber(cart, shop.localOriginDeviceId),
            cart.customer.takeIf { it.isNotBlank() },
        ).joinToString(" · "),
    )
    var query by rememberSaveable { mutableStateOf("") }
    var limit by rememberSaveable(query) { mutableIntStateOf(30) }
    val search = remember(shop) { CatalogSearch(shop) }
    val results = remember(search, query) { search.find(ProductFilter(query = query)).filter { it.availableForSelection } }
    // Show a failed write independently of a selected product. Returning to a
    // draft is owned by the existing successful write callback, never by a tap.
    if (error != null) {
        val errorView = remember { BringIntoViewRequester() }
        Text(error.message, Modifier.bringIntoViewRequester(errorView)
            .semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        LaunchedEffect(error) { errorView.bringIntoView() }
    }
    ShopSearchField(query, { query = it; onChange() }, stringResource(R.string.cart_product_picker_search), enabled = !busy,
        scanLabel = stringResource(R.string.scan_for_sale), onScan = onScan)
    if (results.isEmpty()) Text(stringResource(R.string.manual_no_matching_title), style = MaterialTheme.typography.bodyMedium)
    else {
        ShopSectionHeader(stringResource(R.string.products), supporting = stringResource(R.string.matching_count, results.size))
        ShopListGroup {
            results.take(limit).forEachIndexed { index, item ->
                val selectable = !busy && item.availableForDraftPicker
                StockProductRow(shop, item, loadPhoto, enabled = selectable,
                    position = ShopListPosition(index, minOf(results.size, limit))) {
                    if (selectable) add(item.id, "1")
                }
            }
        }
    }
    if (results.size > limit) ShopSecondaryButton(onClick = { limit += 30 }, modifier = Modifier
        .fillMaxWidth()
        .heightIn(min = ShopSpacing.touchTarget)) { Text(stringResource(R.string.search_show_more)) }
}
