package com.nadim.bikepart.shop

import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** Inclusive calendar-date range in the reporting zone. Converted with [reportRangeMillis]. */
internal data class ReportRange(val from: LocalDate, val until: LocalDate)

/** Start-inclusive, end-exclusive epoch millis for [range] in [zone] (mirrors SalesFilter conversion). */
internal fun reportRangeMillis(zone: ZoneId, range: ReportRange): Pair<Long, Long> {
    require(!range.until.isBefore(range.from)) { "until must not be before from" }
    val from = range.from.atStartOfDay(zone).toInstant().toEpochMilli()
    val before = range.until.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    return from to before
}

/** Whole-rupee average, HALF_UP. Null when there are no receipts (shown as "Not available", never ₹0). */
internal fun averageSaleValue(totalRupees: BigInteger, receiptCount: Long): Long? {
    if (receiptCount == 0L) return null
    return BigDecimal(totalRupees).divide(BigDecimal(receiptCount), 0, RoundingMode.HALF_UP).toLong()
}

/** One SQL group-by row: a product at one snapshot price/title/category. Amounts are summed in Kotlin. */
internal data class ReportProductGroup(
    val productId: String, val title: String, val category: String,
    val quotedPriceRupees: Long, val units: Long, val latestAt: Long,
)

/** One SQL group-by row for the category breakdown. */
internal data class ReportCategoryGroup(
    val category: String, val quotedPriceRupees: Long, val units: Long,
)

internal data class ReportReceipt(
    val id: String, val recordedAt: Long, val totalRupees: Long, val units: Long,
)

