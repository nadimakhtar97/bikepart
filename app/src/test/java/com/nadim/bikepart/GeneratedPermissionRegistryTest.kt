package com.nadim.bikepart

import com.nadim.bikepart.sync.PermissionRegistry
import com.nadim.bikepart.sync.ShopMember
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class GeneratedPermissionRegistryTest {
    private val capabilityIds = listOf("editProducts", "receiveStock", "correctStock", "checkout", "readSales")

    private fun grantSubsets(): List<Set<ShopPermission>> =
        (0 until (1 shl ShopPermission.entries.size)).map { mask ->
            ShopPermission.entries.filterIndexed { index, _ -> (mask and (1 shl index)) != 0 }.toSet()
        }

    // Independent compatibility oracle: the pre-registry typed membership contract.
    private fun expected(role: ShopRole, grants: Set<ShopPermission>, action: ShopPermission): Boolean =
        role != ShopRole.PendingApproval &&
            (role == ShopRole.Admin || role == ShopRole.Owner && action == ShopPermission.Checkout || action in grants)

    @Test fun stableWireIdsAndTypedMetadataStayAligned() {
        assertEquals(listOf("admin", "owner", "staff", "pendingApproval"), ShopRole.entries.map { it.wireName })
        assertEquals(capabilityIds, ShopPermission.entries.map { it.wireName })
        assertEquals(capabilityIds, PermissionRegistry.permissions.map { it.id })
        assertEquals(ShopPermission.entries.map { it.name }, PermissionRegistry.permissions.map { it.kotlinName })
        assertEquals(1, PermissionRegistry.SCHEMA_VERSION)
    }

    @Test fun typedMembershipPreservesAllRoleAndGrantCombinations() {
        for (role in ShopRole.entries) for (grants in grantSubsets()) {
            val member = ShopMembership("synthetic", role, grants)
            for (action in ShopPermission.entries) {
                assertEquals("typed " + role + "/" + grants + "/" + action, expected(role, grants, action), member.allows(action))
            }
        }
    }

    @Test fun inactiveMemberProjectionRemainsAbsentAndPendingCannotAcquireGrants() {
        for (active in listOf(false, true)) for (role in ShopRole.entries) for (grants in grantSubsets()) {
            val member = ShopMember(uid = "synthetic", active = active, role = role, permissions = grants).membership()
            assertEquals(active && role != ShopRole.PendingApproval, member != null)
            for (action in ShopPermission.entries) {
                assertEquals("projection " + active + "/" + role + "/" + grants + "/" + action,
                    active && expected(role, grants, action), member?.allows(action) == true)
            }
        }
    }

    @Test fun rawGeneratedEligibilityPreservesValidDefaultsAndDeniesMalformedInputs() {
        for (active in listOf(false, true)) for (role in ShopRole.entries) for (grants in grantSubsets()) {
            for (action in ShopPermission.entries) {
                assertEquals("raw " + active + "/" + role + "/" + grants + "/" + action,
                    active && expected(role, grants, action),
                    PermissionRegistry.allowsPermission(active, role.wireName, grants.map { it.wireName }, action.wireName))
            }
        }
        for (permission in listOf(null, "", "futurePermission", "constructor")) {
            assertFalse(PermissionRegistry.isKnownPermission(permission))
            assertFalse(PermissionRegistry.allowsPermission(true, "admin", emptyList(), permission))
        }
        for (role in listOf(null, "", "futureRole", "pendingApproval")) {
            assertFalse(PermissionRegistry.allowsPermission(true, role, capabilityIds, "checkout"))
        }
        for (grants in listOf(null, listOf("unknown"), listOf("checkout", "unknown"), listOf("checkout", "checkout"))) {
            assertFalse(PermissionRegistry.allowsPermission(true, "admin", grants, "checkout"))
            assertFalse(PermissionRegistry.allowsPermission(true, "staff", grants, "checkout"))
        }
    }
}
