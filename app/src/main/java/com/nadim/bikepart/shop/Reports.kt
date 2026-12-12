package com.nadim.bikepart.shop

import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.time.LocalDate
import java.time.ZoneId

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
    val quantityNow: Long, val threshold: Long?,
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
)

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
