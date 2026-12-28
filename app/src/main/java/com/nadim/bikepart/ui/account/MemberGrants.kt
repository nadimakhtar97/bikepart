package com.nadim.bikepart.ui.account

import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.nadim.bikepart.ui.components.ShopIndeterminateProgressIndicator
import com.nadim.bikepart.ui.components.ShopStatusChip
import com.nadim.bikepart.ui.components.ShopStatusTone
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.nadim.bikepart.R
import com.nadim.bikepart.ShopViewModel
import com.nadim.bikepart.sync.ShopMember
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.awaitResult
import com.nadim.bikepart.ui.components.ErrorSnackbar
import com.nadim.bikepart.ui.components.ShopListGroup
import com.nadim.bikepart.ui.components.ShopListPosition
import com.nadim.bikepart.ui.components.ShopListRow
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.components.ShopSection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun MemberGrants(uid: String, accountBusy: Boolean, model: ShopViewModel) {
    val sharedShop = model.sharedShop
    val scope = rememberCoroutineScope()
    var members by remember(uid) { mutableStateOf<List<ShopMember>?>(null) }
    var selected by remember(uid) { mutableStateOf<ShopMember?>(null) }
    var working by remember(uid) { mutableStateOf(false) }
    var failed by remember(uid) { mutableStateOf(false) }
    var saved by remember(uid) { mutableStateOf(false) }
    val enabled = !working && !accountBusy

    fun submit(action: suspend () -> Unit) {
        working = true
        failed = false
        saved = false
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            } finally {
                working = false
            }
        }
    }

    ShopSection(stringResource(R.string.shop_members)) {
        Text(stringResource(R.string.account_members_help), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        ShopSecondaryButton(enabled = enabled, modifier = Modifier.fillMaxWidth(), onClick = {
            submit {
                val result = sharedShop.memberships().awaitResult()
                members = result.documents.mapNotNull(sharedShop::member)
                    .filter { it.uid != uid && it.role != ShopRole.Admin }
                    .sortedByDescending { it.role == ShopRole.PendingApproval }
                selected = null
            }
        }) {
            Text(stringResource(if (members == null) R.string.shop_members_load else R.string.account_members_reload))
        }
        if (working) {
            ShopIndeterminateProgressIndicator(Modifier.fillMaxWidth())
            Text(stringResource(R.string.shop_members_working), style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        if (failed) {
            Text(stringResource(R.string.shop_members_failed), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            ErrorSnackbar(stringResource(R.string.shop_members_failed))
        }
        if (saved) {
            ShopStatusChip(stringResource(R.string.shop_members_saved), ShopStatusTone.Success,
                Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        val available = members
        if (available != null && available.isEmpty()) Text(stringResource(R.string.shop_members_empty))
        if (!available.isNullOrEmpty()) ShopListGroup {
            available.forEachIndexed { index, member ->
                ShopListRow(
                    title = member.displayName?.takeIf { it.isNotBlank() } ?: member.uid,
                    position = ShopListPosition(index, available.size),
                    supporting = when {
                        member.role == ShopRole.PendingApproval && !member.phone.isNullOrBlank() -> member.phone!!
                        member.role == ShopRole.PendingApproval -> stringResource(R.string.shop_membership_pending_approval)
                        member.role == ShopRole.Owner -> stringResource(R.string.shop_membership_owner)
                        else -> stringResource(R.string.shop_membership_staff)
                    },
                    status = {
                        val (label, tone) = when {
                            member.role == ShopRole.PendingApproval -> R.string.account_members_pending to ShopStatusTone.Warning
                            !member.active -> R.string.account_members_inactive to ShopStatusTone.Neutral
                            else -> R.string.account_members_active to ShopStatusTone.Success
                        }
                        ShopStatusChip(stringResource(label), tone)
                    },
                    wrapText = true,
                    enabled = enabled,
                    onClick = { selected = member; failed = false; saved = false },
                    showChevron = true,
                )
            }
        }
        selected?.let { member ->
            androidx.compose.runtime.key(member) {
                var draft by remember { mutableStateOf(member) }
                Text(stringResource(R.string.shop_member_edit, member.displayName?.takeIf { it.isNotBlank() } ?: member.uid),
                    style = MaterialTheme.typography.titleMedium)
                if (member.role == ShopRole.PendingApproval) {
                    Text(stringResource(R.string.shop_member_choose_role), style = MaterialTheme.typography.titleSmall)
                    ShopListGroup {
                        listOf(ShopRole.Admin, ShopRole.Owner, ShopRole.Staff).forEachIndexed { index, role ->
                            RoleRow(
                                label = stringResource(role.labelRes()),
                                selected = draft.role == role,
                                enabled = enabled,
                                position = ShopListPosition(index, 3),
                            ) { draft = draft.copy(role = role) }
                        }
                    }
                }
                val rowCount = ShopPermission.entries.size + 1
                ShopListGroup {
                    GrantCheckbox(
                        stringResource(R.string.shop_member_active), draft.active, enabled, ShopListPosition(0, rowCount),
                    ) { draft = draft.copy(active = it) }
                    ShopPermission.entries.forEachIndexed { index, permission ->
                        val inherited = draft.role == ShopRole.Owner && permission == ShopPermission.Checkout
                        GrantCheckbox(
                            stringResource(permission.label()), inherited || permission in draft.permissions,
                            enabled && !inherited, ShopListPosition(index + 1, rowCount),
                        ) {
                            draft = draft.copy(permissions = if (it) draft.permissions + permission else draft.permissions - permission)
                        }
                    }
                }
                ShopPrimaryButton(stringResource(R.string.shop_member_save), enabled = enabled && draft != member && draft.role != ShopRole.PendingApproval) {
                    val updated = if (member.role == ShopRole.PendingApproval) draft.copy(active = true) else draft
                    submit {
                        model.updateMembership(uid, member, updated)
                        members = members?.map { if (it.uid == updated.uid) updated else it }
                        selected = null
                        saved = true
                    }
                }
            }
        }
    }
}

@Composable
private fun GrantCheckbox(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    position: ShopListPosition,
    change: (Boolean) -> Unit,
) {
    ShopListRow(
        title = label,
        modifier = Modifier.toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = change),
        enabled = enabled,
        leading = { Checkbox(checked, onCheckedChange = null, enabled = enabled) },
        position = position,
    )
}

@Composable
private fun RoleRow(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    position: ShopListPosition,
    click: () -> Unit,
) {
    ShopListRow(
        title = label,
        modifier = Modifier.toggleable(selected, enabled = enabled, role = Role.RadioButton, onValueChange = { if (it) click() }),
        enabled = enabled,
        leading = { RadioButton(selected, onClick = null, enabled = enabled) },
        position = position,
    )
}

private fun ShopRole.labelRes(): Int = when (this) {
    ShopRole.Admin -> R.string.shop_membership_admin
    ShopRole.Owner -> R.string.shop_membership_owner
    ShopRole.Staff -> R.string.shop_membership_staff
    ShopRole.PendingApproval -> R.string.shop_membership_pending_approval
}

private fun ShopPermission.label(): Int = when (this) {
    ShopPermission.EditProducts -> R.string.shop_grant_edit_products
    ShopPermission.ReceiveStock -> R.string.shop_grant_receive_stock
    ShopPermission.CorrectStock -> R.string.shop_grant_correct_stock
    ShopPermission.Checkout -> R.string.shop_grant_checkout
    ShopPermission.ReadSales -> R.string.shop_grant_read_sales
}
