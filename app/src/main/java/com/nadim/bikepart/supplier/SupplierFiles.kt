package com.nadim.bikepart.supplier

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val REQUEST_BYTES = 10L * 1024 * 1024
internal const val REQUEST_TTL = 24L * 60 * 60 * 1000
private val writes = Mutex()
// Keep only one timer for this process. A new process clears the previous reader's files.
private val expiry = CoroutineScope(SupervisorJob() + Dispatchers.IO)
private var expiryJob: kotlinx.coroutines.Job? = null
private fun directory(context: Context) = File(context.cacheDir, "supplier_requests")

internal class LimitedOutput(private val out: OutputStream) : OutputStream() {
    var remaining = REQUEST_BYTES
        private set

    override fun write(b: Int) = write(byteArrayOf(b.toByte()))

    override fun write(bytes: ByteArray, offset: Int, count: Int) {
        if (count > remaining) throw IOException("Request size exceeded")
        out.write(bytes, offset, count)
        remaining -= count
    }
}

internal fun pruneRequests(dir: File, now: Long, purge: Boolean = false) {
    val files = dir.listFiles()?.filter { it.isFile && it.name.startsWith("parts-") }.orEmpty()
    var size = 0L
    for (file in files.sortedByDescending { it.lastModified() }) {
        if (purge || now - file.lastModified() !in 0 until REQUEST_TTL ||
            file.length() !in 1..REQUEST_BYTES || size + file.length() > 2 * REQUEST_BYTES
        ) {
            if (!file.delete() && file.exists()) throw IOException("Cannot clear old requests")
        } else size += file.length()
    }
}

private fun scheduleExpiry(dir: File) {
    expiryJob?.cancel()
    expiryJob = expiry.launch {
        while (true) {
            val wait = writes.withLock {
                val now = System.currentTimeMillis()
                val files = dir.listFiles()?.filter { it.isFile && it.name.startsWith("parts-") }.orEmpty()
                val oldest = files.minOfOrNull { it.lastModified() } ?: return@launch
                val remaining = oldest + REQUEST_TTL - now
                if (remaining <= 0) {
                    files.filter { now - it.lastModified() >= REQUEST_TTL }.forEach { it.delete() }
                }
                remaining.coerceAtLeast(1000L)
            }
            delay(wait)
        }
    }
}

internal suspend fun clearSupplierFiles(context: Context) = writes.withLock {
    try {
        pruneRequests(directory(context), System.currentTimeMillis(), purge = true)
    } catch (_: IOException) {
        // A failed cleanup must never block shop access. Creation checks the directory again.
    }
}

internal data class SupplierFile(val file: File, val preview: PdfPreview, val request: SupplierRequest) {
    val pages get() = preview.pages.size

    fun checkAvailable() {
        check(file.isFile && file.length() in 1..REQUEST_BYTES &&
            System.currentTimeMillis() - file.lastModified() in 0 until REQUEST_TTL)
    }

    fun render(index: Int): Bitmap {
        checkAvailable()
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = try { PdfRenderer(descriptor) } catch (error: Throwable) {
            descriptor.close()
            throw error
        }
        renderer.use {
            check(it.pageCount == pages)
            it.openPage(index).use { page ->
                return Bitmap.createBitmap(1190, 1684, Bitmap.Config.ARGB_8888).apply {
                    eraseColor(Color.WHITE)
                    page.render(this, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                }
            }
        }
    }

    fun chooser(context: Context): Intent {
        checkAvailable()
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("PDF", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

internal suspend fun createSupplierFile(context: Context, request: SupplierRequest): SupplierFile = writes.withLock {
    val job = currentCoroutineContext()
    val dir = directory(context)
    check(dir.isDirectory || dir.mkdirs())
    pruneRequests(dir, System.currentTimeMillis())
    val file = File.createTempFile("parts-", ".pdf", dir)
    var success = false
    try {
        val preview = file.outputStream().buffered().use {
            writeSupplierPdf(request, LimitedOutput(it)) { job.ensureActive() }
        }
        job.ensureActive()
        val pdf = SupplierFile(file, preview, request)
        pdf.checkAvailable()
        scheduleExpiry(dir)
        success = true
        pdf
    } finally {
        if (!success) file.delete()
    }
}
