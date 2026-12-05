package com.nadim.bikepart.ui.catalogsync

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.MetadataChanges
import com.nadim.bikepart.R
import com.nadim.bikepart.ShopViewModel
import com.nadim.bikepart.shop.ConfirmedCatalog
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.validate
import com.nadim.bikepart.sync.RoomCatalogWire
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable
internal fun LegacyCatalogControls(
    uid: String,
    shop: ShopSnapshot?,
    adminVerified: Boolean,
    busy: Boolean,
    model: ShopViewModel,
) {
    val sharedShop = model.sharedShop
    var phase by remember(uid) { mutableStateOf<String?>(null) }
    DisposableEffect(uid, sharedShop) {
        val listener = sharedShop.cutoverDocument().addSnapshotListener(MetadataChanges.INCLUDE) { document, _ ->
            if (document?.exists() == true && !document.metadata.hasPendingWrites()) {
                phase = document.getString("phase")
            } else if (document != null && !document.metadata.isFromCache) {
                phase = null
            }
        }
        onDispose { listener.remove() }
    }
    if (phase == "retired") return
    if (adminVerified && shop != null) {
        if (phase == null) CatalogPublish(uid, shop, busy, model)
        if (phase !in setOf("activated", "retired")) CatalogCutoverExport(uid, shop, busy, model.auth)
    }
    SharedCatalog(uid, sharedShop)
}

@Composable
private fun CatalogCutoverExport(uid: String, shop: ShopSnapshot, busy: Boolean, auth: FirebaseAuth) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selected by remember(uid) { mutableStateOf<ShopSnapshot?>(null) }
    var message by remember(uid) { mutableStateOf<Int?>(null) }
    var saving by remember(uid) { mutableStateOf(false) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val snapshot = selected
        selected = null
        if (uri == null || snapshot == null) return@rememberLauncherForActivityResult
        saving = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    check(auth.currentUser?.uid == uid)
                    val seed = ConfirmedCatalog.fromSnapshot(snapshot, 1).also { it.validate(context) }
                    val payload = RoomCatalogWire.encode(seed).decodeToString()
                    val bundle = JSONObject().put("datasetId", snapshot.datasetId)
                        .put("revision", snapshot.revision.toString()).put("payload", payload)
                    check(auth.currentUser?.uid == uid)
                    checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use {
                        it.write(bundle.toString())
                    }
                }
                message = R.string.catalog_cutover_export_done
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = R.string.catalog_cutover_export_failed
            } finally {
                saving = false
            }
        }
    }
    ShopSecondaryButton(enabled = !busy && !saving && selected == null, onClick = {
        selected = shop
        message = null
        export.launch("bikepart-catalog-${shop.datasetId}-${shop.revision}.json")
    }) {
        Text(stringResource(R.string.catalog_cutover_export))
    }
    message?.let {
        Text(stringResource(it), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
}
