package com.nadim.bikepart.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.nadim.bikepart.R
import com.nadim.bikepart.sync.PrimaryDeviceSetupState
import com.nadim.bikepart.sync.PrimaryLostCountInput
import com.nadim.bikepart.sync.PrimaryLostRecoveryAction
import com.nadim.bikepart.sync.PrimaryLostRecoveryUiState
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.components.ShopGroup
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.components.ShopStatusChip
import com.nadim.bikepart.ui.components.ShopStatusTone
import com.nadim.bikepart.ui.components.ShopTextField
import java.util.UUID

/** Recovery is explicit and distinct from normal phone replacement. */
@Composable
internal fun PrimaryLostRecoveryControls(setup: PrimaryDeviceSetupState?, verified: Boolean, busy: Boolean,
    recovery: PrimaryLostRecoveryUiState?, failed: Boolean, onAction: (PrimaryLostRecoveryAction) -> Unit) {
    val member = LocalShopMembership.current
    if (member?.role != ShopRole.Admin) return
    val remote = setup?.remote
    val state = recovery?.takeIf { it.scope == setup?.scope && it.actorUid == member.uid &&
        (remote == null || it.recovery.authorityEpoch == remote.authorityEpoch) }
    val canDeclare = verified && remote?.state in setOf("active", "draining")
    val mayDiscover = verified && remote?.state == "recovery-required" && state == null
    val activeRecovery = remote?.state == "recovery-required" || state != null
    if (!canDeclare && !activeRecovery) return
    var declare by remember(member.uid, setup?.scope, remote?.authorityEpoch, remote?.primaryInstallationId, remote?.state) { mutableStateOf(false) }
    var physical by remember(declare) { mutableStateOf(false) }
    var unsynced by remember(declare) { mutableStateOf(false) }
    var confirmResolve by remember(state?.recovery?.recoveryId) { mutableStateOf(false) }
    LaunchedEffect(mayDiscover, busy, failed, remote?.authorityEpoch) {
        if (mayDiscover && !busy && !failed && remote != null) onAction(PrimaryLostRecoveryAction.Discover(remote))
    }
    val status = state?.recovery
    LaunchedEffect(status?.recoveryId, status?.state, status?.verifiedStock, status?.verifiedCatalog, busy, failed, verified) {
        // A bounded batch is executed per action; progress lives server-side.
        if (verified && !busy && !failed && status?.state == "verifying") onAction(PrimaryLostRecoveryAction.ContinueVerification)
    }
    ShopGroup(title = stringResource(R.string.primary_recovery_title)) {
        if (canDeclare && state == null) {
            Text(stringResource(R.string.primary_recovery_lost_help), style = MaterialTheme.typography.bodyMedium)
            ShopSecondaryButton(onClick = { declare = true }, enabled = !busy) { Text(stringResource(R.string.primary_recovery_declare)) }
        }
        if (failed) Text(stringResource(R.string.primary_recovery_reply_unconfirmed), color = MaterialTheme.colorScheme.error)
        if (state == null && mayDiscover) ShopSecondaryButton(onClick = {
            if (remote != null) onAction(PrimaryLostRecoveryAction.Discover(remote))
        }, enabled = !busy) { Text(stringResource(R.string.primary_recovery_resume)) }
        if (state != null && status != null) {
            ShopStatusChip(stringResource(when (status.state) {
                "counting" -> R.string.primary_recovery_counting
                "verifying" -> R.string.primary_recovery_verifying
                else -> R.string.primary_recovery_complete
            }), if (status.state == "retired") ShopStatusTone.Success else ShopStatusTone.Warning)
            Text(stringResource(R.string.primary_recovery_counted, status.countedProducts), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.primary_recovery_unknown, status.resolvedRequests), style = MaterialTheme.typography.bodyMedium)
            if (status.missingProductIds.isNotEmpty()) Text(stringResource(R.string.primary_recovery_missing, status.missingProductIds.size),
                color = MaterialTheme.colorScheme.error)
            if (status.state == "counting") {
                Text(stringResource(R.string.primary_recovery_counts_help))
                if (!state.resolutionDone) ShopSecondaryButton(onClick = { confirmResolve = true },
                    enabled = verified && !busy && state.uncertainCounts.isEmpty()) { Text(stringResource(R.string.primary_recovery_resolve_requests)) }
                if (state.uncertainCounts.isNotEmpty()) {
                    Text(stringResource(R.string.primary_recovery_uncertain_counts), color = MaterialTheme.colorScheme.error)
                    ShopSecondaryButton(onClick = { onAction(PrimaryLostRecoveryAction.RetryCounts) },
                        enabled = verified && !busy) { Text(stringResource(R.string.primary_recovery_retry_counts)) }
                }
                val page = state.page
                var entries by remember(status.recoveryId, state.afterProductId, page) { mutableStateOf(emptyMap<String, String>()) }
                for (product in page?.products.orEmpty()) {
                    Column {
                        Text(product.title, style = MaterialTheme.typography.titleMedium)
                        Text("BP-" + product.productId.uppercase(), style = MaterialTheme.typography.labelSmall)
                        Text(stringResource(R.string.primary_recovery_system_quantity, product.onHand))
                        if (product.deleted) Text(stringResource(R.string.primary_recovery_deleted_count))
                        if (product.archived) Text(stringResource(R.string.primary_recovery_archived_count))
                        product.countedQuantity?.let {
                            Text(stringResource(R.string.primary_recovery_saved_quantity, it), color = MaterialTheme.colorScheme.primary)
                        }
                        val raw = entries[product.productId].orEmpty()
                        ShopTextField(raw, { value ->
                            if (value.all(Char::isDigit) && value.length <= 19) entries = entries + (product.productId to value)
                        }, stringResource(R.string.primary_recovery_count_input),
                            enabled = verified && !busy && state.uncertainCounts.isEmpty(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            error = if (raw.isNotEmpty() && (raw.toLongOrNull() == null || product.archived && raw.toLongOrNull() != 0L))
                                stringResource(R.string.primary_recovery_invalid_count) else null,
                            contentDescription = stringResource(R.string.primary_recovery_count_for, product.title))
                    }
                }
                val chosen = page?.products.orEmpty().filter { entries[it.productId].orEmpty().isNotEmpty() }
                val canSave = chosen.isNotEmpty() && chosen.all {
                    val value = entries[it.productId]?.toLongOrNull()
                    value != null && (!it.archived || value == 0L)
                }
                ShopPrimaryButton(stringResource(R.string.primary_recovery_save_counts), enabled = verified && !busy &&
                    state.uncertainCounts.isEmpty() && canSave, onClick = {
                        onAction(PrimaryLostRecoveryAction.Record(chosen.map {
                            PrimaryLostCountInput(it.productId, requireNotNull(entries[it.productId]?.toLongOrNull()),
                                UUID.randomUUID().toString(), it.countVersion)
                        }))
                    })
                val pageReady = entries.values.all { it.isEmpty() } && state.uncertainCounts.isEmpty()
                Row(Modifier.fillMaxWidth()) {
                    ShopSecondaryButton(onClick = { onAction(PrimaryLostRecoveryAction.PreviousPage) },
                        modifier = Modifier.weight(1f), enabled = verified && !busy && pageReady && state.previousPages.isNotEmpty()) {
                        Text(stringResource(R.string.primary_recovery_previous))
                    }
                    ShopSecondaryButton(onClick = { onAction(PrimaryLostRecoveryAction.NextPage) },
                        modifier = Modifier.weight(1f), enabled = verified && !busy && pageReady && page?.done == false) {
                        Text(stringResource(R.string.primary_recovery_next))
                    }
                }
                ShopSecondaryButton(onClick = { onAction(PrimaryLostRecoveryAction.BeginVerification) },
                    enabled = verified && !busy && pageReady && state.resolutionDone) { Text(stringResource(R.string.primary_recovery_verify)) }
            } else if (status.state == "verifying") {
                Text(stringResource(R.string.primary_recovery_scan_progress, status.verifiedStock, status.verifiedCatalog))
                if (failed) ShopPrimaryButton(stringResource(R.string.primary_recovery_continue), enabled = verified && !busy,
                    onClick = { onAction(PrimaryLostRecoveryAction.ContinueVerification) })
            } else Text(stringResource(R.string.primary_recovery_complete_help))
            ShopSecondaryButton(onClick = { onAction(PrimaryLostRecoveryAction.Refresh) }, enabled = verified && !busy) {
                Text(stringResource(R.string.primary_setup_refresh))
            }
        }
    }
    if (declare && canDeclare && remote != null) AlertDialog(onDismissRequest = { declare = false },
        title = { Text(stringResource(R.string.primary_recovery_declare)) },
        text = {
            Column {
                Text(stringResource(R.string.primary_recovery_declare_help))
                Row { Checkbox(physical, { physical = it }); Text(stringResource(R.string.primary_recovery_ack_physical)) }
                Row { Checkbox(unsynced, { unsynced = it }); Text(stringResource(R.string.primary_recovery_ack_unsynced)) }
            }
        },
        confirmButton = { TextButton(onClick = {
            declare = false
            onAction(PrimaryLostRecoveryAction.Declare(remote, physical, unsynced))
        }, enabled = !busy && physical && unsynced) { Text(stringResource(R.string.primary_recovery_confirm)) } },
        dismissButton = { TextButton(onClick = { declare = false }) { Text(stringResource(R.string.cancel)) } })
    if (confirmResolve && state != null) AlertDialog(onDismissRequest = { confirmResolve = false },
        title = { Text(stringResource(R.string.primary_recovery_resolve_requests)) },
        text = { Text(stringResource(R.string.primary_recovery_resolve_help)) },
        confirmButton = { TextButton(onClick = { confirmResolve = false; onAction(PrimaryLostRecoveryAction.ResolveRequests) },
            enabled = !busy && verified) { Text(stringResource(R.string.primary_recovery_confirm)) } },
        dismissButton = { TextButton(onClick = { confirmResolve = false }) { Text(stringResource(R.string.cancel)) } })
}