internal class ReportsQuery(
    private val dao: ShopDao, private val zone: ZoneId, private val range: ReportRange,
) {
    // Explicit vals (not destructuring): KSP crashes on property destructuring in this file.
    private val rangeMillis = reportRangeMillis(zone, range)
    private val from: Long = rangeMillis.first
    private val before: Long = rangeMillis.second

    suspend fun readSales(): SalesReport {
        val (total, count) = moneyTotal(from, before)
        val merged = mergeProductGroups(dao.reportProductGroups(from, before))
        val byUnits = merged.sortedWith(
            compareByDescending<ProductRank> { it.units }
                .thenByDescending { it.amountRupees }.thenBy { it.title })
        val byAmount = merged.sortedWith(
            compareByDescending<ProductRank> { it.amountRupees }
                .thenByDescending { it.units }.thenBy { it.title })
        return SalesReport(
            totalRupees = total,
            receiptCount = count,
            unitsSold = byUnits.fold(BigInteger.ZERO) { acc, r -> acc + r.units },
            averageSaleValue = averageSaleValue(total, count),
            days = dailyTotals(count),
            productsByUnits = byUnits.take(5),
            productsByAmount = byAmount.take(5),
            categories = mergeCategoryGroups(dao.reportCategoryGroups(from, before)).take(10),
            earliestSaleAt = dao.reportEarliestSaleAt(),
        )
    }

    /** Overflow-safe range total: page totalRupees groups exactly like SalesHistoryQuery.summary(). */
    private suspend fun moneyTotal(rangeFrom: Long, rangeBefore: Long): Pair<BigInteger, Long> {
        var count = 0L
        var total = BigInteger.ZERO
        var amount: Long? = null
        do {
            val groups = dao.saleAmounts(rangeFrom, rangeBefore, null, "", "", amount, SALES_WINDOW_SIZE)
            groups.forEach { group ->
                count += group.receiptCount
                total += group.totalRupees.toBigInteger() * group.receiptCount.toBigInteger()
            }
            amount = groups.lastOrNull()?.totalRupees
        } while (groups.size == SALES_WINDOW_SIZE)
        return total to count
    }

    private suspend fun dailyTotals(receiptCount: Long): List<DayTotal> {
        val datesWithSales = sparseSaleDates(receiptCount)
        val dayCount = ChronoUnit.DAYS.between(range.from, range.until) + 1
        if (datesWithSales == null && dayCount in 31L..Int.MAX_VALUE.toLong()) {
            pagedDailyTotals(dayCount.toInt(), receiptCount)?.let { return it }
        }
        val out = mutableListOf<DayTotal>()
        var day = range.from
        while (!day.isAfter(range.until)) {
            if (datesWithSales != null && day !in datesWithSales) {
                out += DayTotal(day, 0, BigInteger.ZERO, BigInteger.ZERO)
                day = day.plusDays(1)
                continue
            }
            val dayStart = day.atStartOfDay(zone).toInstant().toEpochMilli()
            val dayEnd = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val (total, count) = moneyTotal(dayStart, dayEnd)
            out += DayTotal(day, count, total, BigInteger.valueOf(dao.reportUnitsSold(dayStart, dayEnd)))
            day = day.plusDays(1)
        }
        return out
    }

    /**
     * Page by the existing receipt key. The extra row starts the next page, so even an
     * empty first ID is included. Fall back if the range count changes between reads.
     */
    private suspend fun pagedDailyTotals(dayCount: Int, receiptCount: Long): List<DayTotal>? {
        val days = MutableList(dayCount) { index ->
            DayTotal(range.from.plusDays(index.toLong()), 0, BigInteger.ZERO, BigInteger.ZERO)
        }
        val ends = days.map { it.date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() }
        val pageSize = 256
        var firstId = ""
        var seen = 0L
        while (true) {
            val page = dao.reportReceipts(from, before, firstId, pageSize + 1)
            if (seen + page.size > receiptCount) return null
            for (i in 0 until minOf(page.size, pageSize)) {
                val receipt = page[i]
                // First end strictly after the sale, including when a zone skips an entire date.
                val index = ends.binarySearch { if (it <= receipt.recordedAt) -1 else 1 }.inv()
                val day = days[index]
                days[index] = day.copy(
                    receiptCount = day.receiptCount + 1,
                    totalRupees = day.totalRupees + receipt.totalRupees.toBigInteger(),
                    unitsSold = day.unitsSold + receipt.units.toBigInteger(),
                )
                seen++
            }
            if (page.size <= pageSize) return days.takeIf { seen == receiptCount }
            firstId = page.last().id
        }
    }

    /**
     * Avoid two aggregate queries on each empty date in a long, sparse range.
     * Short ranges keep the existing per-day path. Bound the timestamp
     * probe even if new receipts arrive between reads; a full probe falls back
     * rather than treating a truncated list as all the dates.
     */
    private suspend fun sparseSaleDates(receiptCount: Long): Set<LocalDate>? {
        val dayCount = ChronoUnit.DAYS.between(range.from, range.until) + 1
        val timestampCap = 512
        if (dayCount < 31 || receiptCount > minOf(timestampCap.toLong(), dayCount / 3)) return null
        val timestamps = dao.reportSaleTimestamps(from, before, timestampCap + 1)
        if (timestamps.size > timestampCap) return null
        return timestamps.mapTo(mutableSetOf()) { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
    }

    private fun mergeCategoryGroups(groups: List<ReportCategoryGroup>): List<CategoryRank> =
        groups.groupBy { it.category }.map { (category, rows) ->
            CategoryRank(
                category = category,
                units = rows.fold(BigInteger.ZERO) { acc, r -> acc + BigInteger.valueOf(r.units) },
                amountRupees = rows.fold(BigInteger.ZERO) { acc, r ->
                    acc + BigInteger.valueOf(r.units) * BigInteger.valueOf(r.quotedPriceRupees)
                },
            )
        }.sortedWith(compareByDescending<CategoryRank> { it.amountRupees }
            .thenByDescending { it.units }.thenBy { it.category })

    suspend fun readInventory(): InventoryReport {
        val balances = dao.balances().associateBy { it.productId }
        val categories = dao.categories().associateBy { it.id }
        val makes = dao.makes().associateBy { it.id }
        val models = dao.models().associateBy { it.id }
        val locations = dao.locations().associateBy { it.id }
        val fitmentsByProduct = dao.fitments().groupBy { it.productId }
        val locationsByProduct = dao.productLocations().groupBy { it.productId }
        val sold = dao.reportSoldByProduct(from, before).associateBy { it.productId }
        val arrived = dao.reportArrivals(from, before).associateBy { it.productId }
        val corrections = dao.reportCorrections(from, before).associateBy { it.productId }

        val restock = dao.products()
            .filter { !it.archived && !it.deleted }
            .mapNotNull { product ->
                val quantity = balances[product.id]?.quantity ?: return@mapNotNull null
                val health = stockHealth(quantity, product.lowStockThreshold)
                if (health == StockHealth.InStock) return@mapNotNull null
                val entry = RestockEntry(
                    productId = product.id,
                    title = product.title,
                    categoryName = categories[product.categoryId]?.name.orEmpty(),
                    quantityNow = quantity,
                    threshold = effectiveLowStockThreshold(product.lowStockThreshold),
                    shelfLabels = locationsByProduct[product.id].orEmpty()
                        .mapNotNull { locations[it.locationId]?.name }.sorted(),
                    fitmentLabels = fitmentsByProduct[product.id].orEmpty()
                        .mapNotNull { row -> models[row.modelId]?.let { m -> makes[m.makeId]?.name?.let { make -> "$make · ${m.name}" } } }
                        .sorted(),
                    soldPieces = sold[product.id]?.pieces ?: 0,
                    arrivedPieces = arrived[product.id]?.pieces ?: 0,
                    correctionNetPieces = corrections[product.id]?.pieces ?: 0,
                    correctionEvents = corrections[product.id]?.events ?: 0,
                )
                health to entry
            }
            .sortedWith(compareBy({ it.second.quantityNow }, { it.second.title }))

        return InventoryReport(
            lowStock = restock.filter { it.first == StockHealth.LowStock }.map { it.second },
            outOfStock = restock.filter { it.first == StockHealth.OutOfStock }.map { it.second },
        )
    }
}

internal data class ProductRank(
    val productId: String, val title: String, val category: String,
    val units: BigInteger, val amountRupees: BigInteger,
)

internal data class CategoryRank(
    val category: String, val units: BigInteger, val amountRupees: BigInteger,
)

internal data class DayTotal(
    val date: LocalDate, val receiptCount: Long,
    val totalRupees: BigInteger, val unitsSold: BigInteger,
)

/** Current-projection restock row. Quantities are "Now" (balances), never range-derived. */
internal data class RestockEntry(
    val productId: String, val title: String, val categoryName: String,
    val quantityNow: Long, val threshold: Long,
    val shelfLabels: List<String>, val fitmentLabels: List<String>,
    val soldPieces: Long, val arrivedPieces: Long,
    val correctionNetPieces: Long, val correctionEvents: Long,
)

internal data class SalesReport(
    val totalRupees: BigInteger = BigInteger.ZERO,
    val receiptCount: Long = 0,
    val unitsSold: BigInteger = BigInteger.ZERO,
    val averageSaleValue: Long? = null,
    val days: List<DayTotal> = emptyList(),
    val productsByUnits: List<ProductRank> = emptyList(),
    val productsByAmount: List<ProductRank> = emptyList(),
    val categories: List<CategoryRank> = emptyList(),
    val earliestSaleAt: Long? = null,
)

internal data class InventoryReport(
    val lowStock: List<RestockEntry> = emptyList(),
    val outOfStock: List<RestockEntry> = emptyList(),
) {
    val shortageCount: Int get() = lowStock.size + outOfStock.size

    /** Only narrow the displayed rows. The Stock shortcuts always describe the full inventory. */
    fun visibleShortages(soldOnly: Boolean): InventoryReport = if (!soldOnly) this else InventoryReport(
        lowStock = lowStock.filter { it.soldPieces > 0 },
        outOfStock = outOfStock.filter { it.soldPieces > 0 },
    )
}

internal data class ReportData(
    val range: ReportRange,
    val sales: SalesReport = SalesReport(),
    val inventory: InventoryReport = InventoryReport(),
    /** True only when the read failed for a reason other than shop replacement; UI shows error + Retry. */
    val failed: Boolean = false,
)

internal data class ReportMovementCount(val productId: String, val pieces: Long)
internal data class ReportCorrectionCount(val productId: String, val pieces: Long, val events: Long)

/**
 * Merge (product, snapshot price/title/category) groups into one rank row per product.
 * Amount uses each group's snapshot price — never the live catalog price.
 * Display title/category come from the group with the greatest latestAt (title breaks ties).
 */
internal fun mergeProductGroups(groups: List<ReportProductGroup>): List<ProductRank> =
    groups.groupBy { it.productId }.map { (productId, rows) ->
        val display = rows.maxWithOrNull(compareBy<ReportProductGroup>({ it.latestAt }, { it.title }))!!
        ProductRank(
            productId = productId,
            title = display.title,
            category = display.category,
            units = rows.fold(BigInteger.ZERO) { acc, r -> acc + BigInteger.valueOf(r.units) },
            amountRupees = rows.fold(BigInteger.ZERO) { acc, r ->
                acc + BigInteger.valueOf(r.units) * BigInteger.valueOf(r.quotedPriceRupees)
            },
        )
    }
