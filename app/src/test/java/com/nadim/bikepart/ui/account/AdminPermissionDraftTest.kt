package com.nadim.bikepart.ui.account

import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ShopMember
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import org.junit.Assert.*
import org.junit.Test

class AdminPermissionDraftTest {
    private val admin = ShopAccess("admin", ShopMembership("admin", ShopRole.Admin, emptySet()), ShopAccess.Status.Verified)
    private fun subject(role: ShopRole = ShopRole.Owner, active: Boolean = true,
        grants: Set<ShopPermission> = emptySet(), revision: Long? = 1L, uid: String = "owner") =
        AdminPermissionSubject(ShopMember(uid, active, role, grants, displayName = "Ravi"), revision)

    @Test fun onlyVerifiedAdminMayEditEligibleDifferentMemberAtVerifiedRevision() {
        assertNotNull(AdminPermissionDraft.open(admin, subject()))
        assertNotNull(AdminPermissionDraft.open(admin, subject(active = false)))
        assertNull(AdminPermissionDraft.open(admin, subject(ShopRole.Admin)))
        assertNull(AdminPermissionDraft.open(admin, subject(ShopRole.PendingApproval)))
        assertNull(AdminPermissionDraft.open(admin, subject(uid = "admin")))
        assertNull(AdminPermissionDraft.open(admin.copy(status = ShopAccess.Status.Offline), subject()))
        assertNull(AdminPermissionDraft.open(admin.copy(status = ShopAccess.Status.Checking), subject()))
        assertNull(AdminPermissionDraft.open(admin.copy(uid = "other"), subject()))
        assertNull(AdminPermissionDraft.open(admin.copy(membership = ShopMembership("admin", ShopRole.Staff, emptySet())), subject()))
        assertNull(AdminPermissionDraft.open(admin, subject(revision = null)))
        assertNull(AdminPermissionDraft.open(admin, subject(revision = -1)))
        assertNull(AdminPermissionDraft.open(admin, subject(revision = Long.MAX_VALUE)))
        assertNull(AdminPermissionDraft.open(admin, subject(revision = 0)))
        assertNotNull(AdminPermissionDraft.open(admin, subject(revision = 0), revisionlessTransitionVerified = true))
    }

    @Test fun ownerCheckoutIsInheritedAndCannotBeRemovedOrStoredByToggle() {
        val draft = AdminPermissionDraft.open(admin, subject())!!
        assertTrue(draft.inherited(ShopPermission.Checkout))
        assertTrue(draft.checked(ShopPermission.Checkout))
        assertEquals(draft, draft.withPermission(ShopPermission.Checkout, false))
        assertEquals(draft, draft.withPermission(ShopPermission.Checkout, true))
        assertFalse(draft.dirty)
        val existingExplicit = AdminPermissionDraft.open(admin, subject(grants = setOf(ShopPermission.Checkout)))!!
        assertEquals(existingExplicit, existingExplicit.withPermission(ShopPermission.Checkout, false))
        assertTrue(existingExplicit.permissions.contains(ShopPermission.Checkout))
    }

    @Test fun explicitGrantEditPreservesRoleAndRevisionAndRecognizesRevocation() {
        val original = AdminPermissionDraft.open(admin, subject(ShopRole.Staff, grants = setOf(ShopPermission.Checkout, ShopPermission.ReadSales)))!!
        val added = original.withPermission(ShopPermission.ReceiveStock, true)
        assertTrue(added.dirty)
        assertFalse(added.requiresRevocationConfirmation)
        assertEquals(ShopRole.Staff, added.subject.member.role)
        assertEquals(1L, added.expectedRevision)
        assertEquals(setOf(ShopPermission.Checkout, ShopPermission.ReadSales, ShopPermission.ReceiveStock), added.permissions)
        val removed = added.withPermission(ShopPermission.Checkout, false)
        assertTrue(removed.requiresRevocationConfirmation)
        assertTrue(added.withActive(false).requiresRevocationConfirmation)
        assertFalse(original.withActive(false).withActive(true).dirty)
        assertFalse(added.withPermission(ShopPermission.ReceiveStock, false).dirty)
    }

    @Test fun staleActorCannotSubmitDraftAndUnconfirmedRetryKeepsExactIntent() {
        val draft = AdminPermissionDraft.open(admin, subject())!!.withPermission(ShopPermission.EditProducts, true)
        assertTrue(draft.canSubmit(admin, AdminPermissionSaveState.Editing))
        assertFalse(draft.canSubmit(admin, AdminPermissionSaveState.Saving))
        assertFalse(draft.canSubmit(admin, AdminPermissionSaveState.Conflict))
        assertFalse(draft.canSubmit(admin, AdminPermissionSaveState.Saved))
        assertFalse(draft.canSubmit(admin.copy(status = ShopAccess.Status.Checking), AdminPermissionSaveState.Editing))
        assertFalse(draft.canSubmit(admin.copy(uid = "other"), AdminPermissionSaveState.Unconfirmed))
        assertTrue(draft.canSubmit(admin, AdminPermissionSaveState.Unconfirmed))
        assertFalse(draft.canEdit(admin, AdminPermissionSaveState.Unconfirmed))
    }
}
