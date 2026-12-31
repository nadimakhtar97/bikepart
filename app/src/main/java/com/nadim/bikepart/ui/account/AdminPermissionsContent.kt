package com.nadim.bikepart.ui.account

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nadim.bikepart.R
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.ui.components.*
import com.nadim.bikepart.ui.theme.ShopSpacing
import com.nadim.bikepart.ui.theme.shopSuccessColors

private fun ShopRole.iamLabel(): Int = when (this) {
    ShopRole.Admin -> R.string.shop_membership_admin
    ShopRole.Owner -> R.string.shop_membership_owner
    ShopRole.Staff -> R.string.shop_membership_staff
    ShopRole.PendingApproval -> R.string.shop_membership_pending_approval
}

private fun ShopPermission.iamLabel(): Int = when (this) {
    ShopPermission.EditProducts -> R.string.shop_grant_edit_products
    ShopPermission.ReceiveStock -> R.string.shop_grant_receive_stock
    ShopPermission.CorrectStock -> R.string.shop_grant_correct_stock
    ShopPermission.Checkout -> R.string.shop_grant_checkout
    ShopPermission.ReadSales -> R.string.shop_grant_read_sales
}

private fun ShopPermission.iamDescription(): Int = when (this) {
    ShopPermission.EditProducts -> R.string.iam_edit_products_help
    ShopPermission.ReceiveStock -> R.string.iam_receive_stock_help
    ShopPermission.CorrectStock -> R.string.iam_correct_stock_help
    ShopPermission.Checkout -> R.string.iam_checkout_help
    ShopPermission.ReadSales -> R.string.iam_read_sales_help
}

@Composable
private fun AdminPermissionSubject.name(actorUid: String?): String =
    if (member.uid == actorUid) stringResource(R.string.iam_you)
    else member.displayName?.takeIf(String::isNotBlank) ?: stringResource(R.string.iam_unnamed_member)

@Composable
private fun AdminHeading(label: String) {
    Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
        modifier = Modifier.semantics { heading() })
}

@Composable
private fun AdminAvatar(name: String) {
    val initials = name.split(' ').filter(String::isNotBlank).take(2).joinToString("") { it.take(1).uppercase() }
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(44.dp)) {
        Box(contentAlignment = Alignment.Center) {
            Text(initials, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
        }
    }
}

/** Keep the full role-specific title at normal size, but avoid a clipped
 * one-line app-bar title at a narrow width or increased system text scale. */
@Composable
private fun AdminPermissionsAppBar(title: Int, compactTitle: Int, enabled: Boolean = true) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < 360.dp || LocalDensity.current.fontScale >= 1.5f
        ShopRouteAppBar(stringResource(if (compact) compactTitle else title), showBack = true, enabled = enabled)
    }
}

@Composable
private fun AdminPermissionStatusChip(label: String, success: Boolean = false) {
    if (success) {
        val colors = shopSuccessColors()
        Surface(shape = MaterialTheme.shapes.extraSmall, color = colors.container, contentColor = colors.content) {
            Text(label, style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(horizontal = ShopSpacing.small, vertical = ShopSpacing.tiny))
        }
    } else ShopStatusChip(label)
}

@Composable
private fun AdminGate(onRefresh: () -> Unit) {
    Text(stringResource(R.string.iam_access_unavailable), style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    ShopSecondaryButton(onClick = onRefresh, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.iam_refresh))
    }
}

