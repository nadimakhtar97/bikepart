package com.nadim.bikepart.ui.catalogsync

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.google.firebase.firestore.FirebaseFirestoreException
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.sync.CatalogImportConflict
import com.nadim.bikepart.ShopViewModel
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun CatalogPublish(uid: String, shop: ShopSnapshot, accountBusy: Boolean, model: ShopViewModel) {
    val sharedShop = model.sharedShop
    val scope = rememberCoroutineScope()
    var complete by remember(uid) { mutableStateOf(false) }
    var preview by remember(uid) { mutableStateOf<ShopSnapshot?>(null) }
    var publishing by remember(uid) { mutableStateOf(false) }
    var saved by remember(uid) { mutableStateOf(0) }
    var error by remember(uid) { mutableStateOf<Int?>(null) }

    DisposableEffect(uid, sharedShop) {
        var active = true
        sharedShop.getCatalogImport().addOnSuccessListener {
            if (active && it.getBoolean("complete") == true) complete = true
        }
        onDispose { active = false }
    }

    if (complete) {
        Text(stringResource(R.string.catalog_publish_complete))
        return
    }
    val selected = preview
    if (selected == null) {
        ShopSecondaryButton(
            enabled = !accountBusy && shop.products.any { !it.archived },
            onClick = { preview = shop; error = null },
        ) { Text(stringResource(R.string.catalog_publish_open)) }
        if (shop.products.none { !it.archived }) Text(stringResource(R.string.catalog_publish_no_products))
        return
    }

    val count = remember(selected) { sharedShop.initialCatalog(selected).size }
    Text(pluralStringResource(R.plurals.catalog_publish_preview, count, count))
    if (publishing) {
        Text(
            stringResource(R.string.catalog_publish_progress, saved, count),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
    error?.let { Text(stringResource(it), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
    ShopPrimaryButton(
        label = stringResource(R.string.catalog_publish_confirm),
        enabled = !publishing && !accountBusy,
    ) {
        publishing = true
        error = null
        saved = 0
        scope.launch {
            try {
                model.publishInitialCatalog(uid, selected) { saved = it }
                complete = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = when {
                    generateSequence<Throwable>(failure) { it.cause }.any { it is CatalogImportConflict } ->
                        R.string.catalog_publish_conflict
                    failure is FirebaseFirestoreException && failure.code == FirebaseFirestoreException.Code.PERMISSION_DENIED ->
                        R.string.catalog_publish_denied
                    else -> R.string.catalog_publish_failed
                }
            } finally {
                publishing = false
            }
        }
    }
    if (!publishing) {
        ShopSecondaryButton(onClick = { preview = null; error = null }) {
            Text(stringResource(android.R.string.cancel))
        }
    }
}
