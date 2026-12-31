package com.nadim.bikepart.ui.approval

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.R
import com.nadim.bikepart.sync.PendingShopAccessApprovalStatus
import com.nadim.bikepart.sync.PendingShopAccessIntent
import com.nadim.bikepart.ui.components.*
import com.nadim.bikepart.ui.theme.ShopSpacing
import com.nadim.bikepart.ui.theme.shopIconVector
import com.nadim.bikepart.ui.theme.shopSuccessColors

/** Only server-confirmed minimal status or the locally retained exact intent
 * is displayed. An approved record does not authorize the private workspace. */
internal data class ShopAccessApplicantView(
    val record: PendingShopAccessApprovalStatus? = null,
    val retained: PendingShopAccessIntent? = null,
    val checked: Boolean = true,
    val failed: Boolean = false,
)

private fun PendingShopAccessApprovalStatus.uiStatus(): ApprovalUiStatus = when (status) {
    "PENDING" -> ApprovalUiStatus.Pending
    "APPROVED" -> when (effectState) {
        "COMPLETED" -> ApprovalUiStatus.Approved
        "BLOCKED" -> ApprovalUiStatus.ApprovedBlocked
        else -> ApprovalUiStatus.ApprovedExecutionPending
    }
    "REJECTED" -> ApprovalUiStatus.Rejected
    "CANCELLED" -> ApprovalUiStatus.Cancelled
    "EXPIRED" -> ApprovalUiStatus.Expired
    else -> ApprovalUiStatus.Invalidated
}

@Composable
private fun ShopAccessCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(ShopSpacing.content),
            verticalArrangement = Arrangement.spacedBy(ShopSpacing.small), content = content)
    }
}

