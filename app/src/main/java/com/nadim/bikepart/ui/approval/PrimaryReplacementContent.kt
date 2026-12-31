package com.nadim.bikepart.ui.approval

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.R
import com.nadim.bikepart.ui.components.*
import com.nadim.bikepart.ui.theme.ShopSpacing

@Composable
private fun ReplacementCard(label: String, value: String, detail: String? = null) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(ShopSpacing.content), verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
            Text(label, style = MaterialTheme.typography.labelLarge)
            Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

private fun validReason(text: String): Boolean = text.length <= 500 && text.none {
    it.code in 0..31 || it.code in 127..159 || it.code in 0x202a..0x202e || it.code in 0x2066..0x2069
}

/** The form never provides authority identities to the user or accepts a
 * requested old device ID; the current verified setup owns the exact target. */
@Composable
internal fun PrimaryReplacementRequestContent(deviceLabel: String, retainedReason: String?,
    canSend: Boolean, busy: Boolean, error: String?, onSubmit: (String) -> Unit, onCancel: () -> Unit,
    currentPrimaryState: String? = "active") {
    var reason by remember(deviceLabel, retainedReason) { mutableStateOf(retainedReason.orEmpty()) }
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val stack = maxWidth < 360.dp || fontScale >= 1.5f
        val actions: @Composable () -> Unit = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                ShopPrimaryButton(stringResource(if (retainedReason == null) R.string.approval_send_replacement else R.string.approval_retry_request),
                    enabled = canSend && !busy) { onSubmit(retainedReason ?: reason) }
                ShopSecondaryButton(onClick = onCancel, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.cancel)) }
            }
        }
        Scaffold(topBar = { ShopRouteAppBar(stringResource(if(stack) R.string.approval_primary_phone_short else R.string.primary_setup_heading), true, enabled = !busy) },
            bottomBar = { if (!stack) Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(ShopSpacing.content)) { actions() }
            } }) { padding ->
            ShopRouteColumn(contentPadding = padding) {
                ApprovalTypeIcon(R.drawable.ic_phone)
                Text(stringResource(R.string.approval_request_replacement), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.approval_replacement_request_body), style = MaterialTheme.typography.bodyMedium)
                ReplacementCard(stringResource(R.string.approval_current_primary), stringResource(when (currentPrimaryState) {
                    "active" -> R.string.approval_other_active
                    "draining" -> R.string.primary_setup_draining
                    "retired" -> R.string.primary_setup_retired
                    else -> R.string.approval_check_primary_status
                }), stringResource(R.string.approval_old_authority))
                ReplacementCard(stringResource(R.string.approval_this_registered_phone), deviceLabel, stringResource(R.string.approval_replacement_not_active))
                if (retainedReason != null) ReplacementCard(stringResource(R.string.shop_access_not_confirmed), retainedReason.ifBlank { stringResource(R.string.approval_no_reason) },
                    stringResource(R.string.shop_access_retry_explanation))
                else ShopTextField(reason, { if (validReason(it)) reason = it }, stringResource(R.string.approval_reason_optional),
                    modifier = Modifier.heightIn(min = 112.dp), enabled = !busy, singleLine = false,
                    supporting = stringResource(R.string.shop_access_reason_count, reason.length))
                ReplacementCard(stringResource(R.string.approval_replacement_normal_only), stringResource(R.string.approval_replacement_explanation))
                if (!canSend) Text(stringResource(R.string.approval_draft_not_sent), color = MaterialTheme.colorScheme.onSurfaceVariant)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (stack) actions()
            }
        }
    }
}

/** A replacement review authorizes normal drain only. It never renders
 * Activate or Select actions; actual primary setup independently proves them. */
