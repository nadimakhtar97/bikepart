package com.nadim.bikepart.ui.account

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.hideFromAccessibility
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
import com.nadim.bikepart.ui.components.ShopSection
import com.nadim.bikepart.ui.components.ShopGroup
import com.nadim.bikepart.ui.components.ShopStatusChip
import com.nadim.bikepart.ui.components.ShopStatusTone
import com.nadim.bikepart.ui.components.ShopIndeterminateProgressIndicator
import com.nadim.bikepart.ui.theme.ShopSpacing
import kotlinx.coroutines.launch

@Composable
internal fun GoogleAccountRoute(
    shop: ShopSnapshot?,
    access: ShopAccess,
    model: ShopViewModel,
    showBack: Boolean = true,
    onAdminPermissions: (() -> Unit)? = null,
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
                AccountIdentityCard(identity = null, signedIn = false) {
                    GoogleSignInButton(auth, { busy = it }, { message = it }, Modifier.fillMaxWidth())
                }
            } else {
                AccountIdentityCard(identity = account.email ?: account.displayName ?: account.uid, signedIn = true)
                ShopMembershipStatus(access.takeIf { it.uid == account.uid } ?: ShopAccess(), shop, busy, model, onAdminPermissions)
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
                AccountSignOutAction(
                    busy = busy,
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
                )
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

/** The local sign-in identity is separate from server-confirmed shop access. No remote avatar is fetched. */
@Composable
internal fun AccountIdentityCard(identity: String?, signedIn: Boolean, action: @Composable () -> Unit = {}) {
    ShopGroup(spacing = ShopSpacing.medium) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
            val initial = identity?.trim()?.firstOrNull()?.uppercase() ?: "G"
            Surface(Modifier.size(64.dp), shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
                Box(contentAlignment = Alignment.Center) {
                    Text(initial, style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.semantics { hideFromAccessibility() })
                }
            }
            if (signedIn) {
                ShopStatusChip(stringResource(R.string.google_account_signed_in), ShopStatusTone.Success)
                SelectionContainer {
                    Text(identity.orEmpty(), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth())
                }
            } else {
                Text(stringResource(R.string.google_account_signed_out), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.google_account_sign_in_help), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            }
        }
        action()
    }
}

@Composable
private fun ShopMembershipStatus(access: ShopAccess, shop: ShopSnapshot?, accountBusy: Boolean, model: ShopViewModel, onAdminPermissions: (() -> Unit)?) {
    ShopAccessCard(access, accountBusy, model::refreshAccess)
    if (access.membership?.role == ShopRole.Admin && shop != null) {
        ShopSection(stringResource(R.string.iam_users_permissions)) {
            Text(stringResource(if (onAdminPermissions != null) R.string.iam_manage_help else R.string.iam_unavailable),
                style = MaterialTheme.typography.bodyMedium)
            if (onAdminPermissions != null) ShopSecondaryButton(enabled = !accountBusy,
                onClick = onAdminPermissions, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.iam_manage_access))
            }
        }
    }
}

/** Verified here means active membership confirmed, not merely a signed-in Google user. */
@Composable
internal fun ShopAccessCard(access: ShopAccess, accountBusy: Boolean, refresh: () -> Unit) {
    val member = access.membership
    val (badge, tone) = when (access.status) {
        ShopAccess.Status.Checking -> R.string.account_access_checking to ShopStatusTone.Neutral
        ShopAccess.Status.Offline -> R.string.account_access_offline to ShopStatusTone.Warning
        ShopAccess.Status.Missing -> R.string.account_access_missing to ShopStatusTone.Danger
        ShopAccess.Status.Failed -> R.string.account_access_failed to ShopStatusTone.Warning
        ShopAccess.Status.Verified -> when {
            access.pendingMember != null -> R.string.pending_approval_title to ShopStatusTone.Warning
            member != null -> R.string.account_access_verified to ShopStatusTone.Success
            else -> R.string.account_access_missing to ShopStatusTone.Danger
        }
    }
    ShopGroup(title = stringResource(R.string.account_access_heading), spacing = ShopSpacing.small) {
        ShopStatusChip(stringResource(badge), tone, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        if (member != null && access.status in setOf(ShopAccess.Status.Verified, ShopAccess.Status.Offline)) {
            val role = when (member.role) {
                ShopRole.Admin -> R.string.shop_membership_admin
                ShopRole.Owner -> R.string.shop_membership_owner
                ShopRole.Staff -> R.string.shop_membership_staff
                ShopRole.PendingApproval -> R.string.shop_membership_pending_approval
            }
            Text(stringResource(role), style = MaterialTheme.typography.titleMedium)
        }
        when (access.status) {
            ShopAccess.Status.Checking -> ShopIndeterminateProgressIndicator(Modifier.fillMaxWidth())
            ShopAccess.Status.Offline -> Text(stringResource(R.string.shop_membership_offline), style = MaterialTheme.typography.bodyMedium)
            ShopAccess.Status.Missing -> Text(stringResource(R.string.shop_membership_missing), style = MaterialTheme.typography.bodyMedium)
            ShopAccess.Status.Failed -> Text(stringResource(R.string.shop_membership_failed), style = MaterialTheme.typography.bodyMedium)
            ShopAccess.Status.Verified -> if (access.pendingMember != null) Text(stringResource(R.string.shop_membership_pending_approval),
                style = MaterialTheme.typography.bodyMedium) else if (member == null) Text(stringResource(R.string.shop_membership_missing),
                style = MaterialTheme.typography.bodyMedium)
        }
        if (access.status != ShopAccess.Status.Checking) {
            ShopSecondaryButton(enabled = !accountBusy, onClick = refresh, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.shop_membership_refresh))
            }
        }
    }
}

@Composable
internal fun AccountSignOutAction(busy: Boolean, onClick: () -> Unit) {
    ShopGroup(title = stringResource(R.string.account_session_heading), spacing = ShopSpacing.small) {
        Text(stringResource(R.string.account_sign_out_help), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = onClick, enabled = !busy,
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            modifier = Modifier.fillMaxWidth().heightIn(min = ShopSpacing.touchTarget)) {
            Text(stringResource(if (busy) R.string.google_account_signing_out else R.string.google_account_sign_out))
        }
    }
}
