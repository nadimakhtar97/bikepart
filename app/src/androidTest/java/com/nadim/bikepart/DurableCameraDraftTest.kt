package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.CatalogDraft
import com.nadim.bikepart.shop.encode
import com.nadim.bikepart.ui.products.CameraFormState
import com.nadim.bikepart.ui.products.CameraRecoveryDraft
import com.nadim.bikepart.ui.products.CameraRecoveryStore
import com.nadim.bikepart.ui.products.ProductFormMode
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class DurableCameraDraftTest {
    @Test fun freshProcessRecoversOnlyMatchingDraftAndCapture() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(context.noBackupFilesDir, "camera-test-" + UUID.randomUUID()).apply { mkdirs() }
        val images = File(directory, "captures").apply { mkdirs() }
        val capture = File(images, "capture_test.jpg").apply { writeBytes(ByteArray(500) { 1 }) }
        val now = 10_000L
        val original = CameraFormState(
            catalog = CatalogDraft(title = "Unsaved pad", categoryId = "category").encode(),
            quantity = "12", price = "150", buyingPrice = "73", initialPrice = null,
            assigned = false, distinct = false, mappings = mapOf("old" to "new"),
            locations = setOf("rack"), photoUris = listOf("content://synthetic/selected"),
            photoRemoved = false, editDraft = null,
        )
        try {
            val beforeDeath = CameraRecoveryStore(File(directory, "journal"), images, "old-process")
            assertTrue(beforeDeath.write(CameraRecoveryDraft("workspace", ProductFormMode.Create,
                "", null, null, original, capture.name, null, now, "old-process")))
            assertNull(beforeDeath.forRestart("workspace", now))
            // No Bundle, Compose holder, launcher registration, or old store object is reused.
            val afterDeath = CameraRecoveryStore(File(directory, "journal"), images, "new-process")
            val restored = requireNotNull(afterDeath.forRestart("workspace", now))
            assertEquals(original, restored.form)
            assertEquals(capture.name, restored.pendingName)
            assertTrue(afterDeath.captureFile(restored.pendingName!!)!!.isFile)
            afterDeath.claim(restored)
            assertNull(afterDeath.forRestart("workspace", now))
            // A second kill before the choice retains the pending image.
            val next = CameraRecoveryStore(File(directory, "journal"), images, "third-process")
            val pendingAgain = requireNotNull(next.forRestart("workspace", now))
            assertEquals(capture.name, pendingAgain.pendingName)
            assertTrue(next.write(pendingAgain.copy(process = next.process, pendingName = null)))
            val later = CameraRecoveryStore(File(directory, "journal"), images, "later-process")
            assertNull(later.forRestart("workspace", now))
            // A resolved record never reopens, and a foreign pending record is discarded.
            assertTrue(next.write(pendingAgain.copy(process = next.process)))
            assertNull(afterDeath.forRestart("foreign-workspace", now))
            assertFalse(capture.exists())
            assertNull(afterDeath.forRestart("workspace", now))
        } finally { directory.deleteRecursively() }
    }
}
