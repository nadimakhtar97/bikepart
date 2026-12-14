package com.nadim.bikepart.ui.account

import com.nadim.bikepart.BuildConfig
import timber.log.Timber
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import com.nadim.bikepart.R
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@Composable
internal fun GoogleSignInButton(
    auth: FirebaseAuth,
    onBusyChange: (Boolean) -> Unit,
    onMessage: (Int?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val webClientId = stringResource(R.string.default_web_client_id)
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    val credentials = remember(context) { CredentialManager.create(context) }
    var busy by remember { mutableStateOf(false) }
    fun setBusy(value: Boolean) {
        busy = value
        onBusyChange(value)
    }

    ShopPrimaryButton(
        stringResource(if (busy) R.string.google_account_signing_in else R.string.google_account_sign_in),
        enabled = !busy && activity != null,
        modifier = modifier,
    ) {
        setBusy(true)
        onMessage(null)
        scope.launch {
            try {
                val option = GetSignInWithGoogleOption.Builder(webClientId).build()
                val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
                val credential = credentials.getCredential(checkNotNull(activity), request).credential
                check(credential is CustomCredential &&
                    credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL)
                val token = GoogleIdTokenCredential.createFrom(credential.data).idToken
                auth.signInWithGoogleToken(token)
                if (BuildConfig.BUILD_TYPE == "debug") Timber.tag("BikePartSetup").d("at=GoogleSignInButton.GoogleSignInButton step=sign_in outcome=success")
            } catch (_: GetCredentialCancellationException) {
                // Closing the system account picker returns to the sign-in action.
            } catch (_: NoCredentialException) {
                onMessage(R.string.google_account_no_credential)
                if (BuildConfig.BUILD_TYPE == "debug") Timber.tag("BikePartSetup").w("at=GoogleSignInButton.GoogleSignInButton step=sign_in outcome=failed reason=no_credential")
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                onMessage(R.string.google_account_sign_in_failed)
                if (BuildConfig.BUILD_TYPE == "debug") Timber.tag("BikePartSetup").w("at=GoogleSignInButton.GoogleSignInButton step=sign_in outcome=failed reason=unknown")
            } finally {
                setBusy(false)
            }
        }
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
