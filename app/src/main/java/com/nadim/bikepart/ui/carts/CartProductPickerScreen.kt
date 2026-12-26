package com.nadim.bikepart.ui.carts

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.text.input.KeyboardType
import com.nadim.bikepart.shop.availableForDraftPicker
import com.nadim.bikepart.shop.availableForSelection
import com.nadim.bikepart.R
import com.nadim.bikepart.ShopError
import com.nadim.bikepart.shop.Cart
import com.nadim.bikepart.shop.CatalogSearch
import com.nadim.bikepart.shop.ProductField
import com.nadim.bikepart.shop.ProductFilter
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.indianNumber
import com.nadim.bikepart.shop.otherCartDemand
import com.nadim.bikepart.ui.components.PhotoLoader
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopSearchField
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.components.ShopSection
import com.nadim.bikepart.ui.components.ShopSectionHeader
import com.nadim.bikepart.ui.components.ShopTextField
import com.nadim.bikepart.ui.stock.StockHealthIndicator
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
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var quantity by rememberSaveable { mutableStateOf("1") }
    var limit by rememberSaveable(query) { mutableIntStateOf(30) }
    val search = remember(shop) { CatalogSearch(shop) }
    val results = remember(search, query) { search.find(ProductFilter(query = query)).filter { it.availableForSelection } }
    val product = shop.products.find { it.id == selected && it.availableForSelection }
    val selectedView = remember { BringIntoViewRequester() }
    LaunchedEffect(selected) { if (selected != null) selectedView.bringIntoView() }
    if (product != null) Column(Modifier.bringIntoViewRequester(selectedView)) { ShopSection(stringResource(R.string.cart_selected_product)) {
        Text(product.title, style = MaterialTheme.typography.titleLarge, maxLines = 3,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        Text(
            shop.categories.single { it.id == product.categoryId }.name,
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val canAdd = !busy && product.availableForDraftPicker
        StockHealthIndicator(product)
        Text(stringResource(R.string.on_hand_pieces, indianNumber(product.quantity)))
        Text(stringResource(R.string.other_carts_pieces, shop.otherCartDemand(cart.id, product.id)))
        val line = cart.lines.find { it.productId == product.id }
        Text(stringResource(R.string.unit_price, indianNumber(line?.quotedPriceRupees ?: product.priceRupees)),
            style = MaterialTheme.typography.titleMedium)
        if (line != null) Text(stringResource(R.string.already_in_this_cart_pieces, indianNumber(line.quantity)),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        ShopTextField(
            quantity,
            { quantity = it; onChange() },
            stringResource(R.string.scanner_pieces_to_add),
            enabled = canAdd,
            error = error?.takeIf { it.field == ProductField.CartQuantity }?.message,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
        )
        if (error != null && error.field != ProductField.CartQuantity) Text(error.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        ShopPrimaryButton(stringResource(R.string.scanner_add_to_cart), enabled = canAdd) {
            if (canAdd) add(product.id, quantity)
        }
    } }
    ShopSearchField(query, { query = it; selected = null; onChange() }, stringResource(R.string.cart_product_picker_search), enabled = !busy,
        scanLabel = stringResource(R.string.scan_for_sale), onScan = onScan)
    if (results.isEmpty()) Text(stringResource(R.string.manual_no_matching_title), style = MaterialTheme.typography.bodyMedium)
    else {
        ShopSectionHeader(stringResource(R.string.products), supporting = stringResource(R.string.matching_count, results.size))
        ShopListGroup {
            results.take(limit).forEachIndexed { index, item ->
                val selectable = !busy && item.availableForDraftPicker
                StockProductRow(shop, item, loadPhoto, enabled = selectable,
                    position = ShopListPosition(index, minOf(results.size, limit))) {
                    if (selectable) {
                        selected = item.id
                        quantity = "1"
                        onChange()
                    }
                }
            }
        }
    }
    if (results.size > limit) ShopSecondaryButton(onClick = { limit += 30 }, modifier = Modifier
        .fillMaxWidth()
        .heightIn(min = ShopSpacing.touchTarget)) { Text(stringResource(R.string.search_show_more)) }
}
