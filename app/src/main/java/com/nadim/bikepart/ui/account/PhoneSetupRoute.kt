package com.nadim.bikepart.ui.account

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.exceptions.ClearCredentialException
import com.nadim.bikepart.R
import com.nadim.bikepart.ShopViewModel
import com.nadim.bikepart.sync.PhoneSetup
import com.nadim.bikepart.sync.SetupFailure
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import kotlinx.coroutines.launch

/** Fresh-phone setup gate (#156). No shop picker; writes stay unavailable until Ready. */
@Composable
internal fun PhoneSetupRoute(model: ShopViewModel) {
    val setup by model.phoneSetup.collectAsStateWithLifecycle()
    val failure by model.setupFailure.collectAsStateWithLifecycle()
    val busy by model.setupBusy.collectAsStateWithLifecycle()
    val photoConsent by model.setupPhotoConsent.collectAsStateWithLifecycle()
    val access by model.access.collectAsStateWithLifecycle()
    val auth = model.auth
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentials = remember(context) { CredentialManager.create(context) }
    var signingOut by remember { mutableStateOf(false) }
    var signOutMessage by remember { mutableStateOf<Int?>(null) }

    fun signOut() {
        signingOut = true
        signOutMessage = null
        scope.launch {
            try {
                auth.signOut()
                credentials.clearCredentialState(ClearCredentialStateRequest())
            } catch (_: ClearCredentialException) {
                signOutMessage = R.string.google_account_clear_failed
            } finally { signingOut = false }
        }
    }

    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = { ShopRouteAppBar(title = stringResource(R.string.google_account), showBack = false, enabled = !busy && !signingOut) },
    ) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            when (setupGate(setup ?: PhoneSetup.NeedsSetup, failure)) {
                SetupGate.Ready -> {
                    // Shown only transiently before ShopApp swaps to the shop; the
                    // carts sentence is the required success disclosure (#156).
                    Text(
                        stringResource(R.string.phone_setup_ready),
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                SetupGate.BlockedDifferentDataset -> {
                    Text(
                        stringResource(if (failure == SetupFailure.SessionChanged) R.string.phone_setup_identity_changed_title else R.string.phone_setup_blocked_title),
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    Text(stringResource(if (failure == SetupFailure.SessionChanged) R.string.phone_setup_identity_changed_body else R.string.phone_setup_blocked_body), style = MaterialTheme.typography.bodyMedium)
                    ShopSecondaryButton(enabled = !busy && !signingOut, modifier = Modifier.fillMaxWidth(), onClick = model::retryPhoneSetup) {
                        Text(stringResource(R.string.phone_setup_retry))
                    }
                }
                SetupGate.NeedsSetup, SetupGate.SetupFailed -> {
                    val failed = failure
                    val titleRes = when (failed) {
                        SetupFailure.NoShopAccess -> R.string.phone_setup_no_access_title
                        SetupFailure.NotReady -> R.string.phone_setup_not_ready_title
                        SetupFailure.LoadFailed, SetupFailure.SessionChanged -> R.string.phone_setup_load_failed_title
                        SetupFailure.AdminRequired -> R.string.phone_setup_admin_required_title
                        SetupFailure.Offline -> R.string.phone_setup_offline
                        SetupFailure.PhotoConsentRequired -> R.string.phone_setup_photo_consent_title
                        null -> if (setup == null) R.string.phone_setup_checking else R.string.phone_setup_title
                    }
                    Text(
                        stringResource(titleRes),
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    Text(
                        when (failed) {
                            SetupFailure.LoadFailed -> stringResource(R.string.phone_setup_load_failed_body)
                            SetupFailure.NotReady, SetupFailure.SessionChanged, SetupFailure.NoShopAccess ->
                                stringResource(R.string.phone_setup_verify_body)
                            SetupFailure.AdminRequired -> stringResource(R.string.phone_setup_admin_required_body)
                            SetupFailure.PhotoConsentRequired -> stringResource(R.string.phone_setup_photo_consent_body)
                            else -> stringResource(R.string.phone_setup_body)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (failed == null) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    } else if (failed == SetupFailure.PhotoConsentRequired && photoConsent != null) {
                        val proof = requireNotNull(photoConsent)
                        val user = auth.currentUser
                        val email = user?.email
                        if (com.nadim.bikepart.BuildConfig.CONNECTED_STAGING && !busy && !signingOut &&
                            email != null && user.uid == proof.account.uid && access == proof.account) {
                            ExplicitSetupPhotoAuthorization(
                                access, user.uid, email, proof.verified.datasetId,
                                model.photoAuthorizationGeneration(),
                                { model.requestSetupPhotoAuthorization(proof) }, model::completeSetupPhotoAuthorization,
                            )
                        }
                        ShopSecondaryButton(enabled = !busy && !signingOut, modifier = Modifier.fillMaxWidth(),
                            onClick = model::retryPhoneSetup) {
                            Text(stringResource(R.string.phone_setup_retry))
                        }
                    } else {
                        ShopPrimaryButton(
                            label = stringResource(R.string.phone_setup_retry),
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !busy && !signingOut,
                            onClick = model::retryPhoneSetup,
                        )
                    }
                }
            }
            ShopSecondaryButton(enabled = !signingOut, modifier = Modifier.fillMaxWidth(), onClick = ::signOut) {
                Text(stringResource(if (signingOut) R.string.google_account_signing_out else R.string.google_account_sign_out))
            }
            signOutMessage?.let {
                Text(
                    stringResource(it),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}
