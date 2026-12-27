package com.nadim.bikepart.shop

import org.junit.Assert.*
import org.junit.Test

class ProductPhotoDrivePolicyTest {
    @Test fun stagingRequiresConnectedIdentityAndPrivatePurposeWhileOtherBuildsAreUnchanged() {
        for (identity in listOf(false, true)) {
            for (privatePurpose in listOf(false, true)) {
                assertFalse(driveTransportAllowed("staging", false, privatePurpose, identity))
                assertTrue(driveTransportAllowed("debug", false, privatePurpose, identity))
                assertTrue(driveTransportAllowed("release", false, privatePurpose, identity))
            }
        }
        assertFalse(driveTransportAllowed("staging", true, false, true))
        assertFalse(driveTransportAllowed("staging", true, true, false))
        assertTrue(driveTransportAllowed("staging", true, true, true))
    }

    @Test fun stagingMarkerCannotMatchProductionOrOtherDatasetOrOwner() {
        val binding = StagingPhotoBinding("dataset-one", "admin-one", "stage@example.test")
        assertTrue(binding.matchesEmail("STAGE@example.test"))
        assertFalse(binding.matchesEmail("other@example.test"))
        assertFalse(binding.matchesEmail(null))
        assertTrue(binding.matches(StagingPhotoBinding("dataset-one", "admin-one", "stage@example.test").properties))
        assertFalse(binding.matches(null))
        assertFalse(binding.matches(emptyMap()))
        assertFalse(binding.matches(mapOf("environment" to "production")))
        assertFalse(binding.matches(StagingPhotoBinding("dataset-two", "admin-one", "stage@example.test").properties))
        assertFalse(binding.matches(StagingPhotoBinding("dataset-one", "admin-two", "stage@example.test").properties))
        assertFalse(binding.properties.toString().contains("admin-one"))
        assertFalse(binding.properties.toString().contains("dataset-one"))
    }
}