@Composable
internal fun PrimaryReplacementReviewContent(item: ApprovalUiItem, canReview: Boolean, canCancel: Boolean,
    busy: Boolean, error: String?, currentPrimaryState: String?, onDecision: (Boolean, String) -> Unit,
    onCancel: () -> Unit, onRefresh: () -> Unit, onViewSync: () -> Unit) {
    val pending = item.status == ApprovalUiStatus.Pending
    val approved = item.status == ApprovalUiStatus.Approved
    val reviewing = pending && canReview
    val cancelling = pending && canCancel
    var confirm by remember(item.id, item.revision) { mutableStateOf(false) }
    var reject by remember(item.id, item.revision) { mutableStateOf(false) }
    var cancel by remember(item.id, item.revision) { mutableStateOf(false) }
    var reason by remember(item.id, item.revision) { mutableStateOf("") }
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val stack = maxWidth < 360.dp || fontScale >= 1.5f
        val actions: @Composable () -> Unit = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                if (reviewing) {
                    ShopPrimaryButton(stringResource(R.string.approval_approve_drain), enabled = !busy) { confirm = true }
                    ShopSecondaryButton(onClick = { reject = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.approval_reject)) }
                } else if (cancelling) ShopSecondaryButton(onClick = { cancel = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.approval_cancel_request)) }
                else if (approved) {
                    ShopPrimaryButton(stringResource(R.string.approval_refresh_primary_status), enabled = !busy, onClick = onRefresh)
                    ShopSecondaryButton(onClick = onViewSync, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.approval_view_sync_status)) }
                }
            }
        }
        Scaffold(topBar = { ShopRouteAppBar(stringResource(if (canReview && stack) R.string.permission_change_review_short else if (canReview) R.string.approval_review_request else R.string.approval_my_request), true, enabled = !busy,
            actions = { TextButton(onClick = onRefresh, enabled = !busy) { Text(stringResource(R.string.approval_refresh)) } }) },
            bottomBar = { if (!stack && (reviewing || cancelling || approved)) Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(ShopSpacing.content)) { actions() }
            } }) { padding ->
            ShopRouteColumn(contentPadding = padding) {
                Row(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.medium), verticalAlignment = Alignment.Top) {
                    ApprovalTypeIcon(if (approved) R.drawable.ic_check else R.drawable.ic_phone)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                        Text(if (approved) stringResource(R.string.approval_drain_requested) else item.title,
                            style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        ApprovalStatusChip(item.status)
                    }
                }
                if (pending) ReplacementCard(stringResource(R.string.approval_requester), item.requester,
                    item.reason.ifBlank { stringResource(R.string.approval_no_reason) })
                val current = when (currentPrimaryState) {
                    "active" -> R.string.primary_setup_secondary
                    "draining" -> R.string.primary_setup_draining
                    "retired" -> R.string.primary_setup_retired
                    "preparing" -> R.string.primary_setup_other_preparing
                    "recovery-required" -> R.string.primary_setup_recovery_required
                    "unconfigured" -> R.string.primary_setup_no_primary
                    else -> R.string.approval_check_primary_status
                }
                ReplacementCard(stringResource(R.string.approval_current_primary), stringResource(current),
                    stringResource(if (pending) R.string.approval_normal_drain_not_retired else R.string.approval_old_authority))
                ReplacementCard(stringResource(R.string.approval_requested_phone), item.device, stringResource(R.string.approval_replacement_not_active))
                if (pending) {
                    Text(stringResource(R.string.approval_replacement_effect_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.approval_replacement_explanation))
                } else if (approved) {
                    PendingAccessStep(stringResource(R.string.approval_admin_review_status),true,stringResource(R.string.approval_drain_requested))
                    PendingAccessStep(stringResource(R.string.approval_reconcile_and_seal),false,stringResource(R.string.approval_old_phone_must_retire))
                    PendingAccessStep(stringResource(R.string.approval_select_after_retire),false,stringResource(R.string.approval_separate_selection))
                    PendingAccessStep(stringResource(R.string.approval_replacement_verify_activate),false,stringResource(R.string.approval_replacement_not_active))
                } else Text(stringResource(R.string.approval_replacement_no_effect))
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (stack) actions()
            }
        }
    }
    if (confirm && reviewing && !busy) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.approval_confirm_drain)) },
        text = { Text(stringResource(R.string.approval_replacement_explanation)) },
        confirmButton = { TextButton(onClick = { confirm = false; onDecision(true, "") }) { Text(stringResource(R.string.approval_confirm_drain)) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.cancel)) } })
    if (reject && reviewing && !busy) AlertDialog(onDismissRequest = { reject = false },
        title = { Text(stringResource(R.string.approval_reject_request)) },
        text = { ShopTextField(reason, { if (validReason(it)) reason = it }, stringResource(R.string.approval_reason_optional), singleLine = false) },
        confirmButton = { TextButton(onClick = { reject = false; onDecision(false, reason) }) { Text(stringResource(R.string.approval_reject_request)) } },
        dismissButton = { TextButton(onClick = { reject = false }) { Text(stringResource(R.string.cancel)) } })
    if (cancel && cancelling && !busy) AlertDialog(onDismissRequest = { cancel = false }, title = { Text(stringResource(R.string.approval_cancel_request)) },
        text = { Text(stringResource(R.string.approval_cancel_confirmation)) },
        confirmButton = { TextButton(onClick = { cancel = false; onCancel() }) { Text(stringResource(R.string.approval_cancel_request)) } },
        dismissButton = { TextButton(onClick = { cancel = false }) { Text(stringResource(R.string.cancel)) } })
}
