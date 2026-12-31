package com.nadim.bikepart

import com.nadim.bikepart.printing.*
import com.nadim.bikepart.shop.LabelMedia
import org.junit.Assert.*
import org.junit.Test

class PrintProfilesTest {
    @Test fun bothRollsPreserveEveryCommandAndThresholdBit() {
        for ((media, size, row) in listOf(
            Triple(LabelMedia.Package, "50 mm,30 mm", "50,240"),
            Triple(LabelMedia.SharedBin, "70 mm,40 mm", "70,320"),
        )) {
            val layout = PrintProfiles.resolve(PrintProfiles.te244, PrintProfiles.label(media))
            val count = if (media == LabelMedia.Package) 12000 else 22400
            val pattern = intArrayOf(0, 0xffffff, 0x808080, 0x7f7f7f, 0xff0000, 0x00ff00, 0x0000ff, 0xffffff)
            val pixels = IntArray(count * 8) { pattern[it % 8] }
            val header = "SIZE $size\r\nDIRECTION 1\r\nREFERENCE 0,0\r\nCLS\r\nBITMAP 0,0,$row,0,"
            val expected = header.toByteArray() + ByteArray(count) { 0x65 } + "\r\nPRINT 1,1\r\n".toByteArray()
            assertArrayEquals(expected, TsplLabel.encode(media, pixels))
            assertEquals(count, layout.rowBytes * layout.height)
            assertThrows(IllegalArgumentException::class.java) { TsplLabel.encode(media, IntArray(1)) }
        }
    }

    @Test fun rejectUnknownOrAlteredDefinitionsBeforeAllocation() {
        val printer = PrintProfiles.te244
        val label = PrintProfiles.label(LabelMedia.Package)
        for (other in listOf(printer.copy(dpi = 300), printer.copy(transport = "wifi"),
            printer.copy(revision = 2), printer.copy(model = "unknown"))) {
            assertThrows(IllegalArgumentException::class.java) { PrintProfiles.resolve(other, label) }
        }
        for (other in listOf(label.copy(widthMm = Int.MAX_VALUE), label.copy(heightMm = 0),
            label.copy(templateRevision = 2), label.copy(revision = 2))) {
            assertThrows(IllegalArgumentException::class.java) { PrintProfiles.resolve(printer, other) }
        }
    }
}
