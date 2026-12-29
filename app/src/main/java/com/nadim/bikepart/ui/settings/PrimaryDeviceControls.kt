package com.nadim.bikepart.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.nadim.bikepart.R
import com.nadim.bikepart.sync.PrimaryDeviceSetupState
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.mayRegisterPrimaryDevice
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.components.ShopGroup
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.components.ShopStatusChip
import com.nadim.bikepart.ui.components.ShopStatusTone
import com.nadim.bikepart.ui.components.ShopTextField

/** Registration, Admin selection and local activation are separate, visible
 * steps. No quantity list, stock allocation or implicit device replacement. */
@Composable
internal fun PrimaryDeviceControls(state: PrimaryDeviceSetupState?, verifiedAccess: Boolean, busy: Boolean,
    error: String?, onRefresh: () -> Unit, onEnroll: () -> Unit, onSelect: (String) -> Unit, onActivate: () -> Unit) {
    val member = LocalShopMembership.current ?: return
    val context = LocalContext.current
    val code = state?.deviceCode
    val remote = state?.remote
    val online = verifiedAccess && remote != null
    val seller = member.allows(ShopPermission.Checkout)
    val admin = member.role == ShopRole.Admin
    var targetCode by rememberSaveable(member.uid, state?.scope) { mutableStateOf("") }
    var confirmCode by rememberSaveable(member.uid, state?.scope) { mutableStateOf<String?>(null) }
    val selecting = admin && online && remote?.state == "unconfigured"
    val primaryReady = state?.localReady == true
    val status = when {
        state == null -> R.string.primary_setup_checking to ShopStatusTone.Neutral
        primaryReady -> R.string.primary_setup_ready to ShopStatusTone.Success
        remote == null -> R.string.primary_setup_status_unavailable to ShopStatusTone.Warning
        remote.state == "unconfigured" -> R.string.primary_setup_no_primary to ShopStatusTone.Warning
        state.selectedHere && state.localGrantPresent -> R.string.primary_setup_paused to ShopStatusTone.Warning
        state.selectedHere && remote.state in setOf("preparing", "active") -> R.string.primary_setup_needs_activation to ShopStatusTone.Warning
        remote.state == "active" -> R.string.primary_setup_secondary to ShopStatusTone.Accent
        remote.state == "preparing" -> R.string.primary_setup_other_preparing to ShopStatusTone.Warning
        else -> R.string.primary_setup_paused to ShopStatusTone.Warning
    }
    ShopGroup(title = stringResource(R.string.primary_setup_heading)) {
        ShopStatusChip(stringResource(status.first), status.second)
        Text(stringResource(R.string.primary_setup_help), style = MaterialTheme.typography.bodyMedium)
        if (primaryReady && !online) Text(stringResource(R.string.primary_setup_offline_ready), style = MaterialTheme.typography.bodyMedium)
        if (error != null) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        if (member.mayRegisterPrimaryDevice()) {
            if (code != null && state?.enrollmentVerified == true) {
                Text(stringResource(R.string.primary_setup_phone_code), style = MaterialTheme.typography.labelLarge)
                Text(code, style = MaterialTheme.typography.bodyMedium)
                ShopSecondaryButton(onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("phone code", code))
                }, enabled = !busy) { Text(stringResource(R.string.primary_setup_copy_code)) }
            } else if (state != null && !primaryReady) {
                ShopSecondaryButton(onClick = onEnroll, enabled = !busy && online) {
                    Text(stringResource(R.string.primary_setup_register))
                }
            }
            if (seller && state?.mayActivate == true) ShopPrimaryButton(stringResource(R.string.primary_setup_activate),
                enabled = !busy && online, onClick = onActivate)
        }
        if (selecting) {
            if (code != null && state?.enrollmentVerified == true) ShopSecondaryButton(onClick = { targetCode = code },
                enabled = !busy) { Text(stringResource(R.string.primary_setup_use_this_phone)) }
            ShopTextField(targetCode, { targetCode = it.trim().lowercase() },
                stringResource(R.string.primary_setup_target_code), enabled = !busy,
                supporting = stringResource(R.string.primary_setup_target_help))
            ShopPrimaryButton(stringResource(R.string.primary_setup_select),
                enabled = !busy && targetCode.matches(Regex("[a-f0-9]{64}")), onClick = { confirmCode = targetCode })
        }
        ShopSecondaryButton(onClick = onRefresh, modifier = Modifier.fillMaxWidth(), enabled = !busy) {
            Text(stringResource(R.string.primary_setup_refresh))
        }
    }
    if (selecting && confirmCode != null) AlertDialog(onDismissRequest = { confirmCode = null },
        title = { Text(stringResource(R.string.primary_setup_select)) },
        text = { Text(stringResource(R.string.primary_setup_confirm_select, confirmCode.orEmpty())) },
        confirmButton = { TextButton(onClick = { val confirmed = confirmCode; confirmCode = null; confirmed?.let(onSelect) }, enabled = !busy) {
            Text(stringResource(R.string.primary_setup_confirm))
        } }, dismissButton = { TextButton(onClick = { confirmCode = null }) { Text(stringResource(R.string.cancel)) } })
}
