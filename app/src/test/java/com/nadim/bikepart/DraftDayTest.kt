package com.nadim.bikepart

import com.nadim.bikepart.shop.draftDay
import com.nadim.bikepart.shop.validDraftDay
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class DraftDayTest {
    @Test fun midnightInIndiaAndClockRollback() {
        val midnight = Instant.parse("2028-02-29T18:30:00Z").toEpochMilli()
        assertEquals("2028-03-01", draftDay(midnight))
        assertEquals("2028-02-29", draftDay(midnight - 1))
        assertTrue(validDraftDay("2028-02-29"))
        assertFalse(validDraftDay("2027-02-29"))
        assertFalse(validDraftDay("2028-2-9"))
    }
}
