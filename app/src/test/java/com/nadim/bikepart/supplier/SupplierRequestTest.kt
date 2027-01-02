package com.nadim.bikepart.supplier

import com.nadim.bikepart.shop.InventoryReport
import com.nadim.bikepart.shop.RestockEntry
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class SupplierRequestTest {
    private val date = LocalDate.of(2026, 6, 14)
    private val row = RestockEntry("internal", "Brake\n pad", "private category", 0, 44, listOf("private shelf"),
        listOf("Honda · Shine"), 398, 94, 74, 99)
    private val source = InventoryReport(
        outOfStock = listOf(row), lowStock = listOf(row.copy(productId = "b", title = "Cable", quantityNow = 5)),
    ).shortages()

    @Test fun requestIsOrderedAndWhitelistedWithBuyerQuantitiesOnly() {
        val request = supplierRequest(source, SupplierFilter(), mapOf("b" to "3", "internal" to "6"), date)!!
        assertEquals(listOf(RequestLine("Brake pad", "Honda · Shine", 6), RequestLine("Cable", "Honda · Shine", 3)),
            request.lines)
        assertEquals(9L, request.total)
        assertFalse(request.toString().contains("private"))
        assertFalse(request.toString().contains("internal"))
    }

    @Test fun neverInferQuantitiesOrIncludeHiddenMissingOrAmbiguousRows() {
        for (value in listOf("", "0", "00", "-3", "+4", " 1", "2.5", "2147483648", "1e3")) {
            assertNull(supplierRequest(source, SupplierFilter(), mapOf("b" to value), date))
        }
        assertNull(supplierRequest(source, SupplierFilter(), emptyMap(), date))
        assertNull(supplierRequest(source, SupplierFilter(), mapOf("gone" to "1"), date))
        val chosen = mapOf("b" to "2")
        assertNull(supplierRequest(source, SupplierFilter("brake"), chosen, date))
        assertNull(supplierRequest(source, SupplierFilter(stock = ShortageFilter.Out), chosen, date))
        assertNotNull(supplierRequest(source, SupplierFilter("shine", ShortageFilter.Low), chosen, date))
        val duplicate = source.last().copy(key = "other", title = " CABLE  ")
        assertNull(supplierRequest(source + duplicate, SupplierFilter(), chosen, date))
        assertTrue(retainUnchanged(source, source + duplicate, chosen).isEmpty())
    }

    @Test fun hiddenDuplicateRemainsAmbiguousAfterDemandFiltering() {
        val full = InventoryReport(outOfStock = listOf(row,
            row.copy(productId = "unsold", soldPieces = 0)))
        val visible = full.shortages().filter { it.key == row.productId }
        assertEquals(1, visible.size)
        assertEquals(visible, full.projectedShortages { it.visibleShortages(true) })
        assertNull(supplierRequest(visible, SupplierFilter(), mapOf(row.productId to "2"), date))
        assertTrue(retainUnchanged(source.take(1), visible, mapOf(row.productId to "2")).isEmpty())
    }

    @Test fun onlyUnchangedSelectionSurvivesRefresh() {
        val chosen = mapOf("internal" to "2", "b" to "5")
        assertEquals(mapOf("b" to "5"), retainUnchanged(source, source.drop(1), chosen))
        assertTrue(retainUnchanged(source, listOf(source.last().copy(balance = 4)), chosen).isEmpty())
        assertTrue(retainUnchanged(source, listOf(source.last().copy(title = "Other")), chosen).isEmpty())
    }

    @Test fun thousandsOfRowsUseLongTotals() {
        val rows = List(5000) { source.last().copy(key = "$it", title = "Part $it") }
        val request = supplierRequest(rows, SupplierFilter(), rows.associate { it.key to "2147483647" }, date)!!
        assertEquals(5000L * Int.MAX_VALUE, request.total)
    }

    @Test fun outputStopsAtTenMiB() {
        val output = LimitedOutput(OutputStream.nullOutputStream())
        val buffer = ByteArray(1024)
        repeat(10240) { output.write(buffer) }
        assertEquals(0L, output.remaining)
        assertThrows(IOException::class.java) { output.write(1) }
    }

    @Test fun reserveRoomForNextFileAndRemoveOnlyOurExpiredFiles() {
        val dir = Files.createTempDirectory("supplier-test").toFile()
        try {
            val now = System.currentTimeMillis()
            val other = File(dir, "unrelated").apply { writeText("untouched") }
            val files = List(4) { index ->
                File(dir, "parts-$index.pdf").apply {
                    RandomAccessFile(this, "rw").use { it.setLength(REQUEST_BYTES) }
                    setLastModified(now - if (index == 3) REQUEST_TTL else index * 1000L)
                }
            }
            pruneRequests(dir, now)
            assertEquals(files.take(2), files.filter { it.exists() })
            pruneRequests(dir, now, purge = true)
            assertEquals(listOf(other), dir.listFiles()!!.toList())
        } finally {
            dir.deleteRecursively()
        }
    }
}
