package com.nadim.bikepart.shop

import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal data class SalesFilter(
    val zone: ZoneId,
    val from: LocalDate? = null,
    val until: LocalDate? = null,
    val query: String = "",
    val cartPrefix: String = "",
    val cartSuffix: String = "",
)

internal data class SaleCursor(val recordedAt: Long, val id: String)

internal data class SaleListEntry(
    val id: String,
    val cartId: String,
    val cartNumber: Long,
    val customer: String,
    val recordedAt: Long,
    val totalRupees: Long,
    val lineCount: Int,
) {
    val cursor get() = SaleCursor(recordedAt, id)
}

internal data class ProductSaleEntry(
    val id: String,
    val cartNumber: Long,
    val recordedAt: Long,
    val quantity: Long,
    val previousBalance: Long,
    val resultingBalance: Long,
)

internal data class ProductSaleHistory(val entries: List<ProductSaleEntry>, val hasOlder: Boolean)

internal data class SaleAmountCount(val totalRupees: Long, val receiptCount: Long)

internal data class SalesDay(
    val date: LocalDate,
    val receipts: List<SaleListEntry>,
    val count: Long,
    val totalRupees: BigInteger,
)

internal data class SalesHistoryWindow(val days: List<SalesDay>, val matchCount: Long, val hasOlder: Boolean) {
    val lastReceipt get() = days.lastOrNull()?.receipts?.lastOrNull()?.cursor
}

internal const val SALES_WINDOW_SIZE = 50

internal class SalesHistoryQuery(private val dao: ShopDao, private val filter: SalesFilter) {
    private val from = filter.from?.startMillis()
    private val before = filter.until?.plusDays(1)?.startMillis()
    private val pattern = filter.query.trim().takeUnless(String::isEmpty)?.let(::literalGlob)

    suspend fun read(after: SaleCursor?, keepThrough: SaleCursor?): SalesHistoryWindow {
        val through = keepThrough ?: after
        val retained = buildList<SaleListEntry> {
            if (through != null) {
                do {
                    val window = window(lastOrNull()?.cursor, through, SALES_WINDOW_SIZE)
                    addAll(window)
                } while (window.size == SALES_WINDOW_SIZE)
            }
        }
        val limit = if (keepThrough == null) SALES_WINDOW_SIZE else 0
        val older = window(through, null, limit + 1)
        val days = (retained + older.take(limit)).groupBy {
            Instant.ofEpochMilli(it.recordedAt).atZone(filter.zone).toLocalDate()
        }.map { (date, receipts) -> summary(date, receipts) }
        val count = dao.matchingSaleCount(from, before, pattern, filter.cartPrefix, filter.cartSuffix)
        return SalesHistoryWindow(days, count, older.size > limit)
    }

    private suspend fun window(after: SaleCursor?, through: SaleCursor?, limit: Int) =
        dao.saleWindow(from, before, pattern, filter.cartPrefix, filter.cartSuffix,
            after?.recordedAt, after?.id, through?.recordedAt, through?.id, limit)

    private suspend fun summary(date: LocalDate, receipts: List<SaleListEntry>): SalesDay {
        val dayStart = date.startMillis()
        val dayEnd = date.plusDays(1).startMillis()
        var count = 0L
        var total = BigInteger.ZERO
        var amount: Long? = null
        do {
            val groups = dao.saleAmounts(dayStart, dayEnd, pattern, filter.cartPrefix, filter.cartSuffix,
                amount, SALES_WINDOW_SIZE)
            groups.forEach { group ->
                count += group.receiptCount
                total += group.totalRupees.toBigInteger() * group.receiptCount.toBigInteger()
            }
            amount = groups.lastOrNull()?.totalRupees
        } while (groups.size == SALES_WINDOW_SIZE)
        return SalesDay(date, receipts, count, total)
    }

    private fun LocalDate.startMillis(): Long = atStartOfDay(filter.zone).toInstant().toEpochMilli()
}

// SQLite GLOB is case-sensitive. Expand each literal character to its Unicode simple-case
// equivalents and protect the GLOB metacharacters. These are bound values, not interpolated SQL.
private fun literalGlob(query: String): String = buildString {
    append('*')
    var index = 0
    while (index < query.length) {
        val codePoint = query.codePointAt(index)
        val key = simpleCaseKey(codePoint)
        val equivalents = alternateCaseForms[key]
        when {
            equivalents != null -> {
                append('[')
                appendCodePoint(key)
                equivalents.forEach { appendCodePoint(it) }
                append(']')
            }
            codePoint == '*'.code || codePoint == '?'.code || codePoint == '['.code -> {
                append('[')
                appendCodePoint(codePoint)
                append(']')
            }
            else -> appendCodePoint(codePoint)
        }
        index += Character.charCount(codePoint)
    }
    append('*')
}

private fun simpleCaseKey(codePoint: Int): Int = Character.toLowerCase(Character.toUpperCase(codePoint))

private val alternateCaseForms by lazy {
    buildMap<Int, MutableList<Int>> {
        for (codePoint in 0..Character.MAX_CODE_POINT) {
            val key = simpleCaseKey(codePoint)
            if (key != codePoint) getOrPut(key) { mutableListOf() }.add(codePoint)
        }
    }
}
