package com.nadim.bikepart.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ActiveShopProtocolTest {
    @Test fun knownPermissionNamesAreParsed() {
        assertEquals(
            setOf(ShopPermission.EditProducts, ShopPermission.Checkout),
            memberGrants(listOf("editProducts", "checkout")),
        )
    }

    @Test fun legacyEmptyPlaceholderGrantsNothing() {
        assertEquals(emptySet<ShopPermission>(), memberGrants(listOf("")))
    }

    @Test fun duplicateEntriesAreInvalid() {
        assertNull(memberGrants(listOf("editProducts", "editProducts")))
    }

    @Test fun nonStringEntriesAreInvalid() {
        assertNull(memberGrants(listOf("editProducts", 7)))
    }

    @Test fun unknownNamesAreIgnored() {
        assertEquals(setOf(ShopPermission.EditProducts), memberGrants(listOf("unknown", "editProducts")))
    }

    @Test fun emptyPermissionsGrantNothing() {
        assertEquals(emptySet<ShopPermission>(), memberGrants(emptyList<Any>()))
    }
}
