package com.nadim.bikepart

import com.nadim.bikepart.ui.sales.groupedRupees
import org.junit.Assert.assertEquals
import org.junit.Test

class SalesLogTest {
    @Test fun formatsTotalsBeyondLongRangeInIndianNumberGroups() {
        assertEquals("1,84,46,74,40,73,70,95,51,614", groupedRupees("18446744073709551614".toBigInteger()))
    }
}
