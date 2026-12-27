package com.nadim.bikepart.receipt

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import java.io.File
import java.util.concurrent.TimeUnit

internal const val RECEIPT_WIDTH = 720
internal const val RECEIPT_MAX_HEIGHT = 4096
private const val MARGIN = 48
private const val GAP = 12
private const val IMAGE_DIRECTORY = "receipt_shares"
private const val FILE_PREFIX = "receipt_"
private val WHATSAPP_PACKAGES = listOf("com.whatsapp", "com.whatsapp.w4b")

internal class ReceiptImageAttachment(val uri: Uri, private val file: File) {
    fun delete() { file.delete() }
}

/** Native receipt image, not a screenshot: measured wrapping and allocation bounds protect low-memory
 * devices. A receipt too large for one legible image is not silently truncated.
 */
internal fun createReceiptImage(context: Context, document: ReceiptShareDocument): ReceiptImageAttachment? {
    if (document.rows.size > 410 || document.rows.sumOf { it.length.toLong() } > 12_000L) return null
    var height = MARGIN * 2L
    val layouts = mutableListOf<StaticLayout>()
    for ((index, row) in document.rows.withIndex()) {
        val emphasized = index <= 1 || row.startsWith("Total:")
        val paint = TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = if (index == 0) 34f else if (emphasized) 30f else 26f
            typeface = Typeface.create(Typeface.SANS_SERIF, if (emphasized) Typeface.BOLD else Typeface.NORMAL)
        }
        val layout = StaticLayout.Builder.obtain(row, 0, row.length, paint, RECEIPT_WIDTH - MARGIN * 2)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(true)
            .build()
        height += layout.height + GAP
        if (height > RECEIPT_MAX_HEIGHT) return null
        layouts += layout
    }
    val directory = File(context.cacheDir, IMAGE_DIRECTORY)
    if (!directory.isDirectory && !directory.mkdirs()) return null
    val cutoff = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(24)
    directory.listFiles()?.filter { it.isFile && it.name.startsWith(FILE_PREFIX) && it.lastModified() < cutoff }?.forEach { it.delete() }
    val file = try { File.createTempFile(FILE_PREFIX, ".png", directory) } catch (_: Exception) { return null }
    var bitmap: Bitmap? = null
    try {
        val rendered = Bitmap.createBitmap(RECEIPT_WIDTH, height.toInt(), Bitmap.Config.ARGB_8888)
        bitmap = rendered
        val canvas = Canvas(rendered)
        canvas.drawColor(Color.WHITE)
        var y = MARGIN.toFloat()
        for (layout in layouts) {
            canvas.save()
            canvas.translate(MARGIN.toFloat(), y)
            layout.draw(canvas)
            canvas.restore()
            y += layout.height + GAP
        }
        file.outputStream().use { check(rendered.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        return ReceiptImageAttachment(FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file), file)
    } catch (_: Exception) {
        file.delete()
        return null
    } catch (_: OutOfMemoryError) {
        file.delete()
        return null
    } finally {
        bitmap?.recycle()
    }
}

internal fun whatsappTextIntent(request: ReceiptTextRequest, packageName: String): Intent {
    require(packageName in WHATSAPP_PACKAGES)
    require(request.recipient.matches(Regex("[1-9][0-9]{7,14}")))
    val uri = Uri.Builder().scheme("https").authority("wa.me")
        .appendPath(request.recipient).appendQueryParameter("text", request.message).build()
    return Intent(Intent.ACTION_VIEW, uri).setPackage(packageName)
}

internal fun receiptImageIntent(uri: Uri, packageName: String? = null): Intent {
    require(uri.scheme == "content")
    require(packageName == null || packageName in WHATSAPP_PACKAGES)
    return Intent(Intent.ACTION_SEND).apply {
        type = "image/png"
        if (packageName != null) setPackage(packageName)
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri("receipt image", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

/** Never start a browser or generic share target for a customer automatically. The injected
 * launch boundary keeps tests synthetic; app-specific intents hand off to the human Send step.
 */
internal class AndroidReceiptShareLauncher(
    private val context: Context,
    private val canStart: (Intent) -> Boolean = { it.resolveActivity(context.packageManager) != null },
    private val start: (Intent) -> Unit = { context.startActivity(it) },
) {
    fun openText(request: ReceiptTextRequest): Boolean =
        WHATSAPP_PACKAGES.any { pkg -> startIfAvailable(whatsappTextIntent(request, pkg)) }

    fun openWhatsAppImage(uri: Uri): Boolean {
        val candidates = WHATSAPP_PACKAGES.map { receiptImageIntent(uri, it) }
            .filter { intent -> runCatching { canStart(intent) }.getOrDefault(false) }
        return when (candidates.size) {
            0 -> false
            1 -> launch(candidates.first())
            else -> launch(Intent.createChooser(candidates.first(), context.getString(com.nadim.bikepart.R.string.receipt_choose_whatsapp))
                .putExtra(Intent.EXTRA_INITIAL_INTENTS, candidates.drop(1).toTypedArray())
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }
    }

    /** Call only from a separate explicit user action after explaining WhatsApp is unavailable. */
    fun openOtherImageChooser(uri: Uri, title: String): Boolean =
        launch(Intent.createChooser(receiptImageIntent(uri), title).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))

    private fun startIfAvailable(intent: Intent): Boolean =
        runCatching { canStart(intent) && launch(intent) }.getOrDefault(false)

    private fun launch(intent: Intent): Boolean =
        runCatching { start(intent); true }.getOrDefault(false)
}
