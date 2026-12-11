package com.nadim.bikepart.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveEditStampTest {
    private fun value(text: String, time: Long, counter: Long = 0, actor: String = "a", op: String = "a") =
        LiveStampedValue(text, LiveEditStamp(time, counter, actor, op))

    @Test fun olderOfflineEditCannotReplaceNewerConsoleEdit() {
        val remote = value("console", 200, actor = "console")
        assertEquals(remote, liveWinner(remote, value("offline", 100)))
    }

    @Test fun deliveryOrderDoesNotChangeWinner() {
        val a = value("a", 100)
        val b = value("b", 101)
        assertEquals(liveWinner(a, b), liveWinner(b, a))
    }

    @Test fun equalTimeUsesStableTieBreakers() {
        val a = value("a", 100, actor = "a")
        val b = value("b", 100, actor = "b")
        assertEquals(b, liveWinner(a, b))
        assertTrue(LiveEditStamp(100, 1, "a", "a") > LiveEditStamp(100, 0, "z", "z"))
    }

    @Test fun duplicateDeliveryIsIdempotent() {
        val a = value("a", 100)
        assertEquals(a, liveWinner(a, a))
    }

    @Test(expected = IllegalArgumentException::class)
    fun reusedIdentityWithDifferentDataIsRejected() {
        liveWinner(value("a", 100), value("changed", 100))
    }
}
