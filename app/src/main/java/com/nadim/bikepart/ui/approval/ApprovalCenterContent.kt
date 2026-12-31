package com.nadim.bikepart.ui.approval

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.R
import com.nadim.bikepart.ui.components.*
import com.nadim.bikepart.ui.theme.ShopSpacing
import com.nadim.bikepart.ui.theme.shopIconVector
import com.nadim.bikepart.ui.theme.shopSuccessColors
import com.nadim.bikepart.ui.theme.shopWaitingColors

internal enum class ApprovalTab { Review, Mine }
internal enum class ApprovalFilter { Pending, History }
internal enum class ApprovalUiStatus {
    Pending, Approved, ApprovedBlocked, ApprovedExecutionPending, Rejected, Cancelled, Expired, Invalidated
}

// A display model, not authority. Only the verified route/controller may
// project current account-scoped server records and enable actions.
internal data class ApprovalUiItem(
    val id: String,
    val revision: Long,
    val title: String,
    val requester: String,
    val device: String,
    val reason: String,
    val date: String,
    val status: ApprovalUiStatus,
    val description: String? = null,
    val icon: Int = R.drawable.ic_phone,
)

@Composable
internal fun ApprovalUiStatus.label(): String = stringResource(when (this) {
    ApprovalUiStatus.Pending -> R.string.approval_pending
    ApprovalUiStatus.Approved -> R.string.approval_approved
    ApprovalUiStatus.ApprovedBlocked -> R.string.approval_blocked
    ApprovalUiStatus.ApprovedExecutionPending -> R.string.approval_execution_pending
    ApprovalUiStatus.Rejected -> R.string.approval_rejected
    ApprovalUiStatus.Cancelled -> R.string.approval_cancelled
    ApprovalUiStatus.Expired -> R.string.approval_expired
    ApprovalUiStatus.Invalidated -> R.string.approval_invalidated
})

@Composable
private fun ApprovalUiStatus.colors(): Pair<Color, Color> = with(MaterialTheme.colorScheme) {
    when (this@colors) {
        ApprovalUiStatus.Pending, ApprovalUiStatus.ApprovedExecutionPending -> shopWaitingColors().let { it.container to it.content }
        ApprovalUiStatus.Approved -> shopSuccessColors().let { it.container to it.content }
        ApprovalUiStatus.Rejected, ApprovalUiStatus.ApprovedBlocked -> errorContainer to onErrorContainer
        else -> secondaryContainer to onSecondaryContainer
    }
}

@Composable
internal fun ApprovalStatusChip(status: ApprovalUiStatus) {
    val (background, foreground) = status.colors()
    Surface(color = background, contentColor = foreground, shape = MaterialTheme.shapes.extraLarge) {
        Text(status.label(), Modifier.padding(horizontal = ShopSpacing.medium, vertical = ShopSpacing.tiny),
            style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun ApprovalTypeIcon(@DrawableRes icon: Int, modifier: Modifier = Modifier) {
    Surface(modifier = modifier.size(48.dp), shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
        Box(contentAlignment = Alignment.Center) {
            Icon(shopIconVector(icon), contentDescription = null, modifier = Modifier.size(28.dp))
        }
    }
}

@Composable
private fun ApprovalCard(item: ApprovalUiItem, onOpen: () -> Unit) {
    OutlinedCard(onClick = onOpen, modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(Modifier.padding(ShopSpacing.medium), horizontalArrangement = Arrangement.spacedBy(ShopSpacing.medium),
            verticalAlignment = Alignment.Top) {
            ApprovalTypeIcon(item.icon)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                Text(item.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                ApprovalStatusChip(item.status)
                val context = listOf(item.requester, item.device).filter(String::isNotBlank).joinToString(" · ")
                if (context.isNotEmpty()) Text(context, style = MaterialTheme.typography.bodyMedium)
                val description = item.description ?: item.reason
                if (description.isNotBlank()) Text(description, style = MaterialTheme.typography.bodyMedium)
                if (item.date.isNotBlank()) Row(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(shopIconVector(R.drawable.ic_pending), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(item.date, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Icon(shopIconVector(R.drawable.ic_chevron_right), null, Modifier.size(24.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The selected tab/filter and pages belong to the route's authenticated state
 * owner. A loading/error view never falls back to previous-account requests. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ApprovalCenterContent(
    tab: ApprovalTab,
    filter: ApprovalFilter,
    items: List<ApprovalUiItem>,
    showReviewTab: Boolean,
    loading: Boolean,
    error: String?,
    hasMore: Boolean,
    onTab: (ApprovalTab) -> Unit,
    onFilter: (ApprovalFilter) -> Unit,
    onOpen: (String) -> Unit,
    onRefresh: () -> Unit,
    onMore: () -> Unit,
) {
    Scaffold(topBar = {
        ShopRouteAppBar(stringResource(R.string.approval_notifications), showBack = true, actions = {
            TextButton(onClick = onRefresh, enabled = !loading) { Text(stringResource(R.string.approval_refresh)) }
        })
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding),
            horizontalAlignment = Alignment.CenterHorizontally) {
            if (showReviewTab) {
                PrimaryTabRow(selectedTabIndex = if (tab == ApprovalTab.Review) 0 else 1,
                    modifier = Modifier.fillMaxWidth().widthIn(max = ShopSpacing.formWidth)) {
                    Tab(selected = tab == ApprovalTab.Review, onClick = { onTab(ApprovalTab.Review) },
                        text = { Text(stringResource(R.string.approval_to_review)) })
                    Tab(selected = tab == ApprovalTab.Mine, onClick = { onTab(ApprovalTab.Mine) },
                        text = { Text(stringResource(R.string.approval_my_requests)) })
                }
            } else Text(stringResource(R.string.approval_my_requests), Modifier.padding(ShopSpacing.content),
                style = MaterialTheme.typography.titleLarge)
            FlowRow(Modifier.fillMaxWidth().widthIn(max = ShopSpacing.formWidth).padding(horizontal = ShopSpacing.content, vertical = ShopSpacing.small),
                horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                ShopChoiceChip(stringResource(R.string.approval_pending), filter == ApprovalFilter.Pending,
                    { onFilter(ApprovalFilter.Pending) }, leading = { Icon(shopIconVector(R.drawable.ic_pending), null, Modifier.size(18.dp)) })
                ShopChoiceChip(stringResource(R.string.approval_history), filter == ApprovalFilter.History,
                    { onFilter(ApprovalFilter.History) }, leading = { Icon(shopIconVector(R.drawable.ic_calendar_month), null, Modifier.size(18.dp)) })
            }
            LazyColumn(Modifier.fillMaxWidth().widthIn(max = ShopSpacing.formWidth).weight(1f),
                contentPadding = PaddingValues(ShopSpacing.content),
                verticalArrangement = Arrangement.spacedBy(ShopSpacing.medium)) {
                if (error != null) {
                    item { Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                } else if (loading && items.isEmpty()) {
                    item { LinearProgressIndicator(Modifier.fillMaxWidth()); Text(stringResource(R.string.approval_loading)) }
                } else {
                    items(items, key = { it.id }) { item -> ApprovalCard(item) { onOpen(item.id) } }
                    if (items.isEmpty() && !hasMore) item {
                        Text(stringResource(if (filter == ApprovalFilter.Pending) R.string.approval_empty_pending else R.string.approval_empty_history),
                            style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (hasMore) item {
                        ShopSecondaryButton(onClick = onMore, modifier = Modifier.fillMaxWidth(), enabled = !loading) {
                            Text(stringResource(R.string.approval_load_more))
                        }
                    }
                }
            }
        }
    }
}
