package com.nadim.bikepart.shop

internal data class StockHistoryCursor(val revision: Long, val operationId: String)

internal data class StockHistoryPage<T>(val rows: List<T>, val next: StockHistoryCursor?)

internal const val STOCK_HISTORY_PAGE_SIZE = 20

internal fun <Row, Entry> List<Row>.toStockHistoryPage(
    cursor: (Row) -> StockHistoryCursor,
    entry: (Row) -> Entry,
): StockHistoryPage<Entry> {
    val next = if (size > STOCK_HISTORY_PAGE_SIZE) cursor(this[STOCK_HISTORY_PAGE_SIZE - 1]) else null
    return StockHistoryPage(take(STOCK_HISTORY_PAGE_SIZE).map(entry), next)
}
