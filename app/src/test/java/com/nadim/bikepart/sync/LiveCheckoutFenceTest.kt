package com.nadim.bikepart.sync

import org.junit.Assert.*
import org.junit.Test

class LiveCheckoutFenceTest {
    private val dataset = "00000000-0000-0000-0000-000000000001"
    private val epoch = "00000000-0000-0000-0000-000000000002"
    private fun marker() = mapOf<String, Any>("schemaVersion" to 2L, "minimumClientProtocol" to 2L,
        "datasetId" to dataset, "epoch" to epoch, "state" to "active")

    @Test fun activeMarkerCapturesEpochAndCheckedRevision() {
        assertEquals(LiveCheckoutFence(epoch, 3), readLiveCheckoutFence(marker() + ("checkoutFence" to 3L), dataset))
        assertEquals(LiveCheckoutFence(epoch, 0), readLiveCheckoutFence(marker(), dataset))
    }
    @Test fun markerWithLegacyFieldsStillParses() {
        val legacy = marker() + mapOf<String, Any>(
            "legacyWriters" to "stale", "legacyCollections" to "writable",
            "convertedDigest" to "a".repeat(64),
        )
        assertEquals(LiveCheckoutFence(epoch, 0), readLiveCheckoutFence(legacy, dataset))
    }
    @Test fun staleEpochOrRevisionDoesNotAuthorizeAPendingAttempt() {
        val fence = LiveCheckoutFence(epoch, 3)
        assertFalse(fence.matches(mapOf("lifecycleEpoch" to epoch, "lifecycleFence" to 2L)))
        assertFalse(fence.matches(mapOf("lifecycleEpoch" to dataset, "lifecycleFence" to 3L)))
        assertFalse(fence.matches(emptyMap()))
        assertTrue(fence.matches(mapOf("lifecycleEpoch" to epoch, "lifecycleFence" to 3L)))
    }
    @Test fun malformedActiveFenceFailsClosed() {
        for (bad in listOf<Any>(-1L, 1.0, "1", 9_007_199_254_740_992L)) {
            assertTrue("Invalid authoritative counter must not fall back to legacy", runCatching {
                readLiveCheckoutFence(marker() + ("checkoutFence" to bad), dataset)
            }.isFailure)
        }
        assertTrue(runCatching { readLiveCheckoutFence(marker() + ("epoch" to "bad"), dataset) }.isFailure)
        assertTrue(runCatching { readLiveCheckoutFence(marker() + ("schemaVersion" to 3L), dataset) }.isFailure)
    }
    @Test fun unactivatedOrOtherDatasetDoesNotChangeLegacyCheckout() {
        assertNull(readLiveCheckoutFence(null, dataset))
        assertNull(readLiveCheckoutFence(marker() + ("state" to "preparing"), dataset))
        assertNull(readLiveCheckoutFence(marker(), "00000000-0000-0000-0000-000000000003"))
    }
}
