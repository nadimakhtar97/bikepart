package com.nadim.bikepart

import com.nadim.bikepart.printing.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class RecoveryTest {
    private class Marker : PrintJournal {
        var value: String? = null
        var drop = false
        var unreadable = false
        var stuck = false
        override fun pending(): String? = if (unreadable) throw IOException() else value
        override fun record(description: String) { if (!drop) value = description }
        override fun clear() { if (!stuck) value = null }
    }

    @Test fun lostJournalWriteOrUnreadableStateNeverAllowsBytes() {
        val marker = Marker()
        val printer = LabelPrinter(marker)
        var bytes = 0
        fun send() = printer.send("sample", 1, byteArrayOf(1), CopyTransport { bytes++ }) { false }
        marker.drop = true
        assertThrows(IllegalStateException::class.java) { send() }
        marker.unreadable = true
        assertThrows(IOException::class.java) { send() }
        assertEquals(0, bytes)
    }

    @Test fun partialFourthCopyThenInspectionAndOnlyTwoExplicitCopies() {
        val marker = Marker()
        val printer = LabelPrinter(marker)
        var attempts = 0
        val transport = CopyTransport {
            assertNotNull(marker.pending())
            if (++attempts == 4) throw IOException()
        }
        assertEquals(3L, printer.send("five", 5, byteArrayOf(1), transport) { false }.copiesSent)
        val restarted = LabelPrinter(marker)
        restarted.send("other roll", 5, byteArrayOf(1), transport) { false }
        assertEquals(4, attempts)
        marker.stuck = true
        assertThrows(IllegalStateException::class.java) { restarted.inspected() }
        assertEquals("five", marker.pending())
        marker.stuck = false
        restarted.inspected()
        assertEquals(4, attempts)
        assertEquals(2L, restarted.send("two", 2, byteArrayOf(1), transport) { false }.copiesSent)
        assertEquals("two", marker.pending())
        assertEquals(6, attempts)
    }

    @Test fun cancelBeforeFirstByteAndExcessiveCountHaveNoSideEffects() {
        val marker = Marker()
        val printer = LabelPrinter(marker)
        val usb = CopyTransport { fail("unexpected write") }
        printer.send("cancel", 1, byteArrayOf(1), usb) { true }
        assertThrows(IllegalArgumentException::class.java) {
            printer.send("too many", 101, byteArrayOf(1), usb) { false }
        }
        assertNull(marker.pending())
    }

    @Test fun competingSendAndInspectionCannotClearTheActiveBatch() {
        val journal = Marker()
        val first = LabelPrinter(journal)
        val second = LabelPrinter(journal)
        var written = 0
        val usb = CopyTransport {
            if (++written == 1) {
                val blocked = second.send("racing batch", 1, byteArrayOf(2), CopyTransport { fail() }) { false }
                assertEquals(R.string.another_label_send_is_stopping_wait, blocked.messageRes)
                assertThrows(IllegalStateException::class.java) { second.inspected() }
                assertEquals("batch", journal.pending())
            }
        }
        assertEquals(100L, first.send("batch", 100, byteArrayOf(1), usb) { false }.copiesSent)
        assertEquals(100, written)
        assertEquals("batch", journal.pending())
    }

    @Test fun processDeathBeforeCompletionRetainsTheMarkerAndBlocksAnotherProfile() {
        val journal = Marker()
        assertThrows(InterruptedException::class.java) {
            LabelPrinter(journal).send("package", 2, byteArrayOf(1), CopyTransport {
                throw InterruptedException()
            }) { false }
        }
        val next = LabelPrinter(journal)
        assertEquals("package", next.pending())
        val result = next.send("shared bin", 1, byteArrayOf(2), CopyTransport { fail() }) { false }
        assertEquals(R.string.inspect_previous_output_before_printing_again, result.messageRes)
    }
}
