package com.nadim.bikepart.shop

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveEditCountsTest {
    @Test fun countsOnlyVerifiedRejectionsForCurrentMemberAndGeneration() {
        val row = LiveSyncOutboxRow("op", "dataset", "epoch", "actor", "device", "edit", 1, 1, "{}", "digest")
        val rejected = row.copy(state = "rejected", errorCode = "unsupported-normalization-runtime")
        val rows = listOf(
            row, row.copy(epoch = null, state = "awaiting-enrollment"),
            row.copy(state = "awaiting-result"), rejected, row.copy(state = "rejected-awaiting-apply"),
            rejected.copy(epoch = "old"), rejected.copy(datasetId = "other"), rejected.copy(actorUid = "other"),
        )
        assertEquals(LiveEditCounts(1, 1, 1, 2, true), liveEditCounts(rows, "dataset", "actor", "epoch"))
        assertEquals(LiveEditCounts(held = 1), liveEditCounts(rows, "dataset", "actor", null))
        assertEquals(LiveEditCounts(), liveEditCounts(emptyList(), "dataset", "actor", "epoch"))
    }
}
