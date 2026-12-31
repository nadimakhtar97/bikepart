package com.nadim.bikepart.ui.approval

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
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
import com.nadim.bikepart.ui.theme.shopIconVector
import com.nadim.bikepart.ui.theme.shopSuccessColors

@Composable
private fun ApprovalDetailRow(@DrawableRes icon: Int, label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ShopSpacing.medium), verticalAlignment = Alignment.Top) {
        Icon(shopIconVector(icon), null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(ShopSpacing.tiny)) {
            Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun ApprovalInfo(text: String) {
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer) {
        Row(Modifier.fillMaxWidth().padding(ShopSpacing.content), horizontalArrangement = Arrangement.spacedBy(ShopSpacing.medium),
            verticalAlignment = Alignment.Top) {
            Icon(shopIconVector(R.drawable.ic_warning), null, Modifier.size(24.dp))
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun ApprovalTimelineStep(label: String, done: Boolean, description: String? = null, connects: Boolean = false) {
    val success = shopSuccessColors()
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(ShopSpacing.medium), verticalAlignment = Alignment.Top) {
        Column(Modifier.width(32.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
            Surface(shape = MaterialTheme.shapes.extraLarge,
                color = if (done) success.container else MaterialTheme.colorScheme.surfaceContainerHighest,
                contentColor = if (done) success.content else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(32.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(shopIconVector(if (done) R.drawable.ic_check else R.drawable.ic_pending), null, Modifier.size(20.dp))
                }
            }
            if (connects) Spacer(Modifier.weight(1f).width(2.dp).background(success.content))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
            Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            description?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            if (connects) Spacer(Modifier.height(ShopSpacing.content))
        }
    }
}

/** Review actions are available only for a pending item supplied by the
 * verified route. Activation is a separately authorized callback, never
 * inferred from an Approved label. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ApprovalRequestContent(
    item: ApprovalUiItem,
    canReview: Boolean,
    canCancel: Boolean,
    canActivate: Boolean,
    busy: Boolean,
    error: String?,
    onDecision: (Boolean, String) -> Unit,
    onCancel: () -> Unit,
    onActivate: () -> Unit,
    activationComplete: Boolean = false,
    onRefresh: (() -> Unit)? = null,
) {
    var rejectDialog by remember(item.id, item.revision) { mutableStateOf(false) }
    var rejectReason by remember(item.id, item.revision) { mutableStateOf("") }
    var cancelDialog by remember(item.id, item.revision) { mutableStateOf(false) }
    val pending = item.status == ApprovalUiStatus.Pending
    val reviewing = canReview && pending
    val cancelling = canCancel && pending
    val activated = activationComplete && item.status == ApprovalUiStatus.Approved
    val activation = canActivate && item.status == ApprovalUiStatus.Approved && !activated
    val fontScale = LocalDensity.current.fontScale
    val success = shopSuccessColors()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val stackActions = fontScale >= 1.5f || maxWidth < 360.dp
        val decisionButtons: @Composable () -> Unit = {
            if (reviewing) {
                if (stackActions) Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                    ShopPrimaryButton(stringResource(R.string.approval_approve), enabled = !busy) { onDecision(true, "") }
                    ShopSecondaryButton(onClick = { rejectDialog = true }, modifier = Modifier.fillMaxWidth(), enabled = !busy) {
                        Text(stringResource(R.string.approval_reject))
                    }
                } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ShopSpacing.medium)) {
                    ShopSecondaryButton(onClick = { rejectDialog = true }, modifier = Modifier.weight(1f), enabled = !busy) {
                        Text(stringResource(R.string.approval_reject))
                    }
                    ShopPrimaryButton(stringResource(R.string.approval_approve), modifier = Modifier.weight(1f), enabled = !busy) {
                        onDecision(true, "")
                    }
                }
            }
            if (cancelling) ShopSecondaryButton(onClick = { cancelDialog = true }, modifier = Modifier.fillMaxWidth(), enabled = !busy) {
                Text(stringResource(R.string.approval_cancel_request))
            }
        }
        Scaffold(topBar = {
            ShopRouteAppBar(stringResource(if (canReview) R.string.approval_review_request else R.string.approval_my_request),
                showBack = true, enabled = !busy, actions = onRefresh?.let {
                    { TextButton(onClick = it, enabled = !busy) { Text(stringResource(R.string.approval_refresh)) } }
                })
        }, bottomBar = {
            if (!stackActions && (reviewing || cancelling)) Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(ShopSpacing.content)) { decisionButtons() }
            }
        }) { padding ->
            ShopRouteColumn(contentPadding = padding) {
                if (!pending) {
                    Surface(shape = MaterialTheme.shapes.large,
                        color = if (item.status == ApprovalUiStatus.Approved) success.container else MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = if (item.status == ApprovalUiStatus.Approved) success.content else MaterialTheme.colorScheme.onSurface) {
                        Row(Modifier.fillMaxWidth().padding(ShopSpacing.content), horizontalArrangement = Arrangement.spacedBy(ShopSpacing.medium),
                            verticalAlignment = Alignment.CenterVertically) {
                            Icon(shopIconVector(if (item.status == ApprovalUiStatus.Approved) R.drawable.ic_check else R.drawable.ic_pending), null, Modifier.size(28.dp))
                            Text(item.status.label(), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                val requestTitle: @Composable () -> Unit = {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ShopSpacing.medium), verticalAlignment = Alignment.Top) {
                        ApprovalTypeIcon(item.icon)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                            Text(item.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                            if (pending) ApprovalStatusChip(item.status)
                            item.description?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                        }
                    }
                }
                if (pending) requestTitle() else OutlinedCard(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                ) {
                    Box(Modifier.padding(ShopSpacing.medium)) { requestTitle() }
                }
                if (reviewing || pending) {
                    OutlinedCard(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                        Column(Modifier.padding(ShopSpacing.content), verticalArrangement = Arrangement.spacedBy(ShopSpacing.content)) {
                            ApprovalDetailRow(R.drawable.ic_person, stringResource(R.string.approval_requester), item.requester)
                            ApprovalDetailRow(R.drawable.ic_phone, stringResource(R.string.approval_device), item.device)
                            ApprovalDetailRow(R.drawable.ic_receipt, stringResource(R.string.approval_reason),
                                item.reason.ifBlank { stringResource(R.string.approval_no_reason) })
                        }
                    }
                    ApprovalInfo(stringResource(if (reviewing) R.string.approval_select_explanation else R.string.approval_pending_explanation))
                } else {
                    if (item.status == ApprovalUiStatus.Approved) {
                        Column {
                            ApprovalTimelineStep(stringResource(R.string.approval_request_submitted), true, connects = true)
                            ApprovalTimelineStep(stringResource(R.string.approval_approved), true, connects = activation || activated)
                            if (activation) ApprovalTimelineStep(stringResource(R.string.approval_activation_required), false,
                                stringResource(R.string.approval_activation_explanation))
                            else if (activated) ApprovalTimelineStep(stringResource(R.string.approval_primary_ready), true,
                                stringResource(R.string.approval_primary_ready_explanation))
                        }
                        if (activation) {
                            ShopPrimaryButton(stringResource(R.string.approval_activate_phone), enabled = !busy, onClick = onActivate)
                        } else if (!activated) ApprovalInfo(stringResource(R.string.approval_selected_explanation))
                    } else if (item.status == ApprovalUiStatus.ApprovedBlocked) {
                        ApprovalTimelineStep(stringResource(R.string.approval_request_submitted), true)
                        ApprovalInfo(stringResource(R.string.approval_blocked_explanation))
                    }
                }
                if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (stackActions) decisionButtons()
            }
        }
    }
    if (rejectDialog && reviewing && !busy) AlertDialog(
        onDismissRequest = { rejectDialog = false },
        title = { Text(stringResource(R.string.approval_reject_request)) },
        text = {
            OutlinedTextField(value = rejectReason, onValueChange = { if (it.length <= 500) rejectReason = it },
                label = { Text(stringResource(R.string.approval_reason_optional)) }, modifier = Modifier.fillMaxWidth(),
                supportingText = { Text(stringResource(R.string.approval_reason_limit)) })
        },
        confirmButton = { TextButton(onClick = { rejectDialog = false; onDecision(false, rejectReason) }) {
            Text(stringResource(R.string.approval_reject_request))
        } },
        dismissButton = { TextButton(onClick = { rejectDialog = false }) { Text(stringResource(R.string.cancel)) } },
    )
    if (cancelDialog && cancelling && !busy) AlertDialog(
        onDismissRequest = { cancelDialog = false },
        title = { Text(stringResource(R.string.approval_cancel_request)) },
        text = { Text(stringResource(R.string.approval_cancel_confirmation)) },
        confirmButton = { TextButton(onClick = { cancelDialog = false; onCancel() }) { Text(stringResource(R.string.approval_cancel_request)) } },
        dismissButton = { TextButton(onClick = { cancelDialog = false }) { Text(stringResource(R.string.cancel)) } },
    )
}
