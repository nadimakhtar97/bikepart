package com.nadim.bikepart.ui.labels

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import com.nadim.bikepart.printing.PrinterSession
import com.nadim.bikepart.ui.components.ShopGroup
import com.nadim.bikepart.ui.components.ShopListRow
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withTranslation
import com.nadim.bikepart.R
import com.nadim.bikepart.printing.PrintProfiles
import com.nadim.bikepart.ShopError
import com.nadim.bikepart.shop.ItemQr
import com.nadim.bikepart.shop.LabelContent
import com.nadim.bikepart.shop.LabelMedia
import com.nadim.bikepart.shop.LabelQr
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.ProductField
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.ShopValidation
import com.nadim.bikepart.shop.labelContent
import com.nadim.bikepart.shop.parseLabelCopies
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopTextField
import com.nadim.bikepart.ui.theme.ShopSpacing

/** The preview and USB encoder share this monochrome raster at eight dots per mm. */
internal fun renderProductLabel(content: LabelContent, payload: String, media: LabelMedia, fits: String?): Bitmap {
    val (width, height) = PrintProfiles.geometry(media)
    val bitmap = createBitmap(width, height)
    val canvas = Canvas(bitmap)
    canvas.drawColor(Color.WHITE)
    val qr = LabelQr.modules(payload)
    val module = (height - 16) / qr.height
    require(module >= 4 && qr.width == qr.height)
    val qrSize = qr.width * module
    val top = (height - qrSize) / 2
    val qrLeft = width - 8 - qrSize
    val ink = Paint().apply { color = Color.BLACK }
    for (y in 0 until qr.height) for (x in 0 until qr.width) if (qr[x, y]) {
        canvas.drawRect((qrLeft + x * module).toFloat(), (top + y * module).toFloat(),
            (qrLeft + (x + 1) * module).toFloat(), (top + (y + 1) * module).toFloat(), ink)
    }
    val large = media == LabelMedia.SharedBin
    val textWidth = qrLeft - 20
    fun layout(value: String, size: Float, bold: Boolean, lines: Int = 1): StaticLayout {
        val text = value.replace(Regex("\\s+"), " ").trim()
        val paint = TextPaint().apply {
            color = Color.BLACK
            textSize = size
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, textWidth)
            .setIncludePad(false).setMaxLines(lines).setEllipsize(TextUtils.TruncateAt.END).build()
    }
    val title = layout(content.title, if (large) 32f else 26f, true, 3)
    val size = if (large) 24f else 20f
    val details = listOfNotNull(
        content.category?.let { layout(it, size, true) },
        content.brand?.let { layout(it, size, false) },
        content.detail?.takeIf { large || fits == null }?.let { layout(it, size, false) },
        fits?.let { layout(it, size, false, if (large) 2 else 1) },
    ).toMutableList()
    fun blockHeight() = title.height + 20 + details.sumOf { it.height + 4 }
    while (details.isNotEmpty() && blockHeight() > height - 24) {
        // Keep fitment ahead of the optional description if font fallback consumes extra space.
        details.removeAt(if (fits != null && details.size > 1) details.lastIndex - 1 else details.lastIndex)
    }
    canvas.withTranslation(12f, ((height - blockHeight()) / 2).coerceAtLeast(8).toFloat()) {
        clipRect(0, 0, textWidth, height)
        title.draw(this)
        translate(0f, title.height + 10f)
        if (details.isNotEmpty()) drawRect(0f, 0f, textWidth.toFloat(), 2f, ink)
        translate(0f, 10f)
        for (line in details) {
            line.draw(this)
            translate(0f, line.height + 4f)
        }
    }
    // Freeze the same black and white pixels reviewed on screen and sent to USB.
    val pixels = IntArray(width * height)
    bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
    for (i in pixels.indices) pixels[i] = PrintProfiles.monochrome(pixels[i])
    bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
    return bitmap
}

