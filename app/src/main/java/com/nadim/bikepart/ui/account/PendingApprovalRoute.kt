package com.nadim.bikepart.ui.account

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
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
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.exceptions.ClearCredentialException
import com.nadim.bikepart.R
import com.nadim.bikepart.ShopViewModel
import com.nadim.bikepart.sync.ShopMember
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import kotlinx.coroutines.launch

@Composable
internal fun PendingApprovalRoute(model: ShopViewModel, pending: ShopMember?) {
    if (model.approvalHubEnabled) {
        PendingShopAccessRoute(model)
        return
    }
    val auth = model.auth
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentials = remember(context) { CredentialManager.create(context) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<Int?>(null) }

    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = { ShopRouteAppBar(title = stringResource(R.string.google_account), showBack = false, enabled = !busy) },
    ) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            Text(
                stringResource(R.string.pending_approval_title),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            Text(stringResource(R.string.pending_approval_body), style = MaterialTheme.typography.bodyMedium)
            val displayName = pending?.displayName
            if (!displayName.isNullOrBlank()) {
                SelectionContainer {
                    Text(displayName)
                }
            }
            val phone = pending?.phone
            if (!phone.isNullOrBlank()) {
                SelectionContainer {
                    Text(phone)
                }
            }
            ShopSecondaryButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = model::refreshAccess) {
                Text(stringResource(R.string.shop_membership_refresh))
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
