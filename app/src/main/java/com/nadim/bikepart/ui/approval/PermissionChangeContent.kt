package com.nadim.bikepart.ui.approval

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.R
import com.nadim.bikepart.sync.*
import com.nadim.bikepart.ui.components.*
import com.nadim.bikepart.ui.theme.ShopSpacing

@Composable
private fun permissionChangeLabel(permission: ShopPermission): String = stringResource(when (permission) {
    ShopPermission.Checkout -> R.string.shop_access_checkout
    ShopPermission.EditProducts -> R.string.shop_grant_edit_products
    ShopPermission.ReceiveStock -> R.string.shop_grant_receive_stock
    ShopPermission.CorrectStock -> R.string.shop_grant_correct_stock
    ShopPermission.ReadSales -> R.string.shop_access_read_sales
})
private val requestablePermissions get() = PermissionRegistry.permissions.filter { it.requestable && "admin" in it.grantedBy }
    .map { definition -> ShopPermission.entries.single { it.wireName == definition.id } }

@Composable
private fun PermissionListCard(title: String, items: Set<ShopPermission>, inherited: Set<ShopPermission> = emptySet()) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(ShopSpacing.content), verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (items.isEmpty()) Text(stringResource(R.string.permission_change_no_explicit), style = MaterialTheme.typography.bodyMedium)
            requestablePermissions.filter { it in inherited && it !in items }.forEach { Text(stringResource(R.string.permission_change_inherited_label,permissionChangeLabel(it)),style = MaterialTheme.typography.bodyMedium) }
            requestablePermissions.filter { it in items }.forEach { Text(permissionChangeLabel(it), style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

/** All known requestable permissions appear; inherited and currently granted
 * permissions are locked. A retained attempt is read-only until acknowledged. */
@Composable
internal fun PermissionChangeRequestContent(member: ShopMembership, retained: PermissionChangeIntent?, ready: Boolean,
    busy: Boolean, error: String?, onSubmit: (Set<ShopPermission>,String) -> Unit, onCancel: () -> Unit) {
    var selected by remember(member,retained) { mutableStateOf(retained?.permissionIds.orEmpty()) }
    var reason by remember(member,retained) { mutableStateOf(retained?.reason.orEmpty()) }
    val canSend = ready && !busy && selected.isNotEmpty() && runCatching { normalizePermissionChangeReason(reason) }.isSuccess
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val stack = maxWidth < 360.dp || fontScale >= 1.5f
        val actions: @Composable () -> Unit = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                ShopPrimaryButton(stringResource(if (retained == null) R.string.approval_send_request else R.string.approval_retry_request), enabled = canSend) { onSubmit(selected,reason) }
                ShopSecondaryButton(onClick = onCancel, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.cancel)) }
            }
        }
        Scaffold(topBar = { ShopRouteAppBar(stringResource(R.string.permission_change_title), true, enabled = !busy) },
            bottomBar = { if (!stack) Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(ShopSpacing.content)) { actions() }
            } }) { padding ->
            ShopRouteColumn(contentPadding = padding) {
                ApprovalTypeIcon(R.drawable.ic_person)
                Text(stringResource(R.string.permission_change_title), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.permission_change_request_body), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.permission_change_role, stringResource(if(member.role == ShopRole.Owner) R.string.approval_role_owner else R.string.approval_role_staff)), style = MaterialTheme.typography.labelLarge)
                Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(ShopSpacing.content), verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                        requestablePermissions.forEach { permission ->
                            val effective = member.allows(permission)
                            val editable = ready && !busy && retained == null && !effective
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(permissionChangeLabel(permission), style = MaterialTheme.typography.bodyLarge)
                                    Text(stringResource(if (effective && permission in member.permissions) R.string.permission_change_granted else if (effective) R.string.permission_change_inherited else R.string.permission_change_available), style = MaterialTheme.typography.bodySmall)
                                }
                                Checkbox(checked = effective || permission in selected, onCheckedChange = { checked ->
                                    if (editable) selected = if (checked) selected + permission else selected - permission
                                }, enabled = editable, modifier = Modifier.testTag("permission-change-${permission.wireName}"))
                            }
                        }
                    }
                }
                OutlinedTextField(reason,{ if (it.length <= 500) reason = it },Modifier.fillMaxWidth(),enabled = ready && !busy && retained == null,label = { Text(stringResource(R.string.approval_reason_optional)) })
                if (retained != null) Text(stringResource(R.string.permission_change_exact_retry))
                Text(stringResource(R.string.permission_change_admin_required), style = MaterialTheme.typography.bodyMedium)
                error?.let { Text(it,color = MaterialTheme.colorScheme.error) }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (stack) actions()
            }
        }
    }
}

