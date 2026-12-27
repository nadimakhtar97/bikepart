package com.nadim.bikepart.ui.account

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.nadim.bikepart.R
import com.nadim.bikepart.sync.ProductPhotoSyncStatus
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.awaitResult
import com.nadim.bikepart.sync.privatePhotoAuthorization
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred

internal data class PhotoAuthorizationRequestResult(val accessToken: String?)

internal fun interface PhotoAuthorizationRequester {
    suspend operator fun invoke(): PhotoAuthorizationRequestResult?
}

@Composable
internal fun <T> VerifiedAdminPhotoAuthorization(
    access: ShopAccess,
    uid: String,
    email: String,
    datasetId: String,
    generation: String,
    status: ProductPhotoSyncStatus,
    request: suspend () -> T?,
    connect: (T, String) -> Unit,
    requester: PhotoAuthorizationRequester? = null,
    accessNeededMessage: Int = R.string.private_photo_access_needed,
) {
    val context = LocalContext.current
    val client = remember(context) { Identity.getAuthorizationClient(context) }
    var pending by remember { mutableStateOf<CompletableDeferred<AuthorizationResult?>?>(null) }
    val resolution = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        pending?.complete(runCatching { client.getAuthorizationResultFromIntent(result.data) }.getOrNull())
        pending = null
    }

    suspend fun requestAuthorization(): PhotoAuthorizationRequestResult? {
        val result = client.authorize(privatePhotoAuthorization(email)).awaitResult()
        val resolved = if (result.hasResolution()) {
            CompletableDeferred<AuthorizationResult?>().also {
                pending = it
                resolution.launch(IntentSenderRequest.Builder(requireNotNull(result.pendingIntent)).build())
            }.await()
        } else result
        return resolved?.accessToken?.let(::PhotoAuthorizationRequestResult)
    }

    var requested by rememberSaveable(uid, datasetId, generation) { mutableStateOf(false) }
    var denied by rememberSaveable(uid, datasetId, generation) { mutableStateOf(false) }
    var attempt by rememberSaveable(uid, datasetId, generation) { mutableStateOf(0) }
    val eligible = access.uid == uid && access.status == ShopAccess.Status.Verified &&
        access.membership?.role == ShopRole.Admin && status == ProductPhotoSyncStatus.Connect
    LaunchedEffect(uid, datasetId, generation, eligible, attempt) {
        if (!eligible || requested) return@LaunchedEffect
        val authorization = try {
            request()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        if (authorization == null) {
            denied = true
            return@LaunchedEffect
        }
        requested = true
        denied = false
        val result = try {
            if (requester != null) requester.invoke() else requestAuthorization()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        val token = result?.accessToken
        if (token.isNullOrBlank()) {
            denied = true
        } else {
            connect(authorization, token)
        }
    }
    if (eligible && denied) {
        Text(
            stringResource(accessNeededMessage),
            modifier = Modifier.testTag("photo-access-needed").semantics { liveRegion = LiveRegionMode.Polite },
        )
        ShopSecondaryButton(
            onClick = {
                denied = false
                requested = false
                attempt += 1
            },
            modifier = Modifier.testTag("photo-access-retry"),
            enabled = true,
        ) {
            Text(stringResource(R.string.private_photo_access_retry))
        }
    }
}

/** Setup never opens Google consent automatically, even when the verified photo gate reappears. */
@Composable
internal fun <T> ExplicitSetupPhotoAuthorization(
    access: ShopAccess, uid: String, email: String, datasetId: String, generation: String,
    request: suspend () -> T?, connect: (T, String) -> Unit,
    requester: PhotoAuthorizationRequester? = null,
) {
    if (access.uid != uid || access.status != ShopAccess.Status.Verified ||
        access.membership?.role != ShopRole.Admin) return
    var requested by remember(uid, datasetId, generation, access) { mutableStateOf(false) }
    if (!requested) {
        ShopPrimaryButton(
            label = stringResource(R.string.private_photo_access_retry),
            modifier = Modifier.testTag("setup-photo-authorize"),
            enabled = true,
            onClick = { requested = true },
        )
    } else {
        VerifiedAdminPhotoAuthorization(
            access, uid, email, datasetId, generation, ProductPhotoSyncStatus.Connect,
            request, connect, requester, R.string.phone_setup_photo_consent_body,
        )
    }
}
