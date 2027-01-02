package com.nadim.bikepart

import android.content.Context
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.ArrivalRow
import com.nadim.bikepart.shop.BalanceRow
import com.nadim.bikepart.shop.CategoryRow
import com.nadim.bikepart.shop.CorrectionRow
import com.nadim.bikepart.shop.CartLineRow
import com.nadim.bikepart.shop.CartRow
import com.nadim.bikepart.shop.ProductRow
import com.nadim.bikepart.shop.ReportRange
import com.nadim.bikepart.shop.ReportsQuery
import com.nadim.bikepart.shop.SaleLineRow
import com.nadim.bikepart.shop.SaleRow
import com.nadim.bikepart.shop.SalesFilter
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.ShopDao
import com.nadim.bikepart.shop.ShopDatabase
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.ui.reports.ReportsRoute
import com.nadim.bikepart.ui.theme.BikepartTheme
import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ReportsQueryTest {
    @get:Rule val compose = createComposeRule()
    private val zone = ZoneId.of("Asia/Kolkata")
    private val reader = ShopMembership("reader", ShopRole.Staff, setOf(ShopPermission.ReadSales))
    private val cashier = ShopMembership("cashier", ShopRole.Owner, emptySet())
    private val day = LocalDate.parse("2026-11-14")
    private val midnight = Instant.parse("2026-11-13T18:30:00Z").toEpochMilli()

    @Test fun totalsReconcileWithSalesHistoryAndReceiptLines() = runBlocking {
        staged { shop, dao ->
            product(dao, "p1", "Brake pads", 100)
            sale(dao, "s1", midnight + 1, 200); line(dao, "s1", "p1", "Brake pads", "Brakes", 2, 100)
            sale(dao, "s2", midnight + 2, 250); line(dao, "s2", "p1", "Brake pads", "Brakes", 1, 250)
            sale(dao, "s3", midnight + 3, 50); line(dao, "s3", "p1", "Brake pads", "Brakes", 1, 50)
            sale(dao, "before", midnight - 1, 999)
            sale(dao, "at-before", midnight + 86_400_000L, 999)

            val report = shop.observeReports(reader, zone, ReportRange(day, day)).first()
            assertEquals(BigInteger.valueOf(500), report.sales.totalRupees)
            assertEquals(3L, report.sales.receiptCount)
            assertEquals(BigInteger.valueOf(4), report.sales.unitsSold)
            assertEquals(167L, report.sales.averageSaleValue)

            val history = shop.observeSalesHistory(reader, SalesFilter(zone, day, day, "", "", "")).first()
            assertEquals(1, history.days.size)
            assertEquals(report.sales.totalRupees, history.days.single().totalRupees)
            assertEquals(report.sales.receiptCount, history.days.single().count)
        }
    }

    @Test fun bestSellersRankByUnitsAndByAmountIndependently() = runBlocking {
        staged { shop, dao ->
            product(dao, "a", "Cable", 50); product(dao, "b", "Lever", 300)
            sale(dao, "s1", midnight + 1, 450); line(dao, "s1", "a", "Cable", "Controls", 9, 50)
            sale(dao, "s2", midnight + 2, 300); line(dao, "s2", "b", "Lever", "Controls", 1, 300)
            sale(dao, "s3", midnight + 3, 400); line(dao, "s3", "b", "Lever", "Controls", 1, 400)

            val sales = shop.observeReports(reader, zone, ReportRange(day, day)).first().sales
            assertEquals("a", sales.productsByUnits.first().productId)
            assertEquals(BigInteger.valueOf(9), sales.productsByUnits.first().units)
            assertEquals("b", sales.productsByAmount.first().productId)
            assertEquals(BigInteger.valueOf(700), sales.productsByAmount.first().amountRupees)
            assertEquals(BigInteger.valueOf(11), sales.unitsSold)
        }
    }

    @Test fun catalogPriceChangeLeavesPriorReportUnchanged() = runBlocking {
        staged { shop, dao ->
            product(dao, "p1", "Brake pads", 100)
            sale(dao, "s1", midnight + 1, 200); line(dao, "s1", "p1", "Brake pads", "Brakes", 2, 100)
            val beforeEdit = shop.observeReports(reader, zone, ReportRange(day, day)).first().sales

            dao.updateProduct(dao.product("p1")!!.copy(priceRupees = 999, title = "Renamed pads"))

            val afterEdit = shop.observeReports(reader, zone, ReportRange(day, day)).first().sales
            assertEquals(beforeEdit, afterEdit)
            assertEquals(BigInteger.valueOf(200), afterEdit.totalRupees)
            assertEquals("Brake pads", afterEdit.productsByUnits.single().title)
        }
    }

    @Test fun emptyRangeShowsObservedZerosAndNoAverage() = runBlocking {
        staged { shop, dao ->
            sale(dao, "earlier", midnight - 86_400_000L, 10)
            val sales = shop.observeReports(reader, zone, ReportRange(day, day.plusDays(1))).first().sales
            assertEquals(BigInteger.ZERO, sales.totalRupees)
            assertEquals(0L, sales.receiptCount)
            assertEquals(BigInteger.ZERO, sales.unitsSold)
            assertNull(sales.averageSaleValue)
            assertEquals(listOf(day, day.plusDays(1)), sales.days.map { it.date })
            assertTrue(sales.days.all { it.receiptCount == 0L && it.unitsSold == BigInteger.ZERO })
            assertTrue(sales.productsByUnits.isEmpty() && sales.productsByAmount.isEmpty() && sales.categories.isEmpty())
            assertEquals(midnight - 86_400_000L, sales.earliestSaleAt)
        }
    }

    @Test fun denseYearKeepsEveryDayAndMidnightAcrossReceiptPages() = runBlocking {
        staged { _, dao ->
            val ny = ZoneId.of("America/New_York")
            val first = LocalDate.of(2026, 1, 1)
            fun start(i: Int) = first.plusDays(i.toLong()).atStartOfDay(ny).toInstant().toEpochMilli()
            product(dao, "p", "Pads", 100)
            for (i in 0..364) {
                if (i == 100) continue
                for (j in 0..1) {
                    val id = "s-$i-$j"
                    sale(dao, id, if (j == 0) start(i) else start(i + 1) - 1, 100)
                    line(dao, id, "p", "Pads", "Brakes", 1, 100)
                }
            }
            for (n in listOf(31, 365)) repeat(3) {
                val t = android.os.SystemClock.elapsedRealtime()
                val r = ReportsQuery(dao, ny, ReportRange(first, first.plusDays(n - 1L))).readSales()
                android.util.Log.i("ReportDenseTest", "days=$n elapsedMs=" + (android.os.SystemClock.elapsedRealtime() - t))
                assertEquals(n, r.days.size)
                r.days.forEachIndexed { i, row ->
                    val count = if (i == 100) 0L else 2L
                    assertEquals(first.plusDays(i.toLong()), row.date)
                    assertEquals(count, row.receiptCount)
                    assertEquals(count.toBigInteger(), row.unitsSold)
                    assertEquals((count * 100).toBigInteger(), row.totalRupees)
                }
            }
        }
    }

    @Test fun denseMonthCountsReceiptsOnceAndAddsAmountsExactly() = runBlocking {
        staged { shop, dao ->
            product(dao, "p1", "Pads", 100)
            product(dao, "p2", "Cable", 50)
            repeat(12) { sale(dao, "large-$it", midnight, Long.MAX_VALUE) }
            sale(dao, "mixed", midnight, 250)
            line(dao, "mixed", "p1", "Pads", "Brakes", 2, 100)
            line(dao, "mixed", "p2", "Cable", "Brakes", 1, 50)
            val range = ReportRange(day.minusDays(30), day)
            val sales = shop.observeReports(reader, zone, range).first().sales
            val last = sales.days.last()
            assertEquals(13L, last.receiptCount)
            assertEquals(Long.MAX_VALUE.toBigInteger() * 12.toBigInteger() + 250.toBigInteger(), last.totalRupees)
            assertEquals(3.toBigInteger(), last.unitsSold)
            assertEquals(sales.totalRupees, last.totalRupees)
            assertTrue(sales.days.dropLast(1).all { it.receiptCount == 0L })
        }
    }

    @Test fun sparseYearKeepsEmptyDaysWithoutQueryingEveryDay() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dailyQueries = AtomicInteger()
        val database = Room.inMemoryDatabaseBuilder(context, ShopDatabase::class.java)
            .setQueryCallback(RoomDatabase.QueryCallback { sql, _ ->
                if (sql.contains("SELECT totalRupees, COUNT(*)") ||
                    sql.contains("SELECT COALESCE(SUM(sale_lines.quantity), 0)") ||
                    sql.contains("SELECT DISTINCT recordedAt FROM sales")
                ) dailyQueries.incrementAndGet()
            }, Executor { it.run() })
            .build()
        val reportingZone = ZoneId.of("America/New_York")
        val first = LocalDate.of(2026, 1, 1)
        val last = first.plusYears(1).minusDays(1)
        val spring = LocalDate.of(2026, 3, 8)
        val autumn = LocalDate.of(2026, 11, 1)
        fun atStart(date: LocalDate) = date.atStartOfDay(reportingZone).toInstant().toEpochMilli()
        Shop.staged(context, database, context.cacheDir).use {
            val dao = database.dao()
            product(dao, "sparse", "Sample pad", 100)
            sale(dao, "outside-before", atStart(first) - 1, 999)
            sale(dao, "spring-start", atStart(spring), 200)
            line(dao, "spring-start", "sparse", "Sample pad", "Brakes", 2, 100)
            sale(dao, "spring-end", atStart(spring.plusDays(1)) - 1, 250)
            line(dao, "spring-end", "sparse", "Sample pad", "Brakes", 1, 250)
            sale(dao, "autumn-end", atStart(autumn.plusDays(1)) - 1, 300)
            line(dao, "autumn-end", "sparse", "Sample pad", "Brakes", 3, 100)
            sale(dao, "last", atStart(last), 500)
            line(dao, "last", "sparse", "Sample pad", "Brakes", 5, 100)
            sale(dao, "outside-after", atStart(last.plusDays(1)), 999)
            val queries = mutableListOf<Int>()
            repeat(3) {
                dailyQueries.set(0)
                val started = android.os.SystemClock.elapsedRealtimeNanos()
                val sales = ReportsQuery(dao, reportingZone, ReportRange(first, last)).readSales()
                val elapsedMs = (android.os.SystemClock.elapsedRealtimeNanos() - started) / 1_000_000
                queries += dailyQueries.get()
                android.util.Log.i("ReportSparseTest", "queries=${dailyQueries.get()} elapsedMs=$elapsedMs")
                assertEquals(365, sales.days.size)
                assertEquals(4L, sales.receiptCount)
                assertEquals(BigInteger.valueOf(1250), sales.totalRupees)
                assertEquals(BigInteger.valueOf(11), sales.unitsSold)
                assertEquals(listOf(spring, autumn, last), sales.days.filter { it.receiptCount > 0 }.map { it.date })
                val springTotal = sales.days.single { it.date == spring }
                assertEquals(2L, springTotal.receiptCount)
                assertEquals(BigInteger.valueOf(450), springTotal.totalRupees)
                assertEquals(BigInteger.valueOf(3), springTotal.unitsSold)
                assertTrue(sales.days.filter { it.receiptCount == 0L }.all {
                    it.totalRupees == BigInteger.ZERO && it.unitsSold == BigInteger.ZERO
                })
                assertEquals(sales.totalRupees, sales.days.fold(BigInteger.ZERO) { sum, day -> sum + day.totalRupees })
            }
            assertTrue("Sparse range query counts: $queries", queries.all { it in 1..10 })
        }
    }

    @Test fun midnightBoundariesAreStartInclusiveEndExclusive() = runBlocking {
        staged { shop, dao ->
            sale(dao, "before-from", midnight - 1, 1)
            sale(dao, "at-from", midnight, 10)
            sale(dao, "before-before", midnight + 86_400_000L - 1, 100)
            sale(dao, "at-before", midnight + 86_400_000L, 1000)
            val sales = shop.observeReports(reader, zone, ReportRange(day, day)).first().sales
            assertEquals(BigInteger.valueOf(110), sales.totalRupees)
            assertEquals(2L, sales.receiptCount)
        }
    }

    @Test fun categoryBreakdownUsesSnapshotNamesAndBucketsBlank() = runBlocking {
        staged { shop, dao ->
            product(dao, "p1", "Pads", 100); product(dao, "p2", "Mystery", 60)
            sale(dao, "s1", midnight + 1, 200); line(dao, "s1", "p1", "Pads", "Brakes", 2, 100)
            sale(dao, "s2", midnight + 2, 300); line(dao, "s2", "p1", "Pads", "Brakes", 1, 300)
            sale(dao, "s3", midnight + 3, 120); line(dao, "s3", "p2", "Mystery", "", 2, 60)
            val categories = shop.observeReports(reader, zone, ReportRange(day, day)).first().sales.categories
            assertEquals(listOf("Brakes", ""), categories.map { it.category })
            assertEquals(BigInteger.valueOf(3), categories[0].units)
            assertEquals(BigInteger.valueOf(500), categories[0].amountRupees)
            assertEquals(BigInteger.valueOf(2), categories[1].units)
            assertEquals(BigInteger.valueOf(120), categories[1].amountRupees)
        }
    }

    @Test fun hugeTotalsDoNotOverflow() = runBlocking {
        staged { shop, dao ->
            repeat(55) { n ->
                dao.insertSale(SaleRow("receipt-" + n.toString().padStart(2, '0'), "cart-$n", n.toLong() + 1,
                    "", midnight, n.toLong() + 1, Long.MAX_VALUE, Long.MAX_VALUE, 0))
            }
            val sales = shop.observeReports(reader, zone, ReportRange(day, day)).first().sales
            assertEquals(BigInteger("507285462027012669385"), sales.totalRupees)
            assertEquals(55L, sales.receiptCount)
        }
    }

    @Test fun readerWithoutReadSalesGetsEmptyReport() = runBlocking {
        staged { shop, dao ->
            sale(dao, "s1", midnight + 1, 500)
            val report = shop.observeReports(cashier, zone, ReportRange(day, day)).first()
            assertEquals(BigInteger.ZERO, report.sales.totalRupees)
            assertEquals(0L, report.sales.receiptCount)
            assertNull(report.sales.averageSaleValue)
            assertTrue(report.inventory.lowStock.isEmpty() && report.inventory.outOfStock.isEmpty())
        }
    }

    @Test fun restockListUsesNowStockThresholdsAndExcludesArchivedDeleted() = runBlocking {
        staged { shop, dao ->
            dao.insertCategory(CategoryRow("cat", "Brakes", "brakes", 0))
            product(dao, "a", "A pads", 100, threshold = 5, qty = 5)
            product(dao, "b", "B pads", 100, threshold = 5, qty = 6)
            product(dao, "c", "C pads", 100, threshold = null, qty = 0)
            product(dao, "d", "D pads", 100, threshold = null, qty = 2)
            product(dao, "e", "E pads", 100, threshold = 3, qty = 0)
            product(dao, "f", "F pads", 100, threshold = 1, qty = 1, archived = true)
            product(dao, "g", "G pads", 100, threshold = null, qty = 0, deleted = true)
            product(dao, "h", "H pads", 100, threshold = null, qty = 1)
            product(dao, "i", "I pads", 100, threshold = 0, qty = 1)
            dao.insertCartRow(CartRow("cart-a", 1, "", 1))
            dao.insertCartLines(listOf(CartLineRow("cart-a", "a", 5, 100)))

            val inventory = shop.observeReports(reader, zone, ReportRange(day, day)).first().inventory
            assertEquals(listOf("h", "i", "a"), inventory.lowStock.map { it.productId })
            assertEquals(listOf(1L, 1L, 5L), inventory.lowStock.map { it.threshold })
            assertEquals(5L, inventory.lowStock.single { it.productId == "a" }.quantityNow) // cart line must not reserve stock
            assertEquals(listOf("c", "e"), inventory.outOfStock.map { it.productId })
        }
    }

    @Test fun movementsAreSoldArrivedCorrectionsSeparatelyInRange() = runBlocking {
        staged { shop, dao ->
            dao.insertCategory(CategoryRow("cat", "Brakes", "brakes", 0))
            product(dao, "a", "A pads", 100, threshold = 5, qty = 5)
            product(dao, "b", "B pads", 100, threshold = null, qty = 2)
            sale(dao, "s1", midnight + 1, 400); line(dao, "s1", "a", "A pads", "Brakes", 4, 100)
            sale(dao, "s2", midnight + 2, 300); line(dao, "s2", "a", "A pads", "Brakes", 3, 100)
            dao.insertArrival(ArrivalRow("arr-in", "a", 20, 80, 0, 20, midnight + 3, 2))
            dao.insertArrival(ArrivalRow("arr-before", "a", 5, 80, 0, 5, midnight - 10, 1))
            dao.insertArrival(ArrivalRow("arr-b", "b", 7, 80, 0, 7, midnight + 4, 3))
            dao.insertCorrection(CorrectionRow("cor-damage", "a", "Damage", 2, "torn", 10, 8, -2, midnight + 5, 4))
            dao.insertCorrection(CorrectionRow("cor-count", "a", "PhysicalCount", 4, "recount", 9, 4, -5, midnight + 6, 5))
            dao.insertCorrection(CorrectionRow("cor-none", "a", "PhysicalCount", 4, "verified", 4, 4, null, midnight + 7, 6))

            val entry = shop.observeReports(reader, zone, ReportRange(day, day)).first()
                .inventory.lowStock.single { it.productId == "a" }
            assertEquals(7L, entry.soldPieces)
            assertEquals(20L, entry.arrivedPieces)
            assertEquals(-7L, entry.correctionNetPieces)
            assertEquals(3L, entry.correctionEvents)
        }
    }

    @Test fun nowStockDoesNotMoveWhenRangeChanges() = runBlocking {
        staged { shop, dao ->
            dao.insertCategory(CategoryRow("cat", "Brakes", "brakes", 0))
            product(dao, "a", "A pads", 100, threshold = 5, qty = 3)
            sale(dao, "s1", midnight + 1, 100); line(dao, "s1", "a", "A pads", "Brakes", 1, 100)

            val today = shop.observeReports(reader, zone, ReportRange(day, day)).first()
            val month = shop.observeReports(reader, zone, ReportRange(day.withDayOfMonth(1), day)).first()
            assertEquals(today.inventory.lowStock.map { it.productId to it.quantityNow },
                month.inventory.lowStock.map { it.productId to it.quantityNow })
            assertEquals(1, today.sales.days.size)
            assertEquals(day.dayOfMonth, month.sales.days.size)
        }
    }

    @Test fun reportsRouteShowsSalesAmountAndExposesAnIndividualDayAsAListItem() {
        val now = Instant.now()
        val today = now.atZone(ZoneId.systemDefault()).toLocalDate()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, ShopDatabase::class.java).build()
        val session = runBlocking {
            val shop = Shop.staged(context, database, context.cacheDir)
            val dao = database.dao()
            dao.insertCategory(CategoryRow("cat", "Brakes", "brakes", 0))
            product(dao, "p1", "Brake pads", 100, threshold = 5, qty = 2)
            // Sales at "now" so the default Today preset includes them.
            sale(dao, "s1", now.toEpochMilli(), 200); line(dao, "s1", "p1", "Brake pads", "Brakes", 2, 100)
            SalesReadSession(shop, reader)
        }
        compose.setContent {
            BikepartTheme { ReportsRoute(session, onOpenReceiptDay = { _, _ -> }, onOpenProduct = {}, onOpenStockHealth = {}) }
        }
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasText(context.getString(R.string.report_sales_amount)))
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(context.getString(R.string.report_sales_amount)).assertExists()
        // ₹200 appears on both the amount tile and the daily row; at least one is enough.
        compose.onAllNodesWithText("₹200").fetchSemanticsNodes().let { assertTrue(it.isNotEmpty()) }
        compose.onNode(hasScrollToKeyAction()).performScrollToKey("daily:$today")
        database.close()
    }

    @Test fun soldShortagesUseReportDatesAndCanBeClearedWithoutChangingStockTotals() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, ShopDatabase::class.java).build()
        val session = runBlocking {
            val shop = Shop.staged(context, database, context.cacheDir)
            val dao = database.dao()
            product(dao, "out", "Clutch cable", 100, threshold = 3, qty = 0)
            product(dao, "low", "Front brake pads", 100, threshold = 5, qty = 2)
            val yesterday = LocalDate.now().minusDays(1).atTime(12, 0).atZone(ZoneId.systemDefault())
            sale(dao, "sale", yesterday.toInstant().toEpochMilli(), 400)
            line(dao, "sale", "low", "Front brake pads", "Brakes", 4, 100)
            SalesReadSession(shop, reader)
        }
        fun scroll(key: String) = compose.onNode(hasScrollToKeyAction()).performScrollToKey(key)
        fun showFilter() {
            compose.waitUntil(timeoutMillis = 30_000) {
                compose.onAllNodesWithText(context.getString(R.string.report_sales_amount)).fetchSemanticsNodes().isNotEmpty()
            }
            scroll("inventory-filter")
        }
        fun chip() = compose.onNodeWithText(context.getString(R.string.report_sold_only))
        fun count(shown: String) = compose.onNodeWithText(
            context.resources.getQuantityString(R.plurals.report_shortage_count, 2, shown, "2")
        ).assertExists()
        try {
            compose.setContent { BikepartTheme { ReportsRoute(session, { _, _ -> }, {}, {}) } }
            showFilter()
            chip().assertIsNotSelected().performClick()
            count("0")
            compose.onNodeWithText(context.getString(R.string.report_no_matches)).assertExists()
            compose.onNodeWithText(context.getString(R.string.report_show_all_shortages)).performClick()
            count("2")
            chip().assertIsNotSelected().performClick()
            scroll("filters")
            compose.onNodeWithText(context.getString(R.string.last_7_days)).performClick()
            showFilter()
            chip().assertIsSelected()
            count("1")
            scroll("inventory-summary")
            compose.onNodeWithText(context.resources.getQuantityString(R.plurals.out_of_stock_product_count, 1, 1)).assertExists()
            scroll("low:low")
            compose.onNodeWithText(context.getString(R.string.report_movements, "4", "0", "0"),
                substring = true, useUnmergedTree = true).assertExists()
        } finally { database.close() }
    }

    @Test fun supplierExportUsesVisibleDemandFilter() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, ShopDatabase::class.java).build()
        val session = runBlocking {
            val shop = Shop.staged(context, database, context.cacheDir)
            val dao = database.dao()
            product(dao, "out", "Clutch cable", 100, threshold = 3, qty = 0)
            product(dao, "low", "Front brake pads", 100, threshold = 5, qty = 2)
            val yesterday = LocalDate.now().minusDays(1).atTime(12, 0).atZone(ZoneId.systemDefault())
            sale(dao, "sale", yesterday.toInstant().toEpochMilli(), 400)
            line(dao, "sale", "low", "Front brake pads", "Brakes", 4, 100)
            SalesReadSession(shop, reader)
        }
        fun scroll(key: String) = compose.onNode(hasScrollToKeyAction()).performScrollToKey(key)
        fun showFilter() {
            compose.waitUntil(timeoutMillis = 30_000) {
                compose.onAllNodesWithText(context.getString(R.string.report_sales_amount)).fetchSemanticsNodes().isNotEmpty()
            }
            scroll("inventory-filter")
        }
        try {
            compose.setContent { BikepartTheme { ReportsRoute(session, { _, _ -> }, {}, {}, canShare = { it === session }) } }
            showFilter()
            compose.onNodeWithText(context.getString(R.string.report_sold_only)).performClick()
            compose.onNodeWithText(context.getString(R.string.report_no_matches)).assertExists()
            // No supplier export may be offered when the displayed report has zero matches.
            compose.onNodeWithText("Prepare supplier PDF").assertDoesNotExist()
            scroll("filters")
            compose.onNodeWithText(context.getString(R.string.last_7_days)).performClick()
            showFilter()
            scroll("supplier-request")
            compose.onNodeWithText("Prepare supplier PDF").performClick()
            compose.onNodeWithText("Supplier request").assertExists()
            compose.onNode(hasText("Front brake pads") and isToggleable()).assertExists()
            compose.onNodeWithText("Clutch cable").assertDoesNotExist()
            compose.onNode(hasText("Front brake pads") and isToggleable()).performClick()
            compose.onNodeWithContentDescription("Requested pieces for Front brake pads").performTextInput("6")
            compose.onNodeWithText("Preview PDF · 1 part").performClick()
            compose.waitUntil(30_000) {
                compose.onAllNodes(hasText("Share PDF…") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
        } finally { database.close() }
    }

    @Test fun restockRowShowsCompleteStockAndMovementDetailsAtLargeText() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, ShopDatabase::class.java).build()
        val session = runBlocking {
            val shop = Shop.staged(context, database, context.cacheDir)
            product(database.dao(), "readable", "Front brake lever", 450, threshold = 5, qty = 2)
            SalesReadSession(shop, reader)
        }
        try {
            compose.setContent {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                    BikepartTheme { ReportsRoute(session, { _, _ -> }, {}, {}) }
                }
            }
            compose.waitUntil(timeoutMillis = 10_000) {
                compose.onAllNodesWithText(context.getString(R.string.report_sales_amount)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNode(hasScrollToKeyAction()).performScrollToKey("low:readable")
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(context.getString(R.string.report_movements, "0", "0", "0"),
                substring = true, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertTrue("Restock details must be readable without ellipsis or clipping", layouts.isNotEmpty() && layouts.all { !it.hasVisualOverflow })
        } finally { database.close() }
    }

    private fun staged(block: suspend (Shop, ShopDao) -> Unit) = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, ShopDatabase::class.java).build()
        Shop.staged(context, database, context.cacheDir).use { shop -> block(shop, database.dao()) }
    }

    private fun sale(dao: ShopDao, id: String, at: Long, total: Long) = runBlocking {
        dao.insertSale(SaleRow(id, "cart-$id", 1, "", at, 1, total, total, 0))
    }

    private fun line(dao: ShopDao, saleId: String, productId: String, title: String,
                     category: String, qty: Long, price: Long) {
        runBlocking { dao.insertSaleLines(listOf(SaleLineRow(saleId, productId, "BP-$productId", title,
            category, "", "Unknown fitment", qty, price, qty + 5, 5, -qty))) }
    }

    private fun product(dao: ShopDao, id: String, title: String, price: Long,
                        threshold: Long? = null, qty: Long = 10, archived: Boolean = false,
                        deleted: Boolean = false) = runBlocking {
        if (dao.categories().none { it.id == "cat" }) {
            dao.insertCategory(CategoryRow("cat", "Brakes", "brakes", 0))
        }
        dao.insertProduct(ProductRow(id, "BP-$id", title, "cat", "", price, threshold, archived, 0, deleted))
        dao.insertBalance(BalanceRow(id, qty))
    }
}
