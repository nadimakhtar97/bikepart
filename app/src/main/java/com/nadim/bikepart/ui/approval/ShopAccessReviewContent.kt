package com.nadim.bikepart.ui.approval

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.R
import com.nadim.bikepart.sync.ShopAccessApprovalGrant
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.ui.components.*
import com.nadim.bikepart.ui.theme.ShopSpacing

@Composable
private fun shopAccessPermissionName(permission: ShopPermission): String = stringResource(when (permission) {
    ShopPermission.Checkout -> R.string.shop_access_checkout
    ShopPermission.EditProducts -> R.string.shop_grant_edit_products
    ShopPermission.ReceiveStock -> R.string.shop_grant_receive_stock
    ShopPermission.CorrectStock -> R.string.shop_grant_correct_stock
    ShopPermission.ReadSales -> R.string.shop_access_read_sales
})

private val shopAccessPermissions = listOf(ShopPermission.Checkout, ShopPermission.EditProducts,
    ShopPermission.ReceiveStock, ShopPermission.CorrectStock, ShopPermission.ReadSales)

@Composable
private fun ShopAccessRoleChoice(role: ShopRole, selected: Boolean, enabled: Boolean,
    modifier: Modifier = Modifier, onSelect: (ShopRole) -> Unit) {
    val colors = MaterialTheme.colorScheme
    OutlinedCard(modifier.selectable(selected, enabled = enabled, role = Role.RadioButton) { onSelect(role) },
        colors = CardDefaults.outlinedCardColors(containerColor = if (selected) colors.primaryContainer else colors.surface)) {
        Row(Modifier.fillMaxWidth().padding(ShopSpacing.small),
            horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected, onClick = null, enabled = enabled)
            Column(Modifier.weight(1f)) {
                Text(stringResource(if (role == ShopRole.Owner) R.string.approval_role_owner else R.string.approval_role_staff),
                    style = MaterialTheme.typography.titleMedium)
                Text(stringResource(if (role == ShopRole.Owner) R.string.shop_access_checkout_included else R.string.shop_access_explicit_access),
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** The draft is not a grant. Nothing is implicitly selected, and inherited
 * Owner Checkout is never persisted as an explicit Staff permission. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShopAccessReviewContent(
    item: ApprovalUiItem,
    currentGrant: ShopAccessApprovalGrant?,
    canReview: Boolean,
    busy: Boolean,
    error: String?,
    onDecision: (Boolean, String, ShopAccessApprovalGrant?) -> Unit,
    onRefresh: () -> Unit,
) {
    val mayChoose = canReview && item.status == ApprovalUiStatus.Pending
    var role by remember(item.id, item.revision) { mutableStateOf<ShopRole?>(null) }
    var permissions by remember(item.id, item.revision) { mutableStateOf(emptySet<ShopPermission>()) }
    var confirmGrant by remember(item.id, item.revision) { mutableStateOf<ShopAccessApprovalGrant?>(null) }
    var rejectDialog by remember(item.id, item.revision) { mutableStateOf(false) }
    var reason by remember(item.id, item.revision) { mutableStateOf("") }
    val draft = role?.let { ShopAccessApprovalGrant(it, permissions) }
    fun selectRole(selected: ShopRole) {
        if (role != selected) {
            role = selected
            // Entering or leaving Owner never turns inherited Checkout into
            // an explicit grant; other explicit choices remain visible.
            permissions = permissions - ShopPermission.Checkout
        }
    }
    Scaffold(topBar = {
        ShopRouteAppBar(stringResource(if (canReview) R.string.approval_review_request else R.string.approval_my_request),
            showBack = true, enabled = !busy, actions = {
                TextButton(enabled = !busy, onClick = onRefresh) { Text(stringResource(R.string.approval_refresh)) }
            })
    }) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            Row(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.medium), verticalAlignment = Alignment.Top) {
                ApprovalTypeIcon(R.drawable.ic_person)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                    Text(item.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    ApprovalStatusChip(item.status)
                }
            }
            OutlinedCard(Modifier.fillMaxWidth(), colors = CardDefaults.outlinedCardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                Column(Modifier.padding(ShopSpacing.content), verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                    Text(stringResource(R.string.approval_requester), style = MaterialTheme.typography.labelLarge)
                    Text(item.requester, style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.approval_reason), style = MaterialTheme.typography.labelLarge)
                    Text(item.reason.ifBlank { stringResource(R.string.approval_no_reason) })
                }
            }
            if (mayChoose) {
                Text(stringResource(R.string.shop_access_assign_role), style = MaterialTheme.typography.titleMedium)
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val stack = maxWidth < 320.dp || LocalDensity.current.fontScale >= 1.5f
                    if (stack) Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                        ShopAccessRoleChoice(ShopRole.Owner, role == ShopRole.Owner, !busy, Modifier.fillMaxWidth(), ::selectRole)
                        ShopAccessRoleChoice(ShopRole.Staff, role == ShopRole.Staff, !busy, Modifier.fillMaxWidth(), ::selectRole)
                    } else Row(horizontalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                        ShopAccessRoleChoice(ShopRole.Owner, role == ShopRole.Owner, !busy, Modifier.weight(1f), ::selectRole)
                        ShopAccessRoleChoice(ShopRole.Staff, role == ShopRole.Staff, !busy, Modifier.weight(1f), ::selectRole)
                    }
                }
                Text(stringResource(R.string.shop_access_choose_permissions), style = MaterialTheme.typography.titleMedium)
                Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.padding(horizontal = ShopSpacing.content)) {
                        shopAccessPermissions.forEachIndexed { index, permission ->
                            if (index > 0) HorizontalDivider()
                            val inherited = role == ShopRole.Owner && permission == ShopPermission.Checkout
                            val title = shopAccessPermissionName(permission)
                            Row(Modifier.fillMaxWidth().heightIn(min = ShopSpacing.touchTarget),
                                horizontalArrangement = Arrangement.spacedBy(ShopSpacing.medium),
                                verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f).padding(vertical = ShopSpacing.small)) {
                                    Text(title, style = MaterialTheme.typography.titleMedium)
                                    if (inherited) Text(stringResource(R.string.shop_access_inherited_checkout),
                                        style = MaterialTheme.typography.bodySmall)
                                }
                                Switch(checked = inherited || permission in permissions,
                                    enabled = role != null && !inherited && !busy,
                                    modifier = Modifier.semantics { contentDescription = title },
                                    onCheckedChange = { enabled ->
                                        if (role != null && !inherited && !busy)
                                            permissions = if (enabled) permissions + permission else permissions - permission
                                    })
                            }
                        }
                    }
                }
                Text(stringResource(R.string.shop_access_only_explanation), style = MaterialTheme.typography.bodySmall)
                draft?.let { Text(grantSummary(it), style = MaterialTheme.typography.titleSmall) }
                ShopPrimaryButton(stringResource(R.string.shop_access_approve), enabled = draft != null && !busy) {
                    confirmGrant = draft
                }
                ShopSecondaryButton(onClick = { rejectDialog = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.approval_reject))
                }
            } else if (currentGrant != null) {
                Text(grantSummary(currentGrant), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.shop_access_only_explanation))
            }
            if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
    confirmGrant?.takeIf { mayChoose && !busy }?.let { grant ->
        AlertDialog(onDismissRequest = { confirmGrant = null },
            title = { Text(stringResource(R.string.shop_access_confirm_approval)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.medium)) {
                    Text(grantSummary(grant))
                    Text(stringResource(R.string.shop_access_only_explanation))
                }
            },
            confirmButton = { TextButton(onClick = { confirmGrant = null; onDecision(true, "", grant) }) {
                Text(stringResource(R.string.shop_access_confirm_approval))
            } }, dismissButton = { TextButton(onClick = { confirmGrant = null }) {
                Text(stringResource(R.string.cancel))
            } })
    }
    if (rejectDialog && mayChoose && !busy) AlertDialog(onDismissRequest = { rejectDialog = false },
        title = { Text(stringResource(R.string.shop_access_reject_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                Text(stringResource(R.string.shop_access_reject_explanation))
                ShopTextField(reason, { next ->
                    if (next.length <= 500 && next.none { it.code in 0..31 || it.code in 127..159 ||
                            it.code in 0x202a..0x202e || it.code in 0x2066..0x2069 }) reason = next
                }, label = stringResource(R.string.approval_reason_optional), singleLine = false,
                    supporting = stringResource(R.string.shop_access_reason_count, reason.length))
            }
        }, confirmButton = { TextButton(onClick = { rejectDialog = false; onDecision(false, reason, null) }) {
            Text(stringResource(R.string.approval_reject_request))
        } }, dismissButton = { TextButton(onClick = { rejectDialog = false }) { Text(stringResource(R.string.cancel)) } })
}

@Composable
private fun grantSummary(grant: ShopAccessApprovalGrant): String {
    val role = stringResource(if (grant.role == ShopRole.Owner) R.string.approval_role_owner else R.string.approval_role_staff)
    val effective = if (grant.role == ShopRole.Owner) grant.permissions + ShopPermission.Checkout else grant.permissions
    val names = mutableListOf<String>()
    for (permission in shopAccessPermissions) if (permission in effective) names += shopAccessPermissionName(permission)
    return role + " · " + names.joinToString(" + ").ifBlank { stringResource(R.string.shop_access_no_permissions) }
}
