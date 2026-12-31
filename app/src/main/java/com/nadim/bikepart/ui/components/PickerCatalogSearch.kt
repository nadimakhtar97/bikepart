package com.nadim.bikepart.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import com.nadim.bikepart.shop.CatalogSearch
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.ProductFilter
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.availableForSelection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Compose effect keys compare equality. A new, equal snapshot must not leave a
// referentially guarded result stuck forever, or do a large list equality on UI.
internal class SnapshotIdentity(val snapshot: ShopSnapshot) {
    override fun equals(other: Any?): Boolean =
        other is SnapshotIdentity && snapshot === other.snapshot
    override fun hashCode(): Int = System.identityHashCode(snapshot)
}
private class PreparedPickerCatalog(val snapshot: ShopSnapshot, val search: CatalogSearch)
private class PickerCatalogResult(val snapshot: ShopSnapshot, val query: String, val products: List<Product>)

/** Search and normalization are CPU work. Keep input responsive and never
 * expose results from another snapshot or an earlier query as selectable rows.
 * Null represents preparation/search in progress, not an empty catalog.
 */
@Composable
internal fun rememberPickerProducts(shop: ShopSnapshot, query: String): List<Product>? {
    val snapshotKey = SnapshotIdentity(shop)
    val prepared by produceState<PreparedPickerCatalog?>(null, snapshotKey) {
        value = null
        value = withContext(Dispatchers.Default) {
            PreparedPickerCatalog(shop, CatalogSearch(shop))
        }
    }
    val search = prepared?.takeIf { it.snapshot === shop }?.search
    val result by produceState<PickerCatalogResult?>(null, snapshotKey, search, query) {
        value = null
        if (search != null) value = withContext(Dispatchers.Default) {
            PickerCatalogResult(shop, query, search.find(ProductFilter(query = query)).filter { it.availableForSelection })
        }
    }
    return result?.takeIf { it.snapshot === shop && it.query == query }?.products
}