@Composable
internal fun LabelPreview(shop: ShopSnapshot, product: Product, busy: Boolean, error: ShopError?,
    onChange: () -> Unit,
    usbAccess: (android.content.Context, () -> Boolean) -> com.nadim.bikepart.printing.LabelUsbAccess,
    createPrinter: () -> com.nadim.bikepart.printing.LabelPrinter,
    save: (LabelMedia, String) -> Unit,
    session: PrinterSession? = null,
    onOpenPrinter: () -> Unit = {},
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var mediaName by rememberSaveable(shop.datasetId, product.id) { mutableStateOf(shop.labelPreferences.media.name) }
    var copies by rememberSaveable(shop.datasetId, product.id) { mutableStateOf(shop.labelPreferences.copies.toString()) }
    var reviewing by rememberSaveable(shop.datasetId, product.id) { mutableStateOf(false) }
    var validation by remember { mutableStateOf<String?>(null) }
    val media = LabelMedia.valueOf(mediaName)
    val payload = ItemQr.product(shop.datasetId, product.id)
    val content = remember(shop, product) { shop.labelContent(product) }
    val fits = content.fitment?.let { stringResource(R.string.label_fits, it) }
    val bitmap = remember(content, payload, media, fits) { renderProductLabel(content, payload, media, fits) }
    val preview: @Composable () -> Unit = {
        ShopGroup {
            Text(stringResource(R.string.label_preview_section),
                style = MaterialTheme.typography.titleMedium)
            Image(remember(bitmap) { bitmap.asImageBitmap() },
                contentDescription = stringResource(R.string.product_label_qr, product.title),
                filterQuality = FilterQuality.None,
                modifier = Modifier.fillMaxWidth().aspectRatio(media.widthMm.toFloat() / media.heightMm)
                    .clip(MaterialTheme.shapes.small))
            Text(if (reviewing) stringResource(R.string.copies, stringResource(media.label), copies.toLong())
                else product.title, style = MaterialTheme.typography.bodyMedium)
        }
    }
    fun changed() { reviewing = false; validation = null; onChange() }
    if (reviewing) {
        key(bitmap, copies, media) {
            LabelPrintControls(media, copies.toLong(), product.title, bitmap, usbAccess, createPrinter, session, onOpenPrinter,
                preview, edit = { changed() }, inspected = { copies = ""; changed() })
        }
        return
    }
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(validation, error) {
        if (validation != null || error != null) requester.bringIntoView()
    }
    LabelPage(busy, action = {
        ShopPrimaryButton(stringResource(R.string.label_preview_btn), enabled = !busy) {
            try {
                copies = parseLabelCopies(context, copies).toString()
                reviewing = true
            } catch (e: ShopValidation) { validation = e.message }
        }
    }) {
        ShopGroup(stringResource(R.string.label_media_copies)) {
            Column(Modifier.selectableGroup()) {
                LabelMedia.entries.forEach { option ->
                    val selected = media == option
                    ShopListRow(
                        title = stringResource(option.label),
                        selected = selected,
                        enabled = !busy,
                        role = Role.RadioButton,
                        onClick = { mediaName = option.name; changed() },
                        leading = { RadioButton(selected, onClick = null, enabled = !busy) },
                        wrapText = true,
                        minHeight = ShopSpacing.touchTarget,
                    )
                }
            }
            val count = copies.trim().toLongOrNull()
            val copiesError = validation ?: error?.takeIf { it.field == ProductField.LabelCopies }?.message
            Row(Modifier.fillMaxWidth().bringIntoViewRequester(requester), verticalAlignment = Alignment.CenterVertically) {
                CopyStep("−", R.string.label_decrease, !busy && count != null && count > 1) {
                    copies = (count!! - 1).toString(); changed()
                }
                ShopTextField(copies, { copies = it; changed() }, stringResource(R.string.label_copies_label),
                    modifier = Modifier.weight(1f), enabled = !busy,
                    error = copiesError, supporting = copiesError,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                CopyStep("+", R.string.label_increase, !busy && count != null && count in 0L until com.nadim.bikepart.printing.MAX_LABEL_COPIES) {
                    copies = (count!! + 1).toString(); changed()
                }
            }
            val saved = shop.labelPreferences
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.saved_default_copies, stringResource(saved.media.label), saved.copies),
                    Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyMedium)
                if (saved.media != media || saved.copies != count) {
                    TextButton(enabled = !busy, onClick = { save(media, copies) }, modifier = Modifier.weight(0.8f)) {
                        Text(stringResource(R.string.label_save_preferences))
                    }
                }
            }
        }
        preview()
        ShopListRow(
            title = stringResource(R.string.printer_settings),
            supporting = stringResource(R.string.printer_summary),
            onClick = onOpenPrinter,
            enabled = !busy,
            showChevron = true,
            wrapText = true,
        )
        Text(stringResource(R.string.printer_roll, media.widthMm, media.heightMm))
        Text(stringResource(R.string.label_identify_note), style = MaterialTheme.typography.bodyMedium)

    }
}

@Composable
private fun CopyStep(symbol: String, @androidx.annotation.StringRes description: Int, enabled: Boolean, step: () -> Unit) {
    val label = stringResource(description)
    IconButton(onClick = step, enabled = enabled, modifier = Modifier.size(ShopSpacing.touchTarget)) {
        Text(symbol, Modifier.clearAndSetSemantics { contentDescription = label }, style = MaterialTheme.typography.titleLarge)
    }
}
