package com.nadim.bikepart

import android.graphics.Bitmap
import android.os.Debug
import android.util.Log
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.filters.LargeTest
import com.nadim.bikepart.shop.MAX_PHOTO_BYTES
import com.nadim.bikepart.ui.components.ProductPhoto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Reproducible opt-in, synthetic preview workload; run on a disposable AVD. */
@LargeTest
class ProductPhotoPreviewMemoryTest {
    @get:Rule val compose = createComposeRule()

    @Test fun repeatedOwnedDraftThumbnailsPreserveBytesAndReportMemory() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val directory = File(context.filesDir, "product-camera-drafts").apply { mkdirs() }
        val files = List(3) { File.createTempFile("capture_preview_memory_", ".jpg", directory) }
        val loaded = AtomicInteger()
        val round = mutableIntStateOf(-1)
        try {
            // Deterministic 9 MP noise JPEG (synthetic image; no gallery/customer data).
            val bitmap = Bitmap.createBitmap(3072, 3072, Bitmap.Config.ARGB_8888)
            try {
                val row = IntArray(bitmap.width)
                var random = 0x12345678
                for (y in 0 until bitmap.height) {
                    for (x in row.indices) {
                        random = random xor (random shl 13)
                        random = random xor (random ushr 17)
                        random = random xor (random shl 5)
                        row[x] = random or 0xff000000.toInt()
                    }
                    bitmap.setPixels(row, 0, row.size, 0, y, row.size, 1)
                }
                files.first().outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 97, it)) }
            } finally { bitmap.recycle() }
            files.drop(1).forEach { files.first().copyTo(it, overwrite = true) }
            assertTrue(files.first().length() in 2L * 1024 * 1024..MAX_PHOTO_BYTES)
            val beforeHashes = files.map(::sha256)
            val uris = files.map { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", it).toString() }
            compose.setContent {
                if (round.intValue >= 0) key(round.intValue) {
                    Row {
                        uris.forEach { uri ->
                            ProductPhoto(
                                reference = null, load = { error("must not use stored photo loader") },
                                modifier = Modifier.size(104.dp), selectedUri = uri,
                                onImageSize = { width, height ->
                                    assertEquals(512, width)
                                    assertEquals(512, height)
                                    loaded.incrementAndGet()
                                },
                            )
                        }
                    }
                }
            }
            fun show(index: Int) {
                compose.runOnIdle { loaded.set(0); round.intValue = index }
                compose.waitUntil(20_000) { loaded.get() == 3 }
                compose.waitForIdle()
            }
            fun hide() {
                compose.runOnIdle { round.intValue = -1 }
                compose.waitForIdle()
            }
            // Warm up the same decoder and Compose path; force GC only outside measurement.
            show(0)
            hide()
            System.gc()
            Thread.sleep(500)
            val before = MemorySample.read()
            val allocatedBefore = artBytesAllocated()
            val running = AtomicBoolean(true)
            val samples = mutableListOf<MemorySample>()
            val sampler = Thread {
                while (running.get()) {
                    samples += MemorySample.read()
                    Thread.sleep(40)
                }
            }.apply { start() }
            val elapsed = android.os.SystemClock.elapsedRealtime()
            var settled = before
            try {
                repeat(4) {
                    show(it + 1)
                    Thread.sleep(250)
                    settled = MemorySample.read()
                    if (it != 3) hide()
                }
            } finally {
                running.set(false)
                sampler.join()
            }
            val allocatedDelta = artBytesAllocated() - allocatedBefore
            val duration = android.os.SystemClock.elapsedRealtime() - elapsed
            assertTrue("ART allocation counter unavailable", allocatedBefore >= 0 && allocatedDelta >= 0)
            assertTrue("No memory samples", samples.isNotEmpty())
            Log.i(TAG, "inputBytes=${files.first().length()} rounds=4 thumbnails=12 samples=${samples.size} durationMs=$duration artAllocatedBytes=$allocatedDelta")
            Log.i(TAG, "baseline=$before settled=$settled peak=${MemorySample.peak(samples + settled)}")
            assertEquals(beforeHashes, files.map(::sha256))
            hide()
        } finally { files.forEach { it.delete() } }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { stream ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun artBytesAllocated() = Debug.getRuntimeStat("art.gc.bytes-allocated")?.toLongOrNull() ?: -1L

    private data class MemorySample(
        val pssKiB: Long, val rssKiB: Long, val javaUseKiB: Long,
        val nativeAllocatedKiB: Long, val graphicsKiB: Long, val swapPssKiB: Long,
    ) {
        companion object {
            fun read(): MemorySample {
                val info = Debug.MemoryInfo().also(Debug::getMemoryInfo)
                val rss = File("/proc/self/status").useLines { lines ->
                    lines.firstOrNull { it.startsWith("VmRSS:") }?.trim()?.split(Regex("\\s+"))?.getOrNull(1)?.toLongOrNull() ?: -1L
                }
                val java = Runtime.getRuntime().let { (it.totalMemory() - it.freeMemory()) / 1024 }
                return MemorySample(info.totalPss.toLong(), rss, java, Debug.getNativeHeapAllocatedSize() / 1024,
                    info.getMemoryStat("summary.graphics")?.toLongOrNull() ?: -1L,
                    info.getMemoryStat("summary.total-swap")?.toLongOrNull() ?: -1L)
            }
            fun peak(samples: List<MemorySample>) = MemorySample(
                samples.maxOf { it.pssKiB }, samples.maxOf { it.rssKiB }, samples.maxOf { it.javaUseKiB },
                samples.maxOf { it.nativeAllocatedKiB }, samples.maxOf { it.graphicsKiB }, samples.maxOf { it.swapPssKiB },
            )
        }
    }

    companion object { private const val TAG = "BikePartPreviewMemory" }
}
