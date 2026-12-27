package com.nadim.bikepart.shop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import com.nadim.bikepart.R
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal const val MAX_MANAGED_PHOTO_BYTES = 500_000
private const val MAX_MANAGED_PHOTO_EDGE = 1600
private const val MIN_MANAGED_PHOTO_EDGE = 320
private const val MAX_SOURCE_PIXELS = 100_000_000L

/** Canonical local import for the future managed-photo protocol. Source bytes
 * stream to a private temporary file; ImageDecoder samples to the bounded target
 * and applies orientation, never requesting a camera-resolution bitmap. JPEG
 * contains pixels only. Do not use for cached downloads, moves or backups:
 * those must retain the exact existing reference bytes.
 */
internal class ManagedPhotoEncoder(private val context: Context) {
    suspend fun encode(source: PhotoChange.Import): ByteArray = withContext(Dispatchers.IO) {
        val temporary = File.createTempFile("managed-photo-", ".source", context.cacheDir)
        try {
            var length = 0L
            source.open().use { input ->
                temporary.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (count == 0) invalid()
                        length += count
                        if (length > MAX_PHOTO_BYTES) {
                            throw ShopValidation(ProductField.Photo, context.getString(R.string.choose_a_photo_no_larger_than))
                        }
                        output.write(buffer, 0, count)
                    }
                }
            }
            if (length == 0L) invalid()
            currentCoroutineContext().ensureActive()
            val decoded = try {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(temporary)) { decoder, info, _ ->
                    val width = info.size.width
                    val height = info.size.height
                    if (info.isAnimated || width <= 0 || height <= 0 || width.toLong() * height > MAX_SOURCE_PIXELS) invalid()
                    val (targetWidth, targetHeight) = fit(width, height, MAX_MANAGED_PHOTO_EDGE)
                    decoder.setTargetSize(targetWidth, targetHeight)
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                    decoder.setOnPartialImageListener { false }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (validation: ShopValidation) {
                throw validation
            } catch (_: Exception) {
                invalid()
            }
            // JPEG has no alpha; flatten transparent selections against white,
            // not black. At most two already bounded bitmaps coexist briefly.
            var bitmap = decoded
            try {
                if (bitmap.hasAlpha()) {
                    val opaque = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
                    try {
                        Canvas(opaque).apply {
                            drawColor(Color.WHITE)
                            drawBitmap(bitmap, 0f, 0f, null)
                        }
                        opaque.setHasAlpha(false)
                    } catch (failure: Throwable) {
                        opaque.recycle()
                        throw failure
                    }
                    bitmap.recycle()
                    bitmap = opaque
                }
                while (true) {
                    for (quality in intArrayOf(90, 82, 74, 65, 55, 45)) {
                        currentCoroutineContext().ensureActive()
                        val output = BoundedJpegOutput()
                        val ok = try {
                            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)
                        } catch (_: IOException) {
                            false
                        }
                        if (ok && !output.overflow && output.size > 0) return@withContext stripEncoderMetadata(output.bytes())
                        if (!output.overflow) invalid()
                    }
                    val edge = maxOf(bitmap.width, bitmap.height)
                    if (edge <= MIN_MANAGED_PHOTO_EDGE) {
                        throw ShopValidation(ProductField.Photo, context.getString(R.string.managed_photo_cannot_fit))
                    }
                    val (width, height) = fit(bitmap.width, bitmap.height, maxOf(MIN_MANAGED_PHOTO_EDGE, edge * 3 / 4))
                    val smaller = Bitmap.createScaledBitmap(bitmap, width, height, true)
                    if (smaller !== bitmap) {
                        bitmap.recycle()
                        bitmap = smaller
                    }
                }
            } finally {
                bitmap.recycle()
            }
            error("unreachable")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (validation: ShopValidation) {
            throw validation
        } catch (_: IOException) {
            invalid()
        } finally {
            temporary.delete()
        }
    }

    /** Android's JPEG encoder may write an ICC APP2 segment even for sRGB
     * pixels. The decoder above converts to sRGB; remove application/comment
     * segments before hashing, preserving quantization, Huffman and scan bytes.
     * This is metadata trimming, not another re-encode.
     */
    private fun stripEncoderMetadata(bytes: ByteArray): ByteArray {
        fun value(index: Int) = bytes[index].toInt() and 0xff
        if (bytes.size < 4 || value(0) != 0xff || value(1) != 0xd8 ||
            value(bytes.size - 2) != 0xff || value(bytes.size - 1) != 0xd9) invalid()
        val canonical = ByteArrayOutputStream(bytes.size)
        canonical.write(bytes, 0, 2)
        var index = 2
        while (index < bytes.size) {
            val start = index
            if (value(index++) != 0xff) invalid()
            while (index < bytes.size && value(index) == 0xff) index++
            if (index + 2 >= bytes.size) invalid()
            val marker = value(index++)
            val length = (value(index) shl 8) or value(index + 1)
            val end = index + length
            if (length < 2 || end > bytes.size) invalid()
            if (marker == 0xda) {
                canonical.write(bytes, start, bytes.size - start)
                return canonical.toByteArray()
            }
            val jfif = marker == 0xe0 && length == 16 &&
                bytes.copyOfRange(index + 2, index + 7).contentEquals(byteArrayOf(74, 70, 73, 70, 0)) &&
                value(index + 14) == 0 && value(index + 15) == 0
            if (jfif || (marker !in 0xe0..0xef && marker != 0xfe)) {
                canonical.write(bytes, start, end - start)
            }
            index = end
        }
        invalid()
    }

    private fun invalid(): Nothing =
        throw ShopValidation(ProductField.Photo, context.getString(R.string.managed_photo_invalid))

    private fun fit(width: Int, height: Int, maxEdge: Int): Pair<Int, Int> {
        val edge = maxOf(width, height)
        if (edge <= maxEdge) return width to height
        val ratio = maxEdge.toDouble() / edge
        return maxOf(1, (width * ratio).roundToInt()) to maxOf(1, (height * ratio).roundToInt())
    }
}

private class BoundedJpegOutput : OutputStream() {
    private val output = ByteArrayOutputStream()
    var overflow = false
        private set
    val size: Int get() = output.size()

    override fun write(b: Int) {
        checkCapacity(1)
        output.write(b)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        checkCapacity(len)
        output.write(b, off, len)
    }

    private fun checkCapacity(additional: Int) {
        if (additional > MAX_MANAGED_PHOTO_BYTES - size) {
            overflow = true
            throw IOException("managed-photo-byte-limit")
        }
    }

    fun bytes(): ByteArray = output.toByteArray()
}