@Composable
internal fun ShopAccessApplicantContent(
    accountName: String,
    view: ShopAccessApplicantView,
    busy: Boolean,
    onSubmit: (String) -> Unit,
    onRefresh: () -> Unit,
    onCancel: (PendingShopAccessApprovalStatus) -> Unit,
    onSignOut: () -> Unit,
) {
    val record = view.record
    val retained = view.retained
    var reason by remember(record?.requestId, retained?.requestId) { mutableStateOf("") }
    var cancelDialog by remember(record?.requestId, record?.revision) { mutableStateOf(false) }
    val confirmed = record != null
    val otherPending = retained != null && record?.status in setOf("PENDING", "APPROVED")
    val mayRequest = view.checked && !view.failed && retained == null &&
        (record == null || record.status in setOf("REJECTED", "CANCELLED", "EXPIRED", "INVALIDATED"))
    val canCancel = confirmed && record?.status == "PENDING" && view.checked && !view.failed
    val approved = confirmed && record?.status == "APPROVED"
    val completed = approved && record?.effectState == "COMPLETED"
    val label = when {
        retained != null -> R.string.shop_access_request_title
        approved -> R.string.shop_access_approved_title
        record?.status == "PENDING" -> R.string.shop_access_awaiting
        else -> R.string.shop_access_request_title
    }
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val stackActions = fontScale >= 1.5f || maxWidth < 360.dp
        val topSignOut = !stackActions && record?.status == "PENDING" && retained == null
        val actionButtons: @Composable () -> Unit = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                if (retained != null) {
                    ShopPrimaryButton(stringResource(R.string.approval_retry_request), enabled = !busy && !otherPending) {
                        onSubmit(retained.reason)
                    }
                    ShopSecondaryButton(onClick = onRefresh, modifier = Modifier.fillMaxWidth(), enabled = !busy) {
                        Text(stringResource(R.string.shop_access_check_status))
                    }
                } else if (mayRequest) ShopPrimaryButton(stringResource(R.string.approval_send_request), enabled = !busy) {
                    onSubmit(reason)
                } else ShopPrimaryButton(stringResource(if (completed) R.string.shop_access_refresh_access else R.string.shop_access_refresh_status),
                    enabled = !busy, onClick = onRefresh)
                if (canCancel) ShopSecondaryButton(onClick = { cancelDialog = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.approval_cancel_request))
                }
                if (!topSignOut) TextButton(onClick = onSignOut, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.google_account_sign_out))
                }
            }
        }
        Scaffold(modifier = ShopRouteScaffoldModifier,
            topBar = { ShopRouteAppBar(stringResource(R.string.shop_access_title), showBack = false, actions = if (topSignOut) {
                { TextButton(onClick = onSignOut) { Text(stringResource(R.string.google_account_sign_out)) } }
            } else null) },
            bottomBar = {
                if (!stackActions) Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(ShopSpacing.content)) { actionButtons() }
                }
            }
        ) { padding ->
            ShopRouteColumn(contentPadding = padding) {
                if (completed) PendingAccessIcon(true, Modifier.size(48.dp))
                else ApprovalTypeIcon(if (confirmed) R.drawable.ic_pending else R.drawable.ic_person)
                Text(stringResource(label), style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                if (confirmed && record != null) {
                    if (completed) {
                        val success = shopSuccessColors()
                        Surface(color = success.container, contentColor = success.content, shape = MaterialTheme.shapes.extraLarge) {
                            Text(stringResource(R.string.shop_access_verifying), Modifier.padding(horizontal = ShopSpacing.medium, vertical = ShopSpacing.tiny),
                                style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        }
                    } else ApprovalStatusChip(record.uiStatus())
                    ShopAccessCard {
                        Text(stringResource(if (retained != null) R.string.shop_access_existing_request else R.string.shop_access_your_request), style = MaterialTheme.typography.labelLarge)
                        Text(stringResource(R.string.shop_access_title), style = MaterialTheme.typography.titleMedium)
                        Text(record.reason.ifBlank { stringResource(R.string.approval_no_reason) })
                        if (record.status == "REJECTED" && !record.decisionReason.isNullOrBlank()) {
                            Text(stringResource(R.string.shop_access_rejection_reason), style = MaterialTheme.typography.labelLarge)
                            Text(record.decisionReason)
                        }
                    }
                    if (record.status == "PENDING" || record.status == "APPROVED") {
                        Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.medium)) {
                            PendingAccessStep(stringResource(R.string.approval_request_submitted), true,
                                stringResource(R.string.shop_access_received))
                            PendingAccessStep(stringResource(R.string.shop_access_admin_review), approved,
                                stringResource(if (approved) R.string.approval_approved else R.string.shop_access_waiting_decision))
                            PendingAccessStep(stringResource(R.string.shop_access_verify_membership), false,
                                stringResource(R.string.shop_access_access_locked))
                        }
                    }
                }
                if (record == null || retained != null || mayRequest) {
                    Text(stringResource(R.string.shop_access_request_body))
                    ShopAccessCard {
                        Text(stringResource(R.string.shop_access_your_account), style = MaterialTheme.typography.labelLarge)
                        Text(accountName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                    }
                }
                if (retained != null) {
                    ShopAccessCard {
                        Text(stringResource(R.string.shop_access_not_confirmed), style = MaterialTheme.typography.labelLarge)
                        Text(stringResource(R.string.shop_access_connection_interrupted), style = MaterialTheme.typography.titleLarge)
                        Text(retained.reason.ifBlank { stringResource(R.string.approval_no_reason) })
                        Text(stringResource(R.string.shop_access_retry_explanation))
                    }
                    if (otherPending) Text(stringResource(R.string.shop_access_other_pending))
                } else if (mayRequest) {
                    ShopTextField(value = reason, onValueChange = { next ->
                        if (next.length <= 500 && next.none { it.code in 0..31 || it.code in 127..159 ||
                                it.code in 0x202a..0x202e || it.code in 0x2066..0x2069 }) reason = next
                    }, label = stringResource(R.string.approval_reason_optional), modifier = Modifier.heightIn(min = 112.dp), enabled = !busy, singleLine = false,
                        supporting = stringResource(R.string.shop_access_reason_count, reason.length))
                }
                if (record?.status in setOf("PENDING", "APPROVED") && retained == null) {
                    Text(stringResource(R.string.shop_access_still_locked), style = MaterialTheme.typography.bodySmall)
                } else ShopAccessCard {
                    Row(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small), verticalAlignment = Alignment.Top) {
                        Icon(shopIconVector(R.drawable.ic_lock), null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                            Text(stringResource(R.string.shop_access_access_locked), style = MaterialTheme.typography.titleMedium)
                            Text(stringResource(R.string.shop_access_verify_explanation))
                        }
                    }
                }
                if (view.failed) Text(stringResource(R.string.approval_load_failed),
                    color = MaterialTheme.colorScheme.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                if (!view.checked && !view.failed || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (stackActions) actionButtons()
            }
        }
    }
    if (cancelDialog && canCancel && record != null && !busy) AlertDialog(
        onDismissRequest = { cancelDialog = false },
        title = { Text(stringResource(R.string.approval_cancel_request)) },
        text = { Text(stringResource(R.string.approval_cancel_confirmation)) },
        confirmButton = { TextButton(onClick = { cancelDialog = false; onCancel(record) }) {
            Text(stringResource(R.string.approval_cancel_request))
        } },
        dismissButton = { TextButton(onClick = { cancelDialog = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
internal fun PendingAccessStep(title: String, done: Boolean, description: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.medium), verticalAlignment = Alignment.Top) {
        PendingAccessIcon(done, Modifier.size(36.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(description, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun PendingAccessIcon(done: Boolean, modifier: Modifier) {
    val success = shopSuccessColors()
    val colors = MaterialTheme.colorScheme
    Surface(modifier = modifier, shape = MaterialTheme.shapes.medium,
        color = if (done) success.container else colors.surfaceContainerHigh,
        contentColor = if (done) success.content else colors.onSurfaceVariant) {
        Box(contentAlignment = Alignment.Center) {
            Icon(shopIconVector(if (done) R.drawable.ic_check else R.drawable.ic_pending), null, Modifier.size(24.dp))
        }
    }
}
