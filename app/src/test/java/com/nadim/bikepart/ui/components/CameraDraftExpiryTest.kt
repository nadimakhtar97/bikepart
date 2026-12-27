package com.nadim.bikepart.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CameraDraftExpiryTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun expiredCaptureCleanupPreservesCurrentDraftAndPendingCapture() {
        val now = System.currentTimeMillis()
        val expired = now - 25L * 60 * 60 * 1000
        val active = temporary.newFile("capture_active.jpg")
        val pending = temporary.newFile("capture_pending.jpg")
        val abandoned = temporary.newFile("capture_abandoned.jpg")
        val foreign = temporary.newFile("not_a_capture.jpg")
        temporary.newFile("capture_recent.jpg")
        listOf(active, pending, abandoned, foreign).forEach { assertTrue(it.setLastModified(expired)) }
        val expiredFiles = expiredCameraDraftFiles(
            temporary.root, setOf(active.absolutePath, pending.absolutePath), now,
        )
        assertEquals(listOf(abandoned), expiredFiles)
    }
}
