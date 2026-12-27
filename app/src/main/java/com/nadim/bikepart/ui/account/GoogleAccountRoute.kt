package com.nadim.bikepart.ui.account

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
import androidx.credentials.exceptions.ClearCredentialException
import com.google.firebase.auth.FirebaseAuth
import androidx.compose.material3.Scaffold
import com.nadim.bikepart.R
import com.nadim.bikepart.ShopViewModel
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ProductPhotoSyncStatus
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import kotlinx.coroutines.launch

@Composable
internal fun GoogleAccountRoute(
    shop: ShopSnapshot?,
    access: ShopAccess,
    model: ShopViewModel,
    showBack: Boolean = true,
) {
    val auth = model.auth
    val context = LocalContext.current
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
                GoogleSignInButton(auth, { busy = it }, { message = it }, Modifier.fillMaxWidth())
            } else {
                Text(stringResource(R.string.google_account_signed_in), style = MaterialTheme.typography.titleMedium)
                SelectionContainer {
                    Text(account.email ?: account.displayName ?: account.uid)
                }
                ShopMembershipStatus(access.takeIf { it.uid == account.uid } ?: ShopAccess(), shop, busy, model)
                val email = account.email
                val managedMode by model.managedPhotoMode.collectAsStateWithLifecycle()
                val verifiedAdmin = access.uid == account.uid && access.status == ShopAccess.Status.Verified && access.membership?.role == ShopRole.Admin
                if (model.managedPhotosEnabled && shop?.managedPhotoMode == true && verifiedAdmin) {
                    androidx.compose.runtime.key(account.uid, shop.datasetId, model.photoAuthorizationGeneration()) {
                        ManagedPhotoAccountSettings(model, model.photoAuthorizationGeneration())
                    }
                } else if ((!model.managedPhotosEnabled || managedMode == com.nadim.bikepart.sync.ManagedPhotoMode.Legacy) && com.nadim.bikepart.shop.productPhotoDriveAvailable(context) && email != null && access.uid == account.uid && access.status == ShopAccess.Status.Verified &&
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
        ShopRole.PendingApproval -> R.string.shop_membership_pending_approval
        null -> when (access.status) {
            ShopAccess.Status.Missing -> R.string.shop_membership_missing
            ShopAccess.Status.Failed -> R.string.shop_membership_failed
            else -> R.string.shop_membership_checking
        }
    }
    Text(stringResource(status), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    if (access.pendingMember != null) {
        Text(stringResource(R.string.pending_approval_title))
    }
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
