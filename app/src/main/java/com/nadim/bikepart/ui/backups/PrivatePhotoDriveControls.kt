package com.nadim.bikepart.ui.backups

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.nadim.bikepart.R
import com.nadim.bikepart.ShopViewModel
import com.nadim.bikepart.sync.ProductPhotoSyncStatus
import com.nadim.bikepart.sync.awaitResult
import com.nadim.bikepart.sync.privatePhotoAuthorization
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.components.ShopSection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun PrivatePhotoDriveControls(model: ShopViewModel, uid: String, email: String, datasetId: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val client = remember(context) { Identity.getAuthorizationClient(context) }
    val status by model.photoSyncStatus.collectAsStateWithLifecycle()
    var requestedUid by rememberSaveable { mutableStateOf<String?>(null) }
    var requestedDataset by rememberSaveable { mutableStateOf<String?>(null) }
    var failed by remember(uid, datasetId) { mutableStateOf(false) }

    fun finish(result: AuthorizationResult?) {
        val account = requestedUid
        val dataset = requestedDataset
        requestedUid = null
        requestedDataset = null
        val token = result?.accessToken
        if (account == uid && dataset == datasetId) {
            if (token == null) failed = true
            else model.connectPrivateProductPhotos(account, dataset, token)
        }
    }
    val resolution = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        finish(runCatching { client.getAuthorizationResultFromIntent(result.data) }.getOrNull())
    }
    ShopSection(stringResource(R.string.private_product_photos)) {
        val message = if (failed) R.string.drive_authorization_was_cancelled_or_failed else when (status) {
            ProductPhotoSyncStatus.Connect -> R.string.private_photo_connect_description
            ProductPhotoSyncStatus.Ready -> R.string.private_photo_ready
            ProductPhotoSyncStatus.Syncing -> R.string.private_photo_syncing
            ProductPhotoSyncStatus.Retry -> R.string.private_photo_retry
            ProductPhotoSyncStatus.Conflict -> R.string.private_photo_conflict
        }
        Text(stringResource(message), style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        ShopSecondaryButton(enabled = requestedUid == null && status != ProductPhotoSyncStatus.Syncing, onClick = {
            failed = false
            requestedUid = uid
            requestedDataset = datasetId
            scope.launch {
                try {
                    val result = client.authorize(privatePhotoAuthorization(email)).awaitResult()
                    if (result.hasResolution()) {
                        resolution.launch(IntentSenderRequest.Builder(requireNotNull(result.pendingIntent)).build())
                    } else finish(result)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { finish(null) }
            }
        }) { Text(stringResource(R.string.private_photo_connect)) }
    }
}
