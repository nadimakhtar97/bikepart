package com.nadim.bikepart.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveEditClockTest {
    @Test fun equalOrBackwardClockAdvancesCounterWithoutRestampingOldIntent() {
        val first = issueLiveEditStamp(LiveClockState(), 100, "writer", "first")
        val equal = issueLiveEditStamp(first.second, 100, "writer", "second")
        val backward = issueLiveEditStamp(equal.second, 90, "writer", "third")
        assertEquals(100L, first.first.editedAtMillis)
        assertEquals(0L, first.first.counter)
        assertEquals(100L, backward.first.editedAtMillis)
        assertEquals(2L, backward.first.counter)
        assertTrue(backward.first > equal.first)
    }

    @Test fun newerWallTimeResetsCounter() {
        val issued = issueLiveEditStamp(LiveClockState(100, 4), 101, "writer", "op")
        assertEquals(LiveEditStamp(101, 0, "writer", "op"), issued.first)
    }

    @Test fun serverOffsetAppliesOnlyToNewEdits() {
        val old = LiveEditStamp(100, 0, "writer", "old")
        val issued = issueLiveEditStamp(LiveClockState(100, 0, 20), 110, "writer", "new")
        assertEquals(130L, issued.first.editedAtMillis)
        assertEquals(100L, old.editedAtMillis)
    }

    @Test(expected = ArithmeticException::class)
    fun counterOverflowCannotWrap() {
        issueLiveEditStamp(LiveClockState(100, Long.MAX_VALUE), 100, "writer", "op")
    }

    @Test(expected = ArithmeticException::class)
    fun serverOffsetOverflowCannotWrap() {
        issueLiveEditStamp(LiveClockState(serverTimeOffsetMillis = 1), Long.MAX_VALUE, "writer", "op")
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidNegativeAdjustedTimeIsRejected() {
        issueLiveEditStamp(LiveClockState(serverTimeOffsetMillis = -20), 10, "writer", "op")
    }
}
