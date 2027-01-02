package com.nadim.bikepart

import com.nadim.bikepart.shop.LookupNames
import com.nadim.bikepart.shop.exactDecimal
import java.math.BigDecimal
import org.junit.Assert.assertThrows
import org.junit.Assert.assertEquals
import org.junit.Test

class LookupNamesTest {
    @Test fun lookupKeysUseBundledUnicodeDataWithoutAnAndroidRuntime() {
        // U+1E030 was unassigned in Unicode 14; Unicode 15 adds this mapping to Cyrillic a.
        assertEquals("а", LookupNames.key("  \uD838\uDC30  "))
        assertEquals("strasse café", LookupNames.key("Ｓtraße\u00a0Cafe\u0301"))
        assertEquals("οσ", LookupNames.key("ος"))
    }

    @Test fun whitespaceAndCanonicalKeysRemainStableAcrossRepeatedCalls() {
        repeat(100) {
            assertEquals("Bolt 8 mm", LookupNames.display(" \u00A0Ｂolt\t８\u2003mm\r\n"))
            assertEquals("bolt 8 mm", LookupNames.key(" \u00A0Ｂolt\t８\u2003mm\r\n"))
            assertEquals("", LookupNames.display("\u2000\u202F\t"))
            assertEquals("a\u200Bb", LookupNames.key("a\u200Bb"))
        }
    }

    @Test fun exactDecimalPreservesScaleAndRejectsUnsupportedFormats() {
        repeat(100) {
            assertEquals(BigDecimal("8.00"), exactDecimal(" +008.00 "))
            assertEquals(BigDecimal("-0.000000000001"), exactDecimal("-0.000000000001"))
            assertEquals(BigDecimal("999999999999999999.999999999999"),
                exactDecimal("999999999999999999.999999999999"))
            for (invalid in listOf("", "1e3", "1,000", "1 2", ".8", "8.", "８", "1.1234567890123", "1234567890123456789")) {
                assertThrows(IllegalArgumentException::class.java) { exactDecimal(invalid) }
            }
        }
    }
}
