package com.nadim.bikepart

import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.shop.PhotoReference
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.sync.ShopMember
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.visibleTo
import com.nadim.bikepart.ui.Screen
import com.nadim.bikepart.ui.allows
import com.nadim.bikepart.ui.migratedForRestore
import com.nadim.bikepart.ui.screenBackStackSaver
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class ShopPermissionsTest {
    @Test fun printerSettingsAndLabelsShareTheAdminGate() {
        for (role in ShopRole.entries) {
            val member = ShopMembership("member", role, emptySet())
            assertEquals(member.allows(Screen.Labels), member.allows(Screen.PrinterSettings))
            assertEquals(role == ShopRole.Admin, member.allows(Screen.PrinterSettings))
        }
        assertFalse((null as ShopMembership?).allows(Screen.PrinterSettings))
    }

    private val shop = ShopSnapshot(
        emptyList(), listOf(Product("product", "sku", "Brake pads", "category", "", 100, 2, buyingPriceRupees = 65)),
        1, Appearance.System,
    )

    @Test fun templateFlagControlsRoutesAndRestoredNavigationWithoutRemovingProductAccess() {
        val admin = ShopMembership("admin", ShopRole.Admin, emptySet())
        val staff = ShopMembership("editor", ShopRole.Staff, setOf(ShopPermission.EditProducts))
        for (member in listOf(admin, staff)) {
            for (route in listOf(Screen.Templates, Screen.TemplateDetail, Screen.TemplateForm)) {
                assertEquals(BuildConfig.PRODUCT_TEMPLATES_ENABLED, member.allows(route))
                assertEquals(if (BuildConfig.PRODUCT_TEMPLATES_ENABLED) route else Screen.More, route.migratedForRestore())
            }
            assertTrue(member.allows(Screen.Create)); assertTrue(member.allows(Screen.Edit)); assertTrue(member.allows(Screen.CatalogSearch))
        }
        val restored = requireNotNull(screenBackStackSaver.restore(listOf(Screen.More, Screen.Templates, Screen.TemplateDetail, Screen.Create)))
        assertEquals(if (BuildConfig.PRODUCT_TEMPLATES_ENABLED) listOf(Screen.More, Screen.Templates, Screen.TemplateDetail, Screen.Create) else listOf(Screen.More, Screen.Create), restored.toList())
    }

    @Test fun editPermissionDoesNotGrantPrivatePhotoAccess() {
        val product = shop.products.single().copy(photo = PhotoReference("a".repeat(64), 1),
            additionalPhotos = listOf(PhotoReference("b".repeat(64), 2)))
        val catalog = shop.copy(products = listOf(product))
        val admin = ShopMembership("admin", ShopRole.Admin, emptySet())
        val staff = ShopMembership("staff", ShopRole.Staff, setOf(ShopPermission.EditProducts))
        assertEquals(product, catalog.visibleTo(admin)!!.products.single())
        assertTrue(staff.allows(Screen.Edit))
        assertFalse(staff.copy(permissions = emptySet()).allows(Screen.Edit))
        val visible = catalog.visibleTo(staff)!!.products.single()
        assertNull(visible.photo)
        assertTrue(visible.additionalPhotos.isEmpty())
    }

    @Test fun restrictedMembershipCannotReadPriorReceiptOrBuyingPrice() {
        val staff = ShopMembership("staff", ShopRole.Staff, emptySet())
        val visible = shop.visibleTo(staff)!!
        assertEquals(2L, visible.products.single().quantity)
        assertEquals(100L, visible.products.single().priceRupees)
        assertEquals(0L, visible.products.single().buyingPriceRupees)
        assertFalse(staff.allows(Screen.Receipt))
        assertFalse(staff.allows(Screen.Carts))
        assertNull(shop.visibleTo(null))
    }

    @Test fun roleDefaultsAndExplicitGrantsControlRoutesIndependently() {
        val admin = ShopMembership("admin", ShopRole.Admin, emptySet())
        val owner = ShopMembership("owner", ShopRole.Owner, emptySet())
        val granted = ShopMembership("staff", ShopRole.Staff, setOf(ShopPermission.ReadSales))
        assertTrue(admin.allows(Screen.Receipt))
        assertTrue(owner.allows(Screen.Checkout))
        assertFalse(owner.allows(Screen.Sales))
        assertTrue(granted.allows(Screen.Sales))
        assertFalse(granted.allows(Screen.Carts))
        assertTrue(granted.allows(Screen.Receipt))
    }

    @Test fun approvalRoutesRequireExplicitRuntimeAndActiveMembershipNotCheckoutPermission() {
        val owner = ShopMembership("owner", ShopRole.Owner, emptySet())
        val staff = ShopMembership("staff", ShopRole.Staff, emptySet())
        val pending = ShopMembership("pending", ShopRole.PendingApproval, ShopPermission.entries.toSet())
        for (route in listOf(Screen.Approvals, Screen.ApprovalRequest("synthetic"))) {
            assertTrue(owner.allows(route, false, true))
            assertTrue(staff.allows(route, false, true))
            assertFalse(owner.allows(route, true, false))
            assertFalse(pending.allows(route, true, true))
        }
    }

    @Test fun primaryModeSyncStatusDoesNotGrantAdministrativeRoutes() {
        val admin = ShopMembership("admin", ShopRole.Admin, emptySet())
        val owner = ShopMembership("owner", ShopRole.Owner, emptySet())
        val stock = ShopMembership("stock", ShopRole.Staff, setOf(ShopPermission.ReceiveStock))
        val reader = ShopMembership("reader", ShopRole.Staff, setOf(ShopPermission.ReadSales))
        val pending = ShopMembership("pending", ShopRole.PendingApproval, ShopPermission.entries.toSet())
        assertTrue(admin.allows(Screen.SyncStatus, false))
        for (member in listOf(owner, stock)) {
            assertFalse(member.allows(Screen.SyncStatus, false))
            assertTrue(member.allows(Screen.SyncStatus, true))
            assertFalse(member.allows(Screen.Backups, true))
            assertFalse(member.allows(Screen.DeveloperOption, true))
        }
        assertFalse(reader.allows(Screen.SyncStatus, true))
        assertFalse(pending.allows(Screen.SyncStatus, true))
    }

    @Test fun checkoutKeepsDraftsButLosingReadSalesClosesAllHistoryRoutes() {
        val cashier = ShopMembership("staff", ShopRole.Staff, setOf(ShopPermission.Checkout))
        val reader = cashier.copy(permissions = cashier.permissions + ShopPermission.ReadSales)
        assertTrue(reader.allows(Screen.Carts))
        assertTrue(cashier.allows(Screen.Carts))
        for (route in listOf(Screen.Sales, Screen.Receipt, Screen.SalesForRange("2026-01-01", "2026-01-02"))) {
            assertTrue(reader.allows(route))
            assertFalse(cashier.allows(route))
        }
    }

    @Test fun productHistoryDestinationsPreserveExistingReadPermissionAndProductIdentity() {
        val admin = ShopMembership("admin", ShopRole.Admin, emptySet())
        val staff = ShopMembership("staff", ShopRole.Staff, setOf(ShopPermission.ReceiveStock, ShopPermission.CorrectStock))
        val salesReader = staff.copy(permissions = staff.permissions + ShopPermission.ReadSales)
        val pending = ShopMembership("pending", ShopRole.PendingApproval, ShopPermission.entries.toSet())
        for (kind in com.nadim.bikepart.ui.ProductHistoryKind.entries) {
            val route = Screen.ProductHistory("part-a", kind)
            assertEquals(route, Json.decodeFromString(Screen.serializer(), Json.encodeToString(Screen.serializer(), route)))
            assertNotEquals(route, route.copy(productId = "part-b"))
            assertTrue(admin.allows(route))
            assertFalse(staff.allows(route))
            assertEquals(kind == com.nadim.bikepart.ui.ProductHistoryKind.Sales, salesReader.allows(route))
            assertFalse(pending.allows(route))
        }
    }

    @Test fun pendingApprovalMembershipGrantsNothing() {
        val pending = ShopMembership("pending", ShopRole.PendingApproval, emptySet())
        assertEquals("pendingApproval", ShopRole.PendingApproval.wireName)
        assertEquals("admin", ShopRole.Admin.wireName)
        assertFalse(pending.allows(ShopPermission.Checkout))
        assertFalse(pending.allows(ShopPermission.ReadSales))
        assertNull(shop.visibleTo(pending))
        assertFalse(pending.allows(Screen.Home))
        assertFalse(pending.allows(Screen.Stock))
        assertFalse(pending.allows(Screen.More))
        assertFalse(pending.allows(Screen.Checkout))
        assertTrue(pending.allows(Screen.GoogleAccount))
        // Defense-in-depth: even a pending membership carrying every grant must allow nothing.
        val armedPending = ShopMembership("pending", ShopRole.PendingApproval, ShopPermission.entries.toSet())
        ShopPermission.entries.forEach { assertFalse(armedPending.allows(it)) }
    }

    @Test fun pendingMemberNeverProducesGrantableMembership() {
        val pending = ShopMember("pending", active = false, role = ShopRole.PendingApproval, permissions = emptySet())
        assertNull(pending.membership())
        val forceActivated = pending.copy(active = true)
        assertNull(forceActivated.membership())
    }

    @Test fun reportsRouteFollowsReadSalesExactlyLikeSalesHistory() {
        val admin = ShopMembership("admin", ShopRole.Admin, emptySet())
        val owner = ShopMembership("owner", ShopRole.Owner, emptySet())
        val granted = ShopMembership("staff", ShopRole.Staff, setOf(ShopPermission.ReadSales))
        val plainStaff = ShopMembership("staff2", ShopRole.Staff, emptySet())
        val pending = ShopMembership("pending", ShopRole.PendingApproval, setOf(ShopPermission.ReadSales))
        assertTrue(admin.allows(Screen.Reports))
        assertFalse(owner.allows(Screen.Reports))   // Owner gets Checkout implicitly, not ReadSales
        assertTrue(granted.allows(Screen.Reports))
        assertFalse(plainStaff.allows(Screen.Reports))
        assertFalse(pending.allows(Screen.Reports))
    }

    @Test fun reportsDrillDownHasItsOwnRestorableRouteWithTheSamePermissionAsSales() {
        val reader = ShopMembership("staff", ShopRole.Staff, setOf(ShopPermission.ReadSales))
        val cashier = ShopMembership("owner", ShopRole.Owner, emptySet())
        val date = "2026-12-12"
        val drillDown = Screen.SalesForRange(date, date)

        assertNotEquals(Screen.Sales, drillDown)
        assertEquals(drillDown, Json.decodeFromString(Screen.serializer(), Json.encodeToString(Screen.serializer(), drillDown)))
        assertTrue(reader.allows(drillDown))
        assertFalse(cashier.allows(drillDown))
    }

    @Test fun shopMemberProfileFieldsDefaultToNullForLegacyMembers() {
        val legacy = ShopMember("u1", active = true, role = ShopRole.Staff, permissions = emptySet())
        assertNull(legacy.displayName); assertNull(legacy.phone); assertNull(legacy.email)
        val pending = ShopMember("u2", active = false, role = ShopRole.PendingApproval,
            permissions = emptySet(), displayName = "Synthetic User", phone = "+919876543210", email = "synthetic@example.com")
        assertEquals("Synthetic User", pending.displayName)
        assertEquals("+919876543210", pending.phone)
    }
}
