package com.nadim.bikepart

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.ui.components.stageCameraGalleryCopies
import com.nadim.bikepart.ui.components.deleteSavedCameraDraft
import com.nadim.bikepart.shop.MAX_PHOTO_BYTES
import com.nadim.bikepart.shop.CatalogDraft
import com.nadim.bikepart.shop.DraftPhoto
import com.nadim.bikepart.shop.PhotoReference
import com.nadim.bikepart.shop.ProductPhotoDraft
import com.nadim.bikepart.shop.encode
import com.nadim.bikepart.ui.products.CameraFormState
import com.nadim.bikepart.ui.products.CameraRecoveryDraft
import com.nadim.bikepart.ui.products.CameraRecoveryStore
import com.nadim.bikepart.ui.products.ProductFormMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelAndJoin
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File

class CameraGalleryDraftTest {
    @Test fun userSelectedGalleryBytesRemainReadableAfterSourceGrantDisappears() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val first = "content://synthetic-gallery/one"
        val second = "content://synthetic-gallery/two"
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 1, 2, 3)
        val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 4, 5, 6)
        var grant = true
        val sources = mapOf(first to png, second to jpeg)
        val open: (Uri) -> java.io.InputStream = { uri ->
            assertNotEquals(android.os.Looper.getMainLooper(), android.os.Looper.myLooper())
            if (!grant) throw SecurityException("synthetic grant revoked")
            ByteArrayInputStream(sources.getValue(uri.toString()))
        }
        val copies = requireNotNull(stageCameraGalleryCopies(context, listOf(first, second, first), open))
        val images = File(context.filesDir, "product-camera-drafts")
        val journalDirectory = File.createTempFile("gallery-journal-", ".tmp", context.noBackupFilesDir)
            .apply { delete(); mkdirs() }
        val journal = File(journalDirectory, "journal.json")
        val pending = File.createTempFile("capture_", ".jpg", images)
        try {
            assertEquals(listOf(first, second), copies.uriMap.keys.toList())
            val baseline = PhotoReference("a".repeat(64), 3)
            val draft = ProductPhotoDraft(listOf(baseline), listOf(DraftPhoto(uri = second),
                DraftPhoto(reference = baseline), DraftPhoto(uri = first)))
            val form = CameraFormState(CatalogDraft(title = "Unsaved").encode(), "1", "2", "3", null,
                false, false, emptyMap(), emptySet(), listOf(first, second), false, draft).withGalleryCopies(copies.uriMap)
            val original = CameraRecoveryStore(journal, images, "before", "${context.packageName}.fileprovider")
            assertTrue(original.write(CameraRecoveryDraft("workspace", ProductFormMode.Edit, "product", null,
                null, form, pending.name, 0, 1L, original.process)))
            grant = false
            assertTrue(runCatching { open(Uri.parse(first)) }.exceptionOrNull() is SecurityException)
            val restarted = CameraRecoveryStore(journal, images, "after", "${context.packageName}.fileprovider")
            val restored = requireNotNull(restarted.forRestart("workspace", 2L))
            assertEquals(listOf(copies.uriMap[first], copies.uriMap[second]), restored.form.photoUris)
            assertEquals(0, restored.replacing)
            assertEquals(listOf(DraftPhoto(uri = copies.uriMap[second]), DraftPhoto(reference = baseline),
                DraftPhoto(uri = copies.uriMap[first])), restored.form.editDraft!!.items)
            assertEquals(listOf(baseline), restored.form.editDraft.original)
            for ((original, owned) in copies.uriMap) {
                val actual = requireNotNull(context.contentResolver.openInputStream(Uri.parse(owned))).use { it.readBytes() }
                assertArrayEquals(sources.getValue(original), actual)
                assertTrue(Uri.parse(owned).lastPathSegment!!.endsWith(".img"))
            }
            restarted.discard()
            assertFalse(pending.exists())
            assertTrue(copies.files.none(File::exists))
        } finally {
            copies.uriMap.values.forEach { deleteSavedCameraDraft(context, Uri.parse(it)) }
            pending.delete()
            journalDirectory.deleteRecursively()
        }
        assertTrue(copies.files.none(File::exists))
    }

    @Test fun cancellingCopyRemovesPartialFiles() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val folder = File(context.filesDir, "product-camera-drafts").apply { mkdirs() }
        val before = folder.listFiles().orEmpty().map { it.path }.toSet()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val first = "content://synthetic-gallery/cancel"
        val job = launch(Dispatchers.Default) {
            stageCameraGalleryCopies(context, listOf(first)) {
                object : java.io.InputStream() {
                    override fun read(): Int = -1
                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                        entered.countDown()
                        check(release.await(5, TimeUnit.SECONDS))
                        buffer[offset] = 1
                        return 1
                    }
                }
            }
        }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            job.cancel()
            release.countDown()
            job.cancelAndJoin()
            assertEquals(before, folder.listFiles().orEmpty().map { it.path }.toSet())
        } finally { release.countDown(); job.cancelAndJoin() }
    }

    @Test fun failedCopyKeepsOriginalGrantsAndRemovesOnlyNewDraftFiles() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val folder = File(context.filesDir, "product-camera-drafts").apply { mkdirs() }
        val existing = File.createTempFile("capture_", ".jpg", folder).apply { writeText("existing") }
        val existingPaths = folder.listFiles().orEmpty().map { it.path }.toSet()
        try {
            val first = "content://synthetic-gallery/one"
            val failure = "content://synthetic-gallery/denied"
            val result = stageCameraGalleryCopies(context, listOf(first, failure)) { uri ->
                if (uri.toString() == failure) throw SecurityException("synthetic revoked")
                ByteArrayInputStream(byteArrayOf(1, 2, 3))
            }
            assertNull(result)
            assertEquals(existingPaths, folder.listFiles().orEmpty().map { it.path }.toSet())
            assertEquals("existing", existing.readText())
            val tooLarge = object : java.io.InputStream() {
                var remaining = MAX_PHOTO_BYTES + 1
                override fun read(): Int = if (remaining-- > 0) 1 else -1
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (remaining <= 0) return -1
                    val count = minOf(remaining, length.toLong()).toInt()
                    buffer.fill(1, offset, offset + count)
                    remaining -= count
                    return count
                }
            }
            assertNull(stageCameraGalleryCopies(context, listOf(first)) { tooLarge })
            assertEquals(existingPaths, folder.listFiles().orEmpty().map { it.path }.toSet())
        } finally { existing.delete() }
    }
}
