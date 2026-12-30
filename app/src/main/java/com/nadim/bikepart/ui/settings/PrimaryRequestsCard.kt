package com.nadim.bikepart.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.nadim.bikepart.R
import com.nadim.bikepart.shop.indianNumber
import com.nadim.bikepart.sync.PrimaryRequestDashboard
import com.nadim.bikepart.sync.PrimaryRequestDashboardItem
import com.nadim.bikepart.sync.PrimaryRequestGroup
import com.nadim.bikepart.sync.primaryRequestGroup
import com.nadim.bikepart.ui.components.ShopGroup
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.components.ShopStatusChip
import com.nadim.bikepart.ui.components.ShopStatusTone
import com.nadim.bikepart.ui.theme.ShopSpacing

/** The owner does not approve each sale manually. Show actual durable states,
 * not a success toast from the submitting phone. */
@Composable
internal fun PrimaryRequestsCard(dashboard: PrimaryRequestDashboard?, remoteVerified: Boolean, busy: Boolean,
    onCancel: (PrimaryRequestDashboardItem) -> Unit) {
    ShopGroup(title = stringResource(R.string.primary_requests_heading)) {
        Text(stringResource(R.string.primary_requests_help), style = MaterialTheme.typography.bodyMedium)
        if (dashboard == null) Text(stringResource(R.string.primary_requests_not_registered), style = MaterialTheme.typography.bodyMedium)
        else {
            RequestDirection(dashboard, "outgoing", R.string.primary_requests_yours, remoteVerified, busy, onCancel)
            if (dashboard.primary) {
                HorizontalDivider()
                RequestDirection(dashboard, "incoming", R.string.primary_requests_incoming, remoteVerified, busy, onCancel)
            }
        }
    }
}

@Composable
private fun RequestDirection(dashboard: PrimaryRequestDashboard, direction: String, title: Int, remoteVerified: Boolean,
    busy: Boolean, onCancel: (PrimaryRequestDashboardItem) -> Unit) {
    var expanded by rememberSaveable(dashboard.member, dashboard.datasetId, direction) { mutableStateOf(false) }
    var confirmId by rememberSaveable(dashboard.member, dashboard.datasetId, direction) { mutableStateOf<String?>(null) }
    Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small), verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
        for (group in PrimaryRequestGroup.entries) {
            val count = dashboard.total(direction, group)
            ShopStatusChip(stringResource(R.string.primary_requests_metric, stringResource(group.label()), indianNumber(count)),
                if (count > 0) group.tone() else ShopStatusTone.Neutral)
        }
    }
    val recent = dashboard.recent.filter { it.direction == direction }
    if (recent.isEmpty()) Text(stringResource(R.string.primary_requests_empty), style = MaterialTheme.typography.bodyMedium)
    val sections = recent.groupBy { it.kind == "checkout" }
    for ((checkout, items) in sections) {
        Text(stringResource(if (checkout) R.string.primary_requests_recent_checkout else R.string.primary_requests_recent_stock),
            style = MaterialTheme.typography.labelLarge)
        for (item in items.take(if (expanded) 20 else 5)) {
            HorizontalDivider()
            RequestRow(item, remoteVerified, busy) { confirmId = item.requestId }
        }
    }
    if (sections.values.any { it.size > 5 }) ShopSecondaryButton(onClick = { expanded = !expanded }, enabled = !busy,
        modifier = Modifier.fillMaxWidth()) { Text(stringResource(if (expanded) R.string.primary_requests_show_less else R.string.primary_requests_show_more)) }
    val pending = recent.singleOrNull { it.requestId == confirmId && it.canCancel }
    LaunchedEffect(confirmId, pending?.state) { if (confirmId != null && pending == null) confirmId = null }
    if (pending != null) AlertDialog(onDismissRequest = { confirmId = null },
        title = { Text(stringResource(R.string.primary_requests_cancel_title)) },
        text = { Text(stringResource(R.string.primary_requests_cancel_help)) },
        confirmButton = { TextButton(enabled = !busy && (pending.state == "unsent" || remoteVerified), onClick = {
            confirmId = null
            onCancel(pending)
        }) { Text(stringResource(R.string.primary_checkout_cancel_request)) } },
        dismissButton = { TextButton(onClick = { confirmId = null }) { Text(stringResource(R.string.cancel)) } })
}

@Composable
private fun RequestRow(item: PrimaryRequestDashboardItem, remoteVerified: Boolean, busy: Boolean, onCancel: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.tiny)) {
        val label = when (item.kind) {
            "checkout" -> item.cartNumber?.let { stringResource(R.string.primary_requests_cart_number, indianNumber(it)) }
                ?: stringResource(R.string.primary_requests_checkout)
            "arrival" -> stringResource(R.string.primary_requests_arrival)
            "opening" -> stringResource(R.string.primary_requests_opening)
            "archive" -> stringResource(R.string.primary_requests_archive)
            "delete" -> stringResource(R.string.primary_requests_delete)
            "restore" -> stringResource(R.string.primary_requests_restore)
            else -> stringResource(R.string.primary_requests_correction)
        }
        Text(label, style = MaterialTheme.typography.bodyLarge)
        item.productTitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        Text(stringResource(R.string.primary_requests_reference, item.requestId.takeLast(8)), style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        val group = primaryRequestGroup(item.kind, item.direction, item.state)
        val status = when (item.state) {
            "unsent" -> R.string.primary_requests_unsent
            "submit-pending" -> R.string.primary_requests_uncertain
            "pending" -> R.string.primary_checkout_waiting_primary
            "claimed" -> R.string.primary_checkout_processing
            "local-sale", "local-movement" -> R.string.primary_requests_local_saved
            "local-rejected" -> R.string.primary_requests_local_rejected
            "confirmed" -> if (item.kind == "checkout" && item.direction == "outgoing") R.string.primary_checkout_recovering_receipt else R.string.primary_requests_confirmed
            "applied" -> R.string.primary_requests_confirmed
            "cancelled" -> R.string.primary_checkout_cancelled
            "terminal-closed" -> if (item.rejectionReason == "primary-lost-review") R.string.primary_lost_review_closed else R.string.primary_checkout_already_sold
            else -> when (item.rejectionReason) {
                "cart-already-sold" -> R.string.primary_checkout_already_sold
                "primary-lost-review" -> R.string.primary_request_lost_review
                else -> R.string.primary_requests_rejected
            }
        }
        ShopStatusChip(stringResource(status), group.tone())
        if (item.canCancel) ShopSecondaryButton(onClick = onCancel, enabled = !busy && (item.state == "unsent" || remoteVerified)) {
            Text(stringResource(R.string.primary_checkout_cancel_request))
        }
    }
}

private fun PrimaryRequestGroup.label(): Int = when (this) {
    PrimaryRequestGroup.Waiting -> R.string.primary_requests_waiting
    PrimaryRequestGroup.Processing -> R.string.primary_requests_processing
    PrimaryRequestGroup.Confirmed -> R.string.primary_requests_confirmed
    PrimaryRequestGroup.Attention -> R.string.primary_requests_attention
    PrimaryRequestGroup.Cancelled -> R.string.primary_requests_cancelled
}

private fun PrimaryRequestGroup.tone(): ShopStatusTone = when (this) {
    PrimaryRequestGroup.Waiting -> ShopStatusTone.Warning
    PrimaryRequestGroup.Processing -> ShopStatusTone.Accent
    PrimaryRequestGroup.Confirmed -> ShopStatusTone.Success
    PrimaryRequestGroup.Attention -> ShopStatusTone.Danger
    PrimaryRequestGroup.Cancelled -> ShopStatusTone.Neutral
}
