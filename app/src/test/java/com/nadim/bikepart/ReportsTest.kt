package com.nadim.bikepart

import com.nadim.bikepart.shop.InventoryReport
import com.nadim.bikepart.shop.RestockEntry
import com.nadim.bikepart.shop.ReportProductGroup
import com.nadim.bikepart.shop.ReportRange
import com.nadim.bikepart.shop.averageSaleValue
import com.nadim.bikepart.shop.mergeProductGroups
import com.nadim.bikepart.shop.reportRangeMillis
import java.math.BigInteger
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReportsTest {
    private val zone = ZoneId.of("Asia/Kolkata")

    @Test fun soldFilterPreservesEachGroupOrderAndFullShortageCounts() {
        fun row(id: String, quantity: Long, sold: Long) = RestockEntry(
            id, id, "Brakes", quantity, 5, emptyList(), emptyList(), sold,
            arrivedPieces = 4, correctionNetPieces = 2, correctionEvents = 1,
        )
        val report = InventoryReport(
            lowStock = listOf(row("z", 1, 1), row("b", 2, 0), row("a", 3, 6)),
            outOfStock = listOf(row("c", 0, 0), row("d", 0, 2)),
        )
        val filtered = report.visibleShortages(soldOnly = true)
        assertEquals(listOf("z", "a"), filtered.lowStock.map { it.productId })
        assertEquals(listOf("d"), filtered.outOfStock.map { it.productId })
        assertEquals(3, filtered.shortageCount)
        assertEquals(5, report.visibleShortages(soldOnly = false).shortageCount)
        val quiet = InventoryReport(lowStock = listOf(row("x", 2, 0)))
        assertEquals(0, quiet.visibleShortages(true).shortageCount)
        assertEquals(1, quiet.shortageCount)
        assertEquals(0, InventoryReport().shortageCount)
    }

    @Test fun rangeIsStartInclusiveEndExclusiveAtMidnightInZone() {
        // 2026-11-14T00:00:00+05:30 == 2026-11-13T18:30:00Z (same instant SalesHistoryQueryTest uses).
        val (from, before) = reportRangeMillis(zone, ReportRange(LocalDate.parse("2026-11-14"), LocalDate.parse("2026-11-14")))
        assertEquals(1_794_594_600_000L, from)
        assertEquals(from + 86_400_000L, before)
    }

    @Test fun rangeRejectsUntilBeforeFrom() {
        val reversed = ReportRange(LocalDate.parse("2026-11-14"), LocalDate.parse("2026-11-13"))
        runCatching { reportRangeMillis(zone, reversed) }
            .exceptionOrNull()?.let { assertEquals("until must not be before from", it.message) }
            ?: error("expected IllegalArgumentException")
    }

    @Test fun averageRoundsHalfUpToWholeRupees() {
        assertEquals(33L, averageSaleValue(BigInteger.valueOf(100), 3))
        assertEquals(51L, averageSaleValue(BigInteger.valueOf(101), 2)) // 50.5 -> 51 HALF_UP
        assertEquals(0L, averageSaleValue(BigInteger.ZERO, 2))          // observed zero stays zero
    }

    @Test fun averageIsNotAvailableWithoutReceipts() {
        assertNull(averageSaleValue(BigInteger.valueOf(500), 0))
        assertNull(averageSaleValue(BigInteger.ZERO, 0))
    }

    @Test fun productGroupsMergeAcrossPriceAndTitleSnapshotsWithExactAmount() {
        val groups = listOf(
            ReportProductGroup("p1", "Brake pads", "Brakes", 100, 2, 10),
            ReportProductGroup("p1", "Brake pads", "Brakes", 150, 3, 20),
            ReportProductGroup("p1", "Brake pads (new)", "Brakes", 150, 1, 30),
            ReportProductGroup("p2", "Cable", "Controls", 50, 9, 15),
        )
        val ranked = mergeProductGroups(groups)
        val p1 = ranked.single { it.productId == "p1" }
        assertEquals(BigInteger.valueOf(6), p1.units)
        assertEquals(BigInteger.valueOf(800), p1.amountRupees) // 2*100 + 3*150 + 1*150, snapshot prices only
        assertEquals("Brake pads (new)", p1.title)             // latest snapshot wins for display
        assertEquals("Brakes", p1.category)
    }
}
