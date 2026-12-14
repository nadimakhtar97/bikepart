package com.nadim.bikepart.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VerifiedShopReaderTest {
    private val dataset = "00000000-0000-0000-0000-000000000001"
    private val epoch = "00000000-0000-0000-0000-000000000002"
    private val admin = ShopMembership("admin-uid", ShopRole.Admin, emptySet())

    private fun marker(overrides: Map<String, Any> = emptyMap()) = mapOf<String, Any>(
        "schemaVersion" to 2L, "minimumClientProtocol" to 2L,
        "datasetId" to dataset, "epoch" to epoch, "state" to "active",
    ) + overrides

    private fun memberDoc(overrides: Map<String, Any> = emptyMap()) = mapOf<String, Any>(
        "active" to true, "role" to "admin", "permissions" to emptyList<String>(),
    ) + overrides

    @Test fun validMarkerAndMembershipResolve() =
        assertEquals(VerifiedShop(dataset, epoch), verifiedShopFrom(marker(), memberDoc(), "admin-uid", admin))

    @Test fun inactiveMarkerDoesNotResolve() =
        assertNull(verifiedShopFrom(marker(mapOf("state" to "preparing")), memberDoc(), "admin-uid", admin))

    @Test fun wrongSchemaDoesNotResolve() =
        assertNull(verifiedShopFrom(marker(mapOf("schemaVersion" to 3L)), memberDoc(), "admin-uid", admin))

    @Test fun missingDatasetDoesNotResolve() =
        assertNull(verifiedShopFrom(marker() - "datasetId", memberDoc(), "admin-uid", admin))

    @Test fun inactiveMemberDoesNotResolve() =
        assertNull(verifiedShopFrom(marker(), memberDoc(mapOf("active" to false)), "admin-uid", admin))

    @Test fun roleMismatchDoesNotResolve() =
        assertNull(verifiedShopFrom(marker(), memberDoc(mapOf("role" to "staff")), "admin-uid", admin))

    @Test fun permissionMismatchDoesNotResolve() =
        assertNull(verifiedShopFrom(marker(), memberDoc(mapOf("permissions" to listOf("editProducts"))), "admin-uid", admin))

    @Test fun otherAccountDoesNotResolve() =
        assertNull(verifiedShopFrom(marker(), memberDoc(), "other-uid", admin))

    @Test fun nullDocumentsDoNotResolve() {
        assertNull(verifiedShopFrom(null, memberDoc(), "admin-uid", admin))
        assertNull(verifiedShopFrom(marker(), null, "admin-uid", admin))
    }
}
