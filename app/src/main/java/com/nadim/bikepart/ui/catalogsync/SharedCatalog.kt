package com.nadim.bikepart.ui.catalogsync

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.google.firebase.firestore.MetadataChanges
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.indianNumber
import com.nadim.bikepart.sync.SharedProduct
import com.nadim.bikepart.sync.SharedShop
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPanel
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.components.ShopSectionHeader

@Composable
internal fun SharedCatalog(uid: String, sharedShop: SharedShop, openImmediately: Boolean = false) {
    var opened by remember(uid, openImmediately) { mutableStateOf(openImmediately) }
    if (!opened) {
        ShopSecondaryButton(onClick = { opened = true }) { Text(stringResource(R.string.shared_catalog_open)) }
        return
    }

    var after by remember(uid) { mutableStateOf<String?>(null) }
    var attempt by remember(uid) { mutableStateOf(0) }
    var next by remember(uid, after, attempt) { mutableStateOf<String?>(null) }
    var products by remember(uid, after, attempt) { mutableStateOf<List<SharedProduct>?>(null) }
    var failed by remember(uid, after, attempt) { mutableStateOf(false) }
    var fromCache by remember(uid, after, attempt) { mutableStateOf(false) }
    DisposableEffect(uid, after, attempt, sharedShop) {
        val subscription = sharedShop.catalogQuery(after).addSnapshotListener(MetadataChanges.INCLUDE) { response, error ->
            if (response == null || error != null) {
                products = null
                next = null
                failed = true
            } else if (response.metadata.isFromCache || response.metadata.hasPendingWrites()) {
                // Keep only data already confirmed for this signed-in account on this screen.
                fromCache = true
            } else {
                fromCache = false
                val documents = response.documents
                val page = runCatching { documents.map(sharedShop::product) }.getOrNull()
                products = page
                failed = page == null
                next = documents.lastOrNull()?.id?.takeIf { documents.size.toLong() == SharedShop.PAGE_SIZE }
            }
        }
        onDispose { subscription.remove() }
    }

    ShopSectionHeader(stringResource(R.string.shared_catalog_title))
    val page = products
    if (fromCache && !failed) {
        Text(
            stringResource(if (page == null) R.string.shared_catalog_waiting else R.string.shared_catalog_stale),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
    when {
        failed -> {
            Text(stringResource(R.string.shared_catalog_failed))
            ShopSecondaryButton(onClick = { attempt++ }) { Text(stringResource(R.string.shared_catalog_retry)) }
        }
        page == null -> if (!fromCache) Text(stringResource(R.string.shared_catalog_loading)) else Unit
        page.isEmpty() -> Text(stringResource(if (after == null) R.string.shared_catalog_empty else R.string.shared_catalog_end))
        else -> ShopListGroup {
            page.forEachIndexed { index, product ->
                SharedCatalogProduct(product, ShopListPosition(index, page.size))
            }
        }
    }
    next?.takeIf { page != null }?.let { cursor ->
        ShopSecondaryButton(onClick = { after = cursor }) { Text(stringResource(R.string.shared_catalog_next)) }
    }
    if (after != null) {
        ShopSecondaryButton(onClick = { after = null }) { Text(stringResource(R.string.shared_catalog_first)) }
    }
}

@Composable
internal fun SharedCatalogProduct(product: SharedProduct, position: ShopListPosition) {
    val summary = stringResource(
        R.string.shared_catalog_product,
        indianNumber(product.priceRupees), indianNumber(product.onHand),
    )
    ShopListPanel(position, title = product.title) {
        Text(summary)
        if (product.locationNames.isNotEmpty()) Text(product.locationNames.joinToString())
    }
}
