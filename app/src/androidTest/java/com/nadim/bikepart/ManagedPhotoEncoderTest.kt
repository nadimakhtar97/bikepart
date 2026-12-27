package com.nadim.bikepart

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nadim.bikepart.shop.ManagedPhotoEncoder
import com.nadim.bikepart.shop.PhotoChange
import com.nadim.bikepart.shop.ShopValidation
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ManagedPhotoEncoderTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val encoder = ManagedPhotoEncoder(context)

    @Test fun detailedImageIsBoundedAndKeepsAspect() = runBlocking {
        val width = 2400
        val height = 1200
        val random = Random(1234)
        val pixels = IntArray(width * height) { Color.rgb(random.nextInt(256), random.nextInt(256), random.nextInt(256)) }
        val source = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        val jpeg = try {
            ByteArrayOutputStream().use { out -> assertTrue(source.compress(Bitmap.CompressFormat.JPEG, 100, out)); out.toByteArray() }
        } finally { source.recycle() }
        val canonical = encoder.encode(PhotoChange.Import { jpeg.inputStream() })
        assertTrue(canonical.size in 1..500_000)
        val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(canonical, 0, canonical.size, info)
        assertTrue(info.outWidth in 1..1600)
        assertTrue(info.outHeight in 1..1600)
        assertEquals(2.0, info.outWidth.toDouble() / info.outHeight, 0.02)
        assertEquals("image/jpeg", info.outMimeType)
    }

    @Test fun originalOrientationBecomesPixelsAndExifIsNotCopied() = runBlocking {
        val file = File.createTempFile("encoder-orientation-", ".jpg", context.cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.RED)
                file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            } finally { bitmap.recycle() }
            ExifInterface(file.absolutePath).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                setAttribute(ExifInterface.TAG_ARTIST, "synthetic metadata")
                saveAttributes()
            }
            val canonical = encoder.encode(PhotoChange.Import { file.inputStream() })
            val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(canonical, 0, canonical.size, info)
            assertEquals(200, info.outWidth)
            assertEquals(400, info.outHeight)
            val exif = ExifInterface(canonical.inputStream())
            assertNull(exif.getAttribute(ExifInterface.TAG_ARTIST))
            assertTrue(exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)
                in setOf(ExifInterface.ORIENTATION_UNDEFINED, ExifInterface.ORIENTATION_NORMAL))
        } finally { file.delete() }
    }

    @Test fun invalidAndOversizedSourceFailAndTemporaryFilesAreRemoved() = runBlocking {
        val before = context.cacheDir.listFiles().orEmpty().filter { it.name.startsWith("managed-photo-") }.map { it.name }.toSet()
        for (source in listOf(ByteArray(0), byteArrayOf(1, 2, 3), ByteArray(20 * 1024 * 1024 + 1))) {
            val failure = runCatching { encoder.encode(PhotoChange.Import { source.inputStream() }) }.exceptionOrNull()
            assertTrue(failure is ShopValidation)
        }
        val after = context.cacheDir.listFiles().orEmpty().filter { it.name.startsWith("managed-photo-") }.map { it.name }.toSet()
        assertEquals(before, after)
    }
}
