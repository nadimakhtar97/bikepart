package com.nadim.bikepart

import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.Sale
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.visibleTo
import com.nadim.bikepart.ui.Screen
import com.nadim.bikepart.ui.allows
import org.junit.Assert.*
import org.junit.Test

class ShopPermissionsTest {
    private val receipt = Sale("sale", "cart", 1, "customer", 1, 1, 100, 100, 0, emptyList())
    private val shop = ShopSnapshot(
        emptyList(), listOf(Product("product", "sku", "Brake pads", "category", "", 100, 2, buyingPriceRupees = 65)),
        1, Appearance.System, sales = listOf(receipt),
    )

    @Test fun restrictedMembershipCannotReadPriorReceiptOrBuyingPrice() {
        val staff = ShopMembership("staff", ShopRole.Staff, emptySet())
        val visible = shop.visibleTo(staff)!!
        assertEquals(2L, visible.products.single().quantity)
        assertEquals(100L, visible.products.single().priceRupees)
        assertEquals(0L, visible.products.single().buyingPriceRupees)
        assertTrue(visible.sales.isEmpty())
        assertFalse(staff.allows(Screen.Receipt))
        assertFalse(staff.allows(Screen.Carts))
        assertNull(shop.visibleTo(null))
    }

    @Test fun roleDefaultsAndExplicitGrantsControlRoutesIndependently() {
        val admin = ShopMembership("admin", ShopRole.Admin, emptySet())
        val owner = ShopMembership("owner", ShopRole.Owner, emptySet())
        val granted = ShopMembership("staff", ShopRole.Staff, setOf(ShopPermission.ReadSales))
        assertEquals(listOf(receipt), shop.visibleTo(admin)!!.sales)
        assertTrue(owner.allows(Screen.Checkout))
        assertFalse(owner.allows(Screen.Sales))
        assertTrue(granted.allows(Screen.Sales))
        assertFalse(granted.allows(Screen.Carts))
        assertEquals(listOf(receipt), shop.visibleTo(granted)!!.sales)
    }
}
