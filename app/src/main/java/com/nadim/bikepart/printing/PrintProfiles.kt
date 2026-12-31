package com.nadim.bikepart.printing

import com.nadim.bikepart.shop.LabelMedia

internal data class PrinterProfile(
    val id: String, val revision: Int, val model: String, val protocol: String, val transport: String,
    val dpi: Int, val dotsPerMm: Int, val maxWidthDots: Int, val maxHeightDots: Int,
    val direction: Int, val referenceX: Int, val referenceY: Int,
)

internal data class LabelProfile(
    val id: String, val revision: Int, val widthMm: Int, val heightMm: Int,
    val templateRevision: Int, val defaultCopies: Long = 1,
)

internal data class LabelGeometry(val width: Int, val height: Int) {
    val rowBytes = width / 8
}

/** Only reviewed pairs enter rendering. Bounds describe the two existing rolls, not device maxima.
 * Gap, ribbon and sensor calibration remain on the printer. Never infer pitch from rounded DPI. */
internal object PrintProfiles {
    val te244 = PrinterProfile("te244-usb-tspl", 1, "TE244", "TSPL", "USB", 203, 8, 560, 320, 1, 0, 0)
    private val packageLabel = LabelProfile("package", 1, 50, 30, 1)
    private val sharedBin = LabelProfile("shared-bin", 1, 70, 40, 1)

    /** Explicit mapping preserves Room and portable archive enum names across template changes. */
    fun label(media: LabelMedia) = when (media) {
        LabelMedia.Package -> packageLabel
        LabelMedia.SharedBin -> sharedBin
    }

    fun geometry(media: LabelMedia) = resolve(te244, label(media))

    fun resolve(printer: PrinterProfile, label: LabelProfile): LabelGeometry {
        require(printer == te244 && (label == packageLabel || label == sharedBin))
        val width = Math.multiplyExact(label.widthMm, printer.dotsPerMm)
        val height = Math.multiplyExact(label.heightMm, printer.dotsPerMm)
        require(width in 1..printer.maxWidthDots && width % 8 == 0 && height in 1..printer.maxHeightDots)
        return LabelGeometry(width, height)
    }

    /** Threshold exactly as the original TSPL encoder, including antialiased text edges. */
    fun monochrome(color: Int): Int {
        val luminance = (color shr 16 and 255) * 299 + (color shr 8 and 255) * 587 + (color and 255) * 114
        return if (luminance < 128000) 0xff000000.toInt() else -1
    }
}

internal const val MAX_LABEL_COPIES = 100L
internal fun validLabelCopies(count: Long) = count in 1..MAX_LABEL_COPIES
