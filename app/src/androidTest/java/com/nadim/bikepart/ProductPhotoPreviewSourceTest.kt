package com.nadim.bikepart

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.MAX_PHOTO_BYTES
import com.nadim.bikepart.shop.PhotoReference
import com.nadim.bikepart.ui.components.ProductPhoto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

class ProductPhotoPreviewSourceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun localDraftsKeepOriginalBytesAndInvalidOrOversizedImagesRemainUnavailable() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val directory = File(context.filesDir, "product-camera-drafts").apply { mkdirs() }
        val camera = File.createTempFile("capture_preview_source_", ".jpg", directory)
        val gallery = File.createTempFile("gallery_preview_source_", ".img", directory)
        val external = File.createTempFile("preview_source_", ".jpg", File(context.cacheDir, "camera_photos").apply { mkdirs() })
        val oversized = File.createTempFile("capture_preview_source_", ".jpg", directory)
        val empty = File.createTempFile("gallery_preview_source_", ".img", directory)
        val corrupt = File.createTempFile("capture_preview_source_", ".jpg", directory)
        val missing = File.createTempFile("capture_preview_source_", ".jpg", directory)
        val externalOversized = File.createTempFile("preview_source_", ".jpg", external.parentFile)
        val files = listOf(camera, gallery, external, oversized, empty, corrupt, missing, externalOversized)
        try {
            val bitmap = Bitmap.createBitmap(48, 24, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(android.graphics.Color.BLUE)
                camera.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            } finally { bitmap.recycle() }
            camera.copyTo(gallery, overwrite = true)
            camera.copyTo(external, overwrite = true)
            for (file in listOf(oversized, externalOversized)) {
                camera.copyTo(file, overwrite = true)
                RandomAccessFile(file, "rw").use { it.setLength(MAX_PHOTO_BYTES + 1) }
            }
            corrupt.writeText("not an image")
            val bytes = camera.readBytes()
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            val reference = PhotoReference(hash, bytes.size.toLong())
            val uris = files.map { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", it).toString() }
            assertTrue(missing.delete())
            val loads = AtomicInteger()
            compose.setContent {
                Column {
                    uris.forEach { uri ->
                        ProductPhoto(null, { error("selected photo bypassed its source") }, Modifier.size(48.dp), selectedUri = uri)
                    }
                    ProductPhoto(reference, {
                        assertEquals(reference, it)
                        loads.incrementAndGet()
                        bytes
                    }, Modifier.size(48.dp))
                }
            }
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Product photo").fetchSemanticsNodes().size == 4 }
            compose.waitForIdle()
            compose.onAllNodesWithContentDescription("Product photo").assertCountEquals(4)
            compose.onAllNodesWithContentDescription("Photo unavailable").assertCountEquals(5)
            assertEquals(1, loads.get())
            listOf(camera, gallery, external).forEach {
                assertTrue(bytes.contentEquals(it.readBytes()))
            }
            assertEquals(MAX_PHOTO_BYTES + 1, oversized.length())
            assertEquals(MAX_PHOTO_BYTES + 1, externalOversized.length())
        } finally { files.forEach { it.delete() } }
    }
}
