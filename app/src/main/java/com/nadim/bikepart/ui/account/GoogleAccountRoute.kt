package com.nadim.bikepart.ui.account

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import androidx.compose.material3.Scaffold
import com.nadim.bikepart.R
import com.nadim.bikepart.ShopViewModel
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ProductPhotoSyncStatus
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@Composable
internal fun GoogleAccountRoute(
    shop: ShopSnapshot?,
    access: ShopAccess,
    model: ShopViewModel,
    showBack: Boolean = true,
) {
    val auth = model.auth
    val context = LocalContext.current
    val webClientId = stringResource(R.string.default_web_client_id)
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    val credentials = remember(context) { CredentialManager.create(context) }
    var user by remember(auth) { mutableStateOf(auth.currentUser) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<Int?>(null) }

    DisposableEffect(auth) {
        val listener = FirebaseAuth.AuthStateListener { user = it.currentUser }
        auth.addAuthStateListener(listener)
        onDispose { auth.removeAuthStateListener(listener) }
    }

    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = { ShopRouteAppBar(title = stringResource(R.string.google_account), showBack = showBack, enabled = !busy) },
    ) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            val account = user
            if (account == null) {
                ShopPrimaryButton(
                    stringResource(if (busy) R.string.google_account_signing_in else R.string.google_account_sign_in),
                    enabled = !busy && activity != null,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    busy = true
                    message = null
                    scope.launch {
                        try {
                            val option = GetSignInWithGoogleOption.Builder(webClientId).build()
                            val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
                            val credential = credentials.getCredential(checkNotNull(activity), request).credential
                            check(credential is CustomCredential &&
                                credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL)
                            val token = GoogleIdTokenCredential.createFrom(credential.data).idToken
                            auth.signInWithGoogleToken(token)
                        } catch (_: GetCredentialCancellationException) {
                            // Closing the system account picker returns to the sign-in action.
                        } catch (_: NoCredentialException) {
                            message = R.string.google_account_no_credential
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            message = R.string.google_account_sign_in_failed
                        } finally {
                            busy = false
                        }
                    }
                }
            } else {
                Text(stringResource(R.string.google_account_signed_in), style = MaterialTheme.typography.titleMedium)
                SelectionContainer {
                    Text(account.email ?: account.displayName ?: account.uid)
                }
                ShopMembershipStatus(access.takeIf { it.uid == account.uid } ?: ShopAccess(), shop, busy, model)
                val email = account.email
                if (email != null && access.uid == account.uid && access.status == ShopAccess.Status.Verified &&
                    access.membership?.role == ShopRole.Admin) {
                    val photoStatus by model.photoSyncStatus.collectAsStateWithLifecycle()
                    if (photoStatus == ProductPhotoSyncStatus.AccountMismatch) {
                        Text(
                            stringResource(R.string.private_photo_account_mismatch),
                            modifier = Modifier.testTag("photo-account-mismatch").semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    shop?.let { readyShop ->
                        val datasetId = readyShop.datasetId
                        VerifiedAdminPhotoAuthorization(access, account.uid, email, datasetId,
                            model.photoAuthorizationGeneration(), photoStatus,
                            { model.photoAuthorizationRequest(account.uid, datasetId) },
                            model::connectPrivateProductPhotos)
                    }
                }
                ShopSecondaryButton(
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        busy = true
                        message = null
                        scope.launch {
                            try {
                                auth.signOut()
                                credentials.clearCredentialState(ClearCredentialStateRequest())
                            } catch (_: ClearCredentialException) {
                                message = R.string.google_account_clear_failed
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) {
                    Text(stringResource(if (busy) R.string.google_account_signing_out else R.string.google_account_sign_out))
                }
            }
            message?.let {
                Text(
                    stringResource(it),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun ShopMembershipStatus(
    access: ShopAccess,
    shop: ShopSnapshot?,
    accountBusy: Boolean,
    model: ShopViewModel,
) {
    val member = access.membership
    val status = when (member?.role) {
        ShopRole.Admin -> R.string.shop_membership_admin
        ShopRole.Owner -> R.string.shop_membership_owner
        ShopRole.Staff -> R.string.shop_membership_staff
        ShopRole.PendingApproval -> R.string.shop_membership_checking
        null -> when (access.status) {
            ShopAccess.Status.Missing -> R.string.shop_membership_missing
            ShopAccess.Status.Failed -> R.string.shop_membership_failed
            else -> R.string.shop_membership_checking
        }
    }
    Text(stringResource(status), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    if (access.status == ShopAccess.Status.Offline) {
        Text(stringResource(R.string.shop_membership_offline))
    }
    if (access.status != ShopAccess.Status.Checking) {
        ShopSecondaryButton(enabled = !accountBusy, onClick = model::refreshAccess) {
            Text(stringResource(R.string.shop_membership_refresh))
        }
    }
    if (member?.role == ShopRole.Admin && shop != null) {
        MemberGrants(member.uid, accountBusy, model)
    }
}

private suspend fun FirebaseAuth.signInWithGoogleToken(token: String) = suspendCancellableCoroutine<Unit> { continuation ->
    signInWithCredential(GoogleAuthProvider.getCredential(token, null)).addOnCompleteListener { task ->
        when {
            task.isCanceled -> continuation.cancel()
            task.isSuccessful -> continuation.resume(Unit)
            else -> continuation.resumeWithException(checkNotNull(task.exception))
        }
    }
}
