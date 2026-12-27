package com.nadim.bikepart.ui.account

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nadim.bikepart.sync.ProductPhotoSyncStatus
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.nadim.bikepart.R
import com.nadim.bikepart.ShopViewModel
import com.nadim.bikepart.sync.ManagedPhotoAccount
import com.nadim.bikepart.sync.ManagedConsentOutcome
import com.nadim.bikepart.sync.connectManagedStorage
import com.nadim.bikepart.sync.managedPhotoAuthorizationRequest
import com.nadim.bikepart.sync.awaitResult
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch

/** No automatic authorization: a tap requests a one-use server attempt and then
 * Google system consent. Only the server auth code crosses to the verified
 * Firebase callable; neither access token nor account identity is persisted. */
@Composable
internal fun ManagedPhotoAccountSettings(model: ShopViewModel, generation: String) {
    val context = LocalContext.current
    val client = remember(context) { Identity.getAuthorizationClient(context) }
    val scope = rememberCoroutineScope()
    var accounts by remember(generation) { mutableStateOf<List<ManagedPhotoAccount>?>(null) }
    var busy by remember(generation) { mutableStateOf(false) }
    var message by remember(generation) { mutableStateOf<Int?>(null) }
    var refresh by remember(generation) { mutableIntStateOf(0) }
    var pending by remember(generation) { mutableStateOf<CompletableDeferred<AuthorizationResult?>?>(null) }
    val resolution = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        pending?.complete(runCatching { client.getAuthorizationResultFromIntent(result.data) }.getOrNull())
        pending = null
    }
    LaunchedEffect(generation, refresh) {
        try {
            val session = model.managedPhotoAccountSession() ?: return@LaunchedEffect
            val loaded = session.client.listAccounts()
            if (session.current()) { accounts = loaded; message = null }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { message = R.string.managed_storage_retry }
    }
    fun connect(account: ManagedPhotoAccount?) {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            try {
                val session = model.managedPhotoAccountSession() ?: return@launch
                when (connectManagedStorage(session.client, account, session.current) { attempt, reconnect ->
                    val started = client.authorize(managedPhotoAuthorizationRequest(attempt, reconnect)).awaitResult()
                    if (!session.current()) return@connectManagedStorage null
                    val result = if (started.hasResolution()) CompletableDeferred<AuthorizationResult?>().also {
                        pending = it
                        resolution.launch(IntentSenderRequest.Builder(requireNotNull(started.pendingIntent)).build())
                    }.await() else started
                    result?.serverAuthCode
                }) {
                    ManagedConsentOutcome.Connected -> { message = R.string.managed_storage_connected; refresh++ }
                    ManagedConsentOutcome.Cancelled -> message = R.string.managed_storage_cancelled
                    ManagedConsentOutcome.SessionChanged -> Unit
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message = R.string.managed_storage_retry }
            finally { pending = null; busy = false }
        }
    }
    val photoStatus by model.photoSyncStatus.collectAsStateWithLifecycle()
    Text(stringResource(R.string.managed_storage_title), style = MaterialTheme.typography.titleMedium)
    if (photoStatus == ProductPhotoSyncStatus.StorageFull) Text(stringResource(R.string.managed_photo_storage_full), color = MaterialTheme.colorScheme.error)
    if (photoStatus == ProductPhotoSyncStatus.Connect) Text(stringResource(R.string.managed_storage_connect_needed))
    Text(stringResource(R.string.managed_storage_explanation))
    accounts?.forEachIndexed { index, account ->
        Text(if (account.primary) stringResource(R.string.managed_storage_primary) else stringResource(R.string.managed_storage_secondary, index))
        ShopSecondaryButton(onClick = { connect(account) }, enabled = !busy,
            modifier = Modifier.fillMaxWidth().testTag("managed-storage-reconnect-$index")) {
            Text(stringResource(R.string.managed_storage_reconnect))
        }
    }
    val loaded = accounts
    if (loaded != null && loaded.size < 5) {
        ShopSecondaryButton(onClick = { connect(null) }, enabled = !busy,
            modifier = Modifier.fillMaxWidth().testTag("managed-storage-connect")) {
            Text(stringResource(if (loaded.isEmpty()) R.string.managed_storage_connect_primary else R.string.managed_storage_connect_secondary))
        }
    }
    ShopSecondaryButton(onClick = { refresh++ }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.managed_storage_refresh))
    }
    message?.let { Text(stringResource(it)) }
    loaded?.let { available ->
        val shop by model.state.collectAsStateWithLifecycle()
        ManagedPhotoMoveSettings(available, generation, model::managedPhotoAccountSession)
        ManagedPhotoReconcileSettings(shop, available, generation, model::managedPhotoAccountSession)
    }
}
