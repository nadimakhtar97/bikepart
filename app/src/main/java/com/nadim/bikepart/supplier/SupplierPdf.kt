package com.nadim.bikepart.supplier

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.StaticLayout
import android.text.TextPaint
import java.io.OutputStream
import java.time.format.DateTimeFormatter
import java.util.Locale

internal const val MAX_REQUEST_PAGES = 100
private const val BODY = 576
private const val INK = 0xFF172237.toInt()
private const val BLUE = 0xFF315DA8.toInt()
private const val MUTED = 0xFF46566C.toInt()

private fun paint(size: Int, bold: Boolean = false, tint: Int = INK) =
    TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size.toFloat()
        color = tint
        typeface = Typeface.create(Typeface.SANS_SERIF, if (bold) Typeface.BOLD else Typeface.NORMAL)
    }

internal data class PreviewLine(val number: Int, val text: String, val pieces: Int?)

internal data class PdfPreview(val date: String, val pages: List<List<PreviewLine>>)

private data class Fragment(
    val number: Int, val pieces: Int?, val layout: StaticLayout,
    val text: String, val top: Int, val bottom: Int, val first: Boolean, val last: Boolean,
)

private fun layout(text: String, style: TextPaint) =
    StaticLayout.Builder.obtain(text, 0, text.length, style, 340).setIncludePad(false).build()

// Measure before opening a document so each footer has the final page count.
private fun paginate(request: SupplierRequest, checkActive: () -> Unit): List<List<Fragment>> {
    require(request.lines.isNotEmpty())
    val pages = mutableListOf(mutableListOf<Fragment>())
    var remaining = BODY
    fun nextPage() {
        require(pages.size < MAX_REQUEST_PAGES)
        pages.add(mutableListOf())
        remaining = BODY
    }
    val title = paint(13, true)
    val detail = paint(12, tint = MUTED)
    request.lines.forEachIndexed { index, row ->
        checkActive()
        require(row.title.isNotBlank() && row.pieces > 0)
        require(row.title.length <= 100_000 && row.fitment.length <= 100_000)
        val blocks = listOfNotNull(layout(row.title, title), row.fitment.takeIf { it.isNotBlank() }?.let { layout(it, detail) })
        val height = blocks.sumOf { it.height } + 24
        if (height > remaining && remaining < BODY) nextPage()
        var first = true
        for (block in blocks) {
            var start = 0
            while (start < block.lineCount) {
                val top = block.getLineTop(start)
                var end = start
                while (end < block.lineCount && block.getLineBottom(end) - top + 24 <= remaining) end++
                if (end == start) {
                    check(remaining < BODY)
                    nextPage()
                    continue
                }
                val last = block === blocks.last() && end == block.lineCount
                val bottom = block.getLineBottom(end - 1)
                val text = block.text.substring(block.getLineStart(start), block.getLineEnd(end - 1))
                pages.last().add(Fragment(index + 1, row.pieces.takeIf { first }, block, text, top, bottom, first, last))
                remaining -= bottom - top + (if (first) 10 else 0) + (if (last) 14 else 0)
                first = false
                start = end
                if (start < block.lineCount) nextPage()
            }
        }
    }
    return pages
}

private fun Canvas.label(text: String, x: Int, y: Int, style: TextPaint, right: Boolean = false) {
    drawText(text, x.toFloat() - if (right) style.measureText(text) else 0f, y.toFloat(), style)
}

/** Return the same page slices we draw, without retaining layouts or remeasuring catalog text. */
internal fun writeSupplierPdf(request: SupplierRequest, output: OutputStream, checkActive: () -> Unit = {}): PdfPreview {
    val pages = paginate(request, checkActive)
    val date = request.date.format(DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH))
    val caption = paint(10, true, android.graphics.Color.WHITE)
    val rule = paint(1, tint = 0xFFCDD6E3.toInt())
    val document = PdfDocument()
    try {
        pages.forEachIndexed { index, fragments ->
            checkActive()
            val page = document.startPage(PdfDocument.PageInfo.Builder(595, 842, index + 1).create())
            try {
                with(page.canvas) {
                    label("REQUEST FOR QUOTE", 40, 54, paint(11, true, BLUE))
                    label(date, 555, 54, paint(11, tint = MUTED), true)
                    label("Motorcycle parts", 40, 98, paint(28, true))
                    label("Please confirm availability, unit price and delivery time.", 40, 125, paint(13))
                    drawRoundRect(40f, 151f, 555f, 185f, 4f, 4f, paint(1))
                    label("LINE", 52, 173, caption)
                    label("PART  /  FITMENT", 106, 173, caption)
                    label("PIECES", 540, 173, caption, true)
                    var y = 185
                    for (part in fragments) {
                        if (part.first || y == 185) {
                            label(part.number.toString().padStart(2, '0'), 52, y + 23, paint(12, tint = MUTED))
                            part.pieces?.let {
                                label(it.toString(), 540, y + 24, paint(if (it >= 1000000000) 14 else 16, true), true)
                            }
                            if (part.first) y += 10
                        }
                        val h = part.bottom - part.top
                        save()
                        clipRect(106, y, 446, y + h)
                        translate(106f, (y - part.top).toFloat())
                        part.layout.draw(this)
                        restore()
                        y += h
                        if (part.last) {
                            y += 14
                            drawLine(40f, y.toFloat(), 555f, y.toFloat(), rule)
                        }
                    }
                    drawRect(40f, 776f, 555f, 778f, paint(1, tint = BLUE))
                    val parts = if (request.lines.size == 1) "1 part" else "${request.lines.size} parts"
                    val pieces = if (request.total == 1L) "1 piece" else "${request.total} pieces"
                    label("Full request   /   $parts   ·   $pieces", 40, 802, paint(11, true))
                    label("Page ${index + 1} of ${pages.size}", 555, 802, paint(11, tint = MUTED), true)
                }
            } finally {
                document.finishPage(page)
            }
        }
        document.writeTo(output)
    } finally {
        document.close()
    }
    return PdfPreview(date, pages.map { fragments ->
        fragments.groupBy { it.number }.map { (number, blocks) ->
            PreviewLine(number, blocks.joinToString(". ") { it.text }, blocks.first().pieces)
        }
    })
}
