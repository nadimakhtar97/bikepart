package com.nadim.bikepart.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.nadim.bikepart.R
import com.nadim.bikepart.sync.SharedShop
import com.nadim.bikepart.sync.ShopMember
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.awaitResult
import com.nadim.bikepart.ui.theme.ShopSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun MemberGrants(uid: String, accountBusy: Boolean, sharedShop: SharedShop) {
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
        ShopSecondaryButton(enabled = enabled, onClick = {
            submit {
                val result = sharedShop.memberships().awaitResult()
                members = result.documents.mapNotNull(sharedShop::member)
                    .filter { it.uid != uid && it.role != ShopRole.Admin }
                selected = null
            }
        }) {
            Text(stringResource(R.string.shop_members_load))
        }
        if (working) Text(stringResource(R.string.shop_members_working))
        if (failed) ErrorSnackbar(stringResource(R.string.shop_members_failed))
        if (saved) Text(stringResource(R.string.shop_members_saved))
        val available = members
        if (available != null && available.isEmpty()) Text(stringResource(R.string.shop_members_empty))
        if (!available.isNullOrEmpty()) ShopListGroup {
            available.forEach { member ->
                ShopListRow(
                    title = member.uid,
                    supporting = stringResource(
                        if (!member.active) R.string.shop_member_inactive
                        else if (member.role == ShopRole.Owner) R.string.shop_membership_owner
                        else R.string.shop_membership_staff,
                    ),
                    enabled = enabled,
                    onClick = { selected = member; failed = false; saved = false },
                    showChevron = true,
                )
            }
        }
        selected?.let { member ->
            androidx.compose.runtime.key(member) {
                var draft by remember { mutableStateOf(member) }
                Text(stringResource(R.string.shop_member_edit, member.uid))
                GrantCheckbox(stringResource(R.string.shop_member_active), draft.active, enabled) {
                    draft = draft.copy(active = it)
                }
                ShopPermission.entries.forEach { permission ->
                    val inherited = member.role == ShopRole.Owner && permission == ShopPermission.Checkout
                    GrantCheckbox(stringResource(permission.label()), inherited || permission in draft.permissions, enabled && !inherited) {
                        draft = draft.copy(permissions = if (it) draft.permissions + permission else draft.permissions - permission)
                    }
                }
                ShopPrimaryButton(stringResource(R.string.shop_member_save), enabled = enabled && draft != member) {
                    val updated = draft
                    submit {
                        sharedShop.updateMembership(uid, member, updated)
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
private fun GrantCheckbox(label: String, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = ShopSpacing.touchTarget)
            .toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked, onCheckedChange = null, enabled = enabled)
        Text(label, Modifier.padding(start = ShopSpacing.small))
    }
}

private fun ShopPermission.label(): Int = when (this) {
    ShopPermission.EditProducts -> R.string.shop_grant_edit_products
    ShopPermission.ReceiveStock -> R.string.shop_grant_receive_stock
    ShopPermission.CorrectStock -> R.string.shop_grant_correct_stock
    ShopPermission.Checkout -> R.string.shop_grant_checkout
    ShopPermission.ReadSales -> R.string.shop_grant_read_sales
}