@Composable
internal fun PermissionChangeReviewContent(item: ApprovalUiItem, role: ShopRole, prior: Set<ShopPermission>,
    delta: Set<ShopPermission>, canReview: Boolean, own: Boolean, busy: Boolean, error: String?,
    onDecision: (Boolean,String) -> Unit, onCancel: () -> Unit, onRefresh: () -> Unit, onRefreshAccess: () -> Unit) {
    val pending = item.status == ApprovalUiStatus.Pending
    val approved = item.status == ApprovalUiStatus.Approved
    var confirmation by remember(item.requestId,item.revision) { mutableStateOf<Boolean?>(null) }
    var cancel by remember(item.requestId,item.revision) { mutableStateOf(false) }
    var reason by remember(item.requestId,item.revision) { mutableStateOf("") }
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val stack = maxWidth < 360.dp || fontScale >= 1.5f
        val actions: @Composable () -> Unit = {
            Column(Modifier.fillMaxWidth(),verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                if(pending && canReview) {
                    ShopPrimaryButton(stringResource(R.string.permission_change_approve), enabled = !busy) { confirmation = true }
                    ShopSecondaryButton(onClick = { confirmation = false },enabled = !busy,modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.approval_reject)) }
                } else if(pending && own) ShopSecondaryButton(onClick = { cancel = true },enabled = !busy,modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.approval_cancel_request)) }
                else if(approved && own) ShopPrimaryButton(stringResource(R.string.permission_change_refresh),enabled = !busy,onClick = onRefreshAccess)
            }
        }
        Scaffold(topBar = { ShopRouteAppBar(stringResource(if(canReview) R.string.approval_review_request else R.string.approval_my_request),true,enabled = !busy,
            actions = { TextButton(onClick = onRefresh,enabled = !busy) { Text(stringResource(R.string.approval_refresh)) } }) },
            bottomBar = { if(!stack && (pending && (canReview || own) || approved && own)) Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(ShopSpacing.content)) { actions() }
            } }) { padding ->
            ShopRouteColumn(contentPadding = padding) {
                ApprovalTypeIcon(if(approved) R.drawable.ic_check else R.drawable.ic_person)
                Text(stringResource(if(approved) R.string.permission_change_granted_title else R.string.permission_change_title),style = MaterialTheme.typography.headlineSmall,fontWeight = FontWeight.Bold)
                ApprovalStatusChip(item.status)
                Text(item.requester,style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.permission_change_role,stringResource(if(role == ShopRole.Owner) R.string.approval_role_owner else R.string.approval_role_staff)))
                if(item.reason.isNotBlank()) Text(item.reason)
                val inherited = requestablePermissions.filter { PermissionRegistry.allowsMembership(role,emptySet(),it) }.toSet()
                PermissionListCard(stringResource(R.string.permission_change_current),prior,inherited)
                PermissionListCard(stringResource(R.string.permission_change_requested),delta)
                PermissionListCard(stringResource(R.string.permission_change_result),prior + delta,inherited)
                Text(stringResource(R.string.permission_change_no_role_change),style = MaterialTheme.typography.bodyMedium)
                if(approved && own) Text(stringResource(R.string.permission_change_verify_body))
                if(canReview && pending) OutlinedTextField(reason,{ if(it.length <= 500) reason = it },Modifier.fillMaxWidth(),enabled = !busy,label = { Text(stringResource(R.string.approval_reason_optional)) })
                error?.let { Text(it,color = MaterialTheme.colorScheme.error) }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (stack) actions()
            }
        }
    }
    confirmation?.let { decision -> AlertDialog(onDismissRequest = { confirmation = null },title = { Text(stringResource(if(decision) R.string.permission_change_approve_confirm else R.string.approval_reject)) },
        text = { Text(stringResource(R.string.permission_change_no_role_change)) },confirmButton = { TextButton(onClick = { confirmation = null; onDecision(decision,reason) },enabled = !busy && runCatching { normalizePermissionChangeReason(reason) }.isSuccess) { Text(stringResource(if(decision) R.string.permission_change_approve_confirm else R.string.approval_reject)) } },dismissButton = { TextButton(onClick = { confirmation = null }) { Text(stringResource(R.string.cancel)) } }) }
    if(cancel) AlertDialog(onDismissRequest = { cancel = false },title = { Text(stringResource(R.string.approval_cancel_request)) },confirmButton = { TextButton(onClick = { cancel = false; onCancel() },enabled = !busy) { Text(stringResource(R.string.approval_cancel_request)) } },dismissButton = { TextButton(onClick = { cancel = false }) { Text(stringResource(R.string.cancel)) } })
}
