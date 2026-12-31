package com.nadim.bikepart.ui.account

import com.nadim.bikepart.sync.PermissionRegistry
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ShopMember
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole

/** Presentation contract only: a member and revision from a verified server read.
 * No screen may infer a missing revision from local cache. */
internal data class AdminPermissionSubject(val member: ShopMember, val grantRevision: Long?)

internal enum class AdminPermissionSaveState { Editing, Saving, Saved, Unconfirmed, Conflict, RefreshRequired, Refreshing, ReadFailed }

internal fun ShopAccess.isVerifiedAdmin() =
    uid != null && membership?.let { it.uid == uid && it.role == ShopRole.Admin } == true && status == ShopAccess.Status.Verified

private const val MaxGrantRevision = 9_007_199_254_740_991L // Match the server's safe integer contract.

internal class AdminPermissionDraft private constructor(
    val actorUid: String,
    val subject: AdminPermissionSubject,
    val expectedRevision: Long,
    val active: Boolean,
    val permissions: Set<ShopPermission>,
) {
    val dirty: Boolean get() = active != subject.member.active || permissions != subject.member.permissions
    val requiresRevocationConfirmation: Boolean
        get() = (subject.member.active && !active) || !permissions.containsAll(subject.member.permissions)

    /** Role defaults come from the shared registry, not a second grant table. */
    fun inherited(permission: ShopPermission) =
        PermissionRegistry.allowsMembership(subject.member.role, emptySet(), permission)
    fun checked(permission: ShopPermission) = inherited(permission) || permission in permissions

    fun withActive(value: Boolean) =
        if (value == active) this else AdminPermissionDraft(actorUid, subject, expectedRevision, value, permissions)

    fun withPermission(permission: ShopPermission, value: Boolean): AdminPermissionDraft {
        if (inherited(permission) || value == (permission in permissions)) return this
        return AdminPermissionDraft(actorUid, subject, expectedRevision, active,
            if (value) permissions + permission else permissions - permission)
    }

    fun canEdit(access: ShopAccess, state: AdminPermissionSaveState): Boolean =
        access.isVerifiedAdmin() && access.uid == actorUid && state == AdminPermissionSaveState.Editing

    fun canSubmit(access: ShopAccess, state: AdminPermissionSaveState): Boolean =
        access.isVerifiedAdmin() && access.uid == actorUid && dirty &&
            state in setOf(AdminPermissionSaveState.Editing, AdminPermissionSaveState.Unconfirmed)

    companion object {
        /** No Admin/self/pending edits, arbitrary role changes, or unverified revisions.
         * Revision zero requires a separately verified, explicitly enabled transition.
         * The future authorized host still performs identity/revision checks on save. */
        fun open(access: ShopAccess, subject: AdminPermissionSubject,
            revisionlessTransitionVerified: Boolean = false): AdminPermissionDraft? {
            val actor = access.uid ?: return null
            val member = subject.member
            val revision = subject.grantRevision ?: return null
            if (!access.isVerifiedAdmin() || member.uid == actor ||
                member.role !in setOf(ShopRole.Owner, ShopRole.Staff) ||
                revision < 0 || revision >= MaxGrantRevision || (revision == 0L && !revisionlessTransitionVerified)
            ) return null
            return AdminPermissionDraft(actor, subject, revision, member.active, member.permissions.toSet())
        }
    }
}