/** Presentation-only list. The future verified route owns fetching, scope and
 * navigation; this does not provide a grant writer or direct Firebase access. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AdminPermissionsListContent(
    access: ShopAccess,
    members: List<AdminPermissionSubject>?,
    approvalHubAvailable: Boolean,
    verifiedPendingCount: Int?,
    busy: Boolean,
    failed: Boolean,
    onRefresh: () -> Unit,
    onOpen: (AdminPermissionSubject) -> Unit,
    onApprovalHub: () -> Unit,
    revisionlessTransitionVerified: Boolean = false,
    unconfirmed: Boolean = false,
    onRetryUnconfirmed: () -> Unit = {},
) {
    val allowed = access.isVerifiedAdmin()
    Scaffold(topBar = { AdminPermissionsAppBar(R.string.iam_users_permissions, R.string.iam_users_compact) }) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            if (!allowed) {
                AdminGate(onRefresh)
            } else {
                Text(stringResource(R.string.iam_manage_access), style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
                Text(stringResource(R.string.iam_manage_help), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (approvalHubAvailable) Surface(onClick = onApprovalHub, enabled = !busy && !failed, shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
                    Row(Modifier.fillMaxWidth().padding(ShopSpacing.content), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ShopSpacing.medium)) {
                        Icon(com.nadim.bikepart.ui.theme.shopIconVector(R.drawable.ic_notifications), null)
                        Column(Modifier.weight(1f)) {
                            AdminHeading(stringResource(R.string.iam_approval_hub))
                            Text(verifiedPendingCount?.takeIf { it >= 0 }?.let {
                                pluralStringResource(R.plurals.iam_pending_requests, it, it)
                            } ?: stringResource(R.string.iam_open_requests), style = MaterialTheme.typography.bodyMedium)
                        }
                        Icon(com.nadim.bikepart.ui.theme.shopIconVector(R.drawable.ic_chevron_right), null)
                    }
                }
                if (unconfirmed) {
                    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer) {
                        Column(Modifier.fillMaxWidth().padding(ShopSpacing.content),
                            verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                            Text(stringResource(R.string.iam_previous_unconfirmed), style = MaterialTheme.typography.titleMedium)
                            Text(stringResource(R.string.iam_previous_retry_help))
                            ShopPrimaryButton(stringResource(R.string.iam_retry), enabled = !busy, onClick = onRetryUnconfirmed)
                        }
                    }
                }
                if (busy) {
                    ShopIndeterminateProgressIndicator(Modifier.fillMaxWidth())
                    Text(stringResource(R.string.iam_loading), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                } else if (failed) {
                    Text(stringResource(R.string.iam_revision_unavailable), color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
                AdminHeading(stringResource(R.string.iam_members))
                val editable = members.orEmpty().filter { it.member.role in setOf(ShopRole.Owner, ShopRole.Staff) && it.member.uid != access.uid }
                if (members != null && editable.isEmpty()) Text(stringResource(R.string.iam_empty_members))
                ShopListGroup {
                    editable.forEachIndexed { index, subject ->
                        val name = subject.name(access.uid)
                        val revisionVerified = AdminPermissionDraft.open(access, subject, revisionlessTransitionVerified) != null
                        val canOpen = revisionVerified && !busy && !failed && !unconfirmed
                        ShopListRow(title = name, supporting = stringResource(subject.member.role.iamLabel()),
                            leading = { AdminAvatar(name) }, wrapText = true,
                            status = { AdminPermissionStatusChip(stringResource(if (subject.member.active) R.string.iam_active else R.string.iam_inactive), subject.member.active)
                                if (!revisionVerified) ShopStatusChip(stringResource(R.string.iam_refresh_required), ShopStatusTone.Warning)
                            },
                            onClick = if (canOpen) ({ onOpen(subject) }) else null,
                            showChevron = canOpen, position = ShopListPosition(index, editable.size))
                    }
                }
                val protected = members.orEmpty().filter { it.member.role == ShopRole.Admin || it.member.uid == access.uid }
                if (protected.isNotEmpty()) {
                    AdminHeading(stringResource(R.string.iam_protected_accounts))
                    ShopListGroup {
                        protected.forEachIndexed { index, subject ->
                            val name = subject.name(access.uid)
                            ShopListRow(title = name, supporting = stringResource(subject.member.role.iamLabel()), wrapText = true,
                                leading = { AdminAvatar(name) },
                                status = { ShopStatusChip(stringResource(R.string.iam_locked)) },
                                position = ShopListPosition(index, protected.size))
                        }
                    }
                    Text(stringResource(R.string.iam_protected_help), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                ShopSecondaryButton(onClick = onRefresh, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.iam_refresh_list))
                }
            }
        }
    }
}

@Composable
private fun PermissionSwitchRow(label: String, description: String, value: Boolean, enabled: Boolean,
    position: ShopListPosition, testTag: String, onChange: (Boolean) -> Unit) {
    ShopListRow(title = label, supporting = description, wrapText = true, position = position,
        modifier = Modifier.testTag(testTag).toggleable(value, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        trailing = { Switch(checked = value, onCheckedChange = null, enabled = enabled) })
}

@Composable
private fun MemberIdentity(subject: AdminPermissionSubject) {
    val name = subject.name(null)
    ShopListRow(title = name, supporting = stringResource(subject.member.role.iamLabel()),
        leading = { AdminAvatar(name) }, wrapText = true,
        status = {
            AdminPermissionStatusChip(stringResource(if (subject.member.active) R.string.iam_active else R.string.iam_inactive), subject.member.active)
            AdminPermissionStatusChip(stringResource(R.string.iam_verified), success = true)
        })
}

/** Hoisted save state is authoritative host-supplied, not guessed from a click.
 * Unconfirmed retries preserve the exact draft; host retains operation ID.
 * Revocation requires a separate approved review screen before any submit. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AdminPermissionsEditorContent(
    access: ShopAccess,
    draft: AdminPermissionDraft,
    state: AdminPermissionSaveState,
    onChange: (AdminPermissionDraft) -> Unit,
    onSave: (AdminPermissionDraft) -> Unit,
    onReviewRevocation: (AdminPermissionDraft) -> Unit,
    onRefresh: () -> Unit,
    onDismissConflict: () -> Unit,
) {
    val allowed = access.isVerifiedAdmin() && access.uid == draft.actorUid
    val editing = draft.canEdit(access, state)
    val submit = draft.canSubmit(access, state)
    Scaffold(topBar = { AdminPermissionsAppBar(R.string.iam_user_permissions, R.string.iam_permissions,
        enabled = state !in setOf(AdminPermissionSaveState.Saving,AdminPermissionSaveState.Refreshing)) },
        bottomBar = {
            if (allowed) Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(ShopSpacing.content),
                    verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                    val status = when (state) {
                        AdminPermissionSaveState.Editing -> if (draft.dirty) R.string.iam_unsaved else R.string.iam_no_changes
                        AdminPermissionSaveState.Saving -> R.string.iam_saving
                        AdminPermissionSaveState.Saved -> R.string.iam_saved
                        AdminPermissionSaveState.Unconfirmed -> R.string.iam_unconfirmed
                        AdminPermissionSaveState.Conflict -> R.string.iam_conflict
                        AdminPermissionSaveState.RefreshRequired -> R.string.iam_confirmed_refresh
                        AdminPermissionSaveState.Refreshing -> R.string.iam_loading
                        AdminPermissionSaveState.ReadFailed -> R.string.iam_revision_unavailable
                    }
                    Text(stringResource(status), color = if (state == AdminPermissionSaveState.Unconfirmed)
                        MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    if (state in setOf(AdminPermissionSaveState.Saving,AdminPermissionSaveState.Refreshing)) ShopIndeterminateProgressIndicator(Modifier.fillMaxWidth())
                    if (state in setOf(AdminPermissionSaveState.RefreshRequired,AdminPermissionSaveState.ReadFailed)) {
                        ShopPrimaryButton(stringResource(R.string.iam_refresh), onClick = onRefresh)
                    } else ShopPrimaryButton(stringResource(if (state == AdminPermissionSaveState.Unconfirmed) R.string.iam_retry else R.string.iam_save),
                        enabled = submit) {
                        if (state == AdminPermissionSaveState.Editing && draft.requiresRevocationConfirmation) onReviewRevocation(draft)
                        else onSave(draft)
                    }
                }
            }
        }) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            if (!allowed) AdminGate(onRefresh)
            else {
                MemberIdentity(draft.subject)
                AdminHeading(stringResource(R.string.iam_shop_access))
                PermissionSwitchRow(stringResource(R.string.iam_access_enabled), stringResource(R.string.iam_access_help),
                    draft.active, editing, ShopListPosition.Single, "iam_access_enabled") { onChange(draft.withActive(it)) }
                AdminHeading(stringResource(R.string.iam_permissions))
                // Checkout first as approved; all entries are typed registry-backed capabilities.
                val permissions = ShopPermission.entries.sortedBy { if (it == ShopPermission.Checkout) 0 else 1 }
                ShopListGroup {
                    permissions.forEachIndexed { index, permission ->
                        PermissionSwitchRow(stringResource(permission.iamLabel()),
                            stringResource(if (draft.inherited(permission)) R.string.iam_inherited_owner else permission.iamDescription()),
                            draft.checked(permission), editing && !draft.inherited(permission),
                            ShopListPosition(index, permissions.size), "iam_permission_"+permission.wireName) { onChange(draft.withPermission(permission, it)) }
                    }
                }
                Text(stringResource(R.string.iam_inherited_help), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringResource(R.string.iam_checkout_authority_help), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (allowed && state == AdminPermissionSaveState.Conflict) {
        ModalBottomSheet(onDismissRequest = onDismissConflict) {
            Column(Modifier.fillMaxWidth().padding(ShopSpacing.content),
                verticalArrangement = Arrangement.spacedBy(ShopSpacing.content)) {
                ShopStatusChip(stringResource(R.string.iam_conflict), ShopStatusTone.Warning)
                Text(stringResource(R.string.iam_conflict_title), style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.iam_conflict_body))
                Text(stringResource(R.string.iam_conflict_next), style = MaterialTheme.typography.bodyMedium)
                ShopPrimaryButton(stringResource(R.string.iam_refresh), onClick = onRefresh)
                ShopSecondaryButton(onClick = onDismissConflict, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.iam_go_back))
                }
            }
        }
    }
}

/** Separate review content, no side effect until an explicit confirmation. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AdminPermissionRevocationContent(access: ShopAccess, draft: AdminPermissionDraft,
    onConfirm: (AdminPermissionDraft) -> Unit, onBack: () -> Unit) {
    val allowed = draft.canSubmit(access, AdminPermissionSaveState.Editing) && draft.requiresRevocationConfirmation
    val checkoutRemoved = ShopPermission.Checkout in draft.subject.member.permissions &&
        ShopPermission.Checkout !in draft.permissions && !draft.inherited(ShopPermission.Checkout)
    Scaffold(topBar = { AdminPermissionsAppBar(R.string.iam_review_change, R.string.iam_review_compact) }) { padding ->
        ShopRouteColumn(contentPadding = padding) {
            if (allowed) {
                MemberIdentity(draft.subject)
                Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer) {
                    Column(Modifier.fillMaxWidth().padding(ShopSpacing.content),
                        verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                        Text(stringResource(if (checkoutRemoved) R.string.iam_revoke_checkout_title else R.string.iam_revoke_title),
                            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(stringResource(if (checkoutRemoved) R.string.iam_revoke_checkout_body else R.string.iam_revoke_body))
                    }
                }
                Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.fillMaxWidth().padding(ShopSpacing.content),
                        verticalArrangement = Arrangement.spacedBy(ShopSpacing.small)) {
                        AdminHeading(stringResource(R.string.iam_offline_note))
                        Text(stringResource(R.string.iam_revoke_offline_body))
                    }
                }
                ShopPrimaryButton(stringResource(R.string.iam_confirm_revocation)) { onConfirm(draft) }
                Text(stringResource(R.string.iam_online_required), style = MaterialTheme.typography.bodyMedium)
            } else Text(stringResource(R.string.iam_access_unavailable))
            ShopSecondaryButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.iam_go_back)) }
        }
    }
}
