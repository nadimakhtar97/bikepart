package com.nadim.bikepart.receipt

import com.nadim.bikepart.shop.Sale
import com.nadim.bikepart.shop.indianNumber
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** Bare ten-digit Indian mobile numbers are unambiguous; others need an explicit + country code.
 * This validates format, not the existence of a WhatsApp account. Never guess an international country.
 */
internal fun whatsappRecipient(raw: String): String? {
    val input = raw.trim()
    if (input.length !in 8..40 || !input.matches(Regex("\\+?[0-9 ()-]+"))) return null
    val digits = input.filter { it in '0'..'9' }
    if (input.startsWith('+')) {
        if (!digits.matches(Regex("[1-9][0-9]{7,14}"))) return null
        if (digits.startsWith("91") && !digits.matches(Regex("91[6-9][0-9]{9}"))) return null
        return digits
    }
    return digits.takeIf { it.matches(Regex("[6-9][0-9]{9}")) }?.let { "91$it" }
}

internal data class ReceiptShareDocument(val rows: List<String>)
internal data class ReceiptTextRequest(val recipient: String, val message: String)
internal data class CheckoutReceiptShareEvent(val cartId: String, val actorUid: String, val request: ReceiptTextRequest?)

private val receiptDate = DateTimeFormatter.ofPattern("dd MMM uuuu, HH:mm z", Locale.ENGLISH)
private fun amount(rupees: Long) = "₹${indianNumber(rupees)}"
private const val MAX_DOCUMENT_CHARS = 12_000
private const val MAX_DOCUMENT_LINES = 200
private const val MAX_TEXT_CHARS = 4_000

/** Only immutable receipt-facing fields enter either WhatsApp format; no customer PII or internal IDs.
 * Oversized receipts fail closed instead of silently dropping any purchased line.
 */
internal fun receiptShareDocument(sale: Sale, zone: ZoneId = ZoneId.systemDefault()): ReceiptShareDocument? {
    if (sale.lines.size > MAX_DOCUMENT_LINES) return null
    val rows = mutableListOf(
        "BikePart · Cash receipt",
        "Sale ${sale.displayNumber}",
        "Date: ${receiptDate.format(Instant.ofEpochMilli(sale.recordedAt).atZone(zone))}",
        "",
    )
    var chars = rows.sumOf { it.length + 1 }
    for ((index, line) in sale.lines.withIndex()) {
        if (line.title.length > MAX_DOCUMENT_CHARS - chars) return null
        val title = line.title.map { if (it.isISOControl()) ' ' else it }.joinToString("")
        val lineTotal = try { line.totalRupees } catch (_: ArithmeticException) { return null }
        val detail = "${indianNumber(line.quantity)} × ${amount(line.quotedPriceRupees)} = ${amount(lineTotal)}"
        val row = "${index + 1}. $title"
        chars += row.length + detail.length + 2
        if (chars > MAX_DOCUMENT_CHARS) return null
        rows += row
        rows += detail
    }
    rows += listOf("", "Total: ${amount(sale.totalRupees)}",
        "Cash received: ${amount(sale.cashRupees)}", "Change: ${amount(sale.changeRupees)}")
    return ReceiptShareDocument(rows).takeIf { it.rows.sumOf { row -> row.length + 1 } <= MAX_DOCUMENT_CHARS }
}

internal fun receiptTextRequest(sale: Sale, zone: ZoneId = ZoneId.systemDefault()): ReceiptTextRequest? {
    val recipient = whatsappRecipient(sale.customerPhone) ?: return null
    val message = receiptShareDocument(sale, zone)?.rows?.joinToString("\n") ?: return null
    return ReceiptTextRequest(recipient, message).takeIf { message.length <= MAX_TEXT_CHARS }
}

/** In-memory checkout-only signal. No replay or persistence; without an active screen a receipt
 * is still saved, but the cashier can explicitly open WhatsApp again from the receipt.
 */
internal class CheckoutReceiptShareEvents {
    private val _events = MutableSharedFlow<CheckoutReceiptShareEvent>(replay = 0, extraBufferCapacity = 1)
    val events = _events.asSharedFlow()
    private val offered = linkedSetOf<String>()

    fun committed(sale: Sale, consentRecipient: String?, fresh: Boolean, actorUid: String = "") {
        if (!fresh || consentRecipient == null || whatsappRecipient(sale.customerPhone) != consentRecipient) return
        if (!offered.add(sale.id)) return
        // A null request signals a nonfatal preparation failure, never an external launch.
        val request = runCatching { receiptTextRequest(sale) }.getOrNull()
        // Checkout validation prevents retry of an old cart; keep this defensive cache bounded.
        if (offered.size > 128) offered.remove(offered.first())
        _events.tryEmit(CheckoutReceiptShareEvent(sale.cartId, actorUid, request))
    }
}
