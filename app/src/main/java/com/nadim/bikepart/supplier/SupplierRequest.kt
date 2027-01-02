package com.nadim.bikepart.supplier

import com.nadim.bikepart.shop.InventoryReport
import java.text.Normalizer
import java.time.LocalDate
import java.util.Locale

internal enum class ShortageFilter { All, Out, Low }

internal data class SupplierFilter(val query: String = "", val stock: ShortageFilter = ShortageFilter.All) {
    fun matches(row: Shortage): Boolean {
        val term = query.trim()
        return (stock == ShortageFilter.All || stock == row.stock) &&
            (row.title.contains(term, true) || row.fitment.contains(term, true))
    }
}

internal data class Shortage(
    val key: String, val title: String, val fitment: String,
    val stock: ShortageFilter, val balance: Long, val ambiguous: Boolean = false,
) {
    val label = normalized(title) to normalized(fitment)
}

private val whitespace = Regex("[\\p{Z}\\s\\p{Cc}\\p{Cf}]+")
private fun clean(text: String) = text.replace(whitespace, " ").trim()
private fun normalized(text: String) = Normalizer.normalize(clean(text), Normalizer.Form.NFKC).lowercase(Locale.ROOT)

internal fun InventoryReport.shortages(): List<Shortage> {
    val rows = buildList {
        for ((entries, stock) in listOf(outOfStock to ShortageFilter.Out, lowStock to ShortageFilter.Low)) {
            for (row in entries) add(Shortage(
                row.productId, clean(row.title),
                row.fitmentLabels.map(::clean).filter(String::isNotBlank).distinct().sorted().joinToString(", "),
                stock, row.quantityNow,
            ))
        }
    }
    // Determine ambiguity before narrowing to demand-filtered rows.
    val counts = rows.groupingBy { it.label }.eachCount()
    return rows.map { it.copy(ambiguous = counts[it.label] != 1) }
}

/** Recompute the visible IDs from each fresh report, retaining ambiguity from the full shortages. */
internal fun InventoryReport.projectedShortages(projection: (InventoryReport) -> InventoryReport): List<Shortage> {
    val projected = projection(this)
    val ids = (projected.outOfStock.asSequence() + projected.lowStock.asSequence())
        .map { it.productId }.toSet()
    return shortages().filter { it.key in ids }
}

internal fun requestedPieces(text: String): Int? =
    text.takeIf { it.length in 1..10 && it.all { c -> c in '0'..'9' } }?.toIntOrNull()?.takeIf { it > 0 }

// The renderer only accepts these fields. Inventory identifiers never enter the document.
internal data class RequestLine(val title: String, val fitment: String, val pieces: Int)
internal data class SupplierRequest(val lines: List<RequestLine>, val date: LocalDate) {
    val total = lines.sumOf { it.pieces.toLong() }
}

internal fun supplierRequest(
    source: List<Shortage>, filter: SupplierFilter, selected: Map<String, String>, date: LocalDate,
): SupplierRequest? {
    if (selected.isEmpty()) return null
    val counts = source.groupingBy { it.label }.eachCount()
    val seen = mutableSetOf<String>()
    val lines = source.mapNotNull { row ->
        val input = selected[row.key] ?: return@mapNotNull null
        if (!seen.add(row.key) || !filter.matches(row) || row.title.isBlank() || row.ambiguous || counts[row.label] != 1) return null
        RequestLine(row.title, row.fitment, requestedPieces(input) ?: return null)
    }
    return if (lines.size == selected.size) SupplierRequest(lines, date) else null
}

internal fun retainUnchanged(
    old: List<Shortage>, fresh: List<Shortage>, selected: Map<String, String>,
): Map<String, String> {
    val previous = old.associateBy { it.key }
    val current = fresh.associateBy { it.key }
    val counts = fresh.groupingBy { it.label }.eachCount()
    return selected.filterKeys { key ->
        val row = current[key]
        row != null && row == previous[key] && !row.ambiguous && counts[row.label] == 1
    }
}
