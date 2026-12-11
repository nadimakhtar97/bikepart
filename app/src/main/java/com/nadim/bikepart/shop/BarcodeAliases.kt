package com.nadim.bikepart.shop

import com.nadim.bikepart.R
import java.security.MessageDigest
import org.json.JSONArray

enum class BarcodeTargetKind { Product, Template }
data class BarcodeTarget(val kind: BarcodeTargetKind, val id: String)
data class BarcodeAlias(val namespace: String, val code: String, val target: BarcodeTarget, val revision: Long)
data class BarcodeAssignment(val namespace: String, val code: String, val previousTarget: BarcodeTarget?,
    val target: BarcodeTarget, val recordedAt: Long, val revision: Long)
class BarcodeConflict(val assignment: BarcodeAlias, message: String) : IllegalArgumentException(message)

internal data class BarcodeHistoryPage(val rows: List<BarcodeAssignment>, val next: Long?)
internal const val BARCODE_HISTORY_PAGE_SIZE = 20

internal fun liveAliasId(namespace: String, code: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest(canonicalLiveJson(JSONArray(listOf(namespace, code))).toByteArray(Charsets.UTF_8))
    digest[6] = ((digest[6].toInt() and 0x0f) or 0x50).toByte()
    digest[8] = ((digest[8].toInt() and 0x3f) or 0x80).toByte()
    val hex = digest.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-" +
        "${hex.substring(16, 20)}-${hex.substring(20, 32)}"
}

internal fun BarcodeAliasRow.toAlias() = BarcodeAlias(namespace, code, BarcodeTarget(BarcodeTargetKind.valueOf(kind), targetId), revision)
internal fun BarcodeAssignmentRow.toAssignment() = BarcodeAssignment(namespace, code,
    previousKind?.let { BarcodeTarget(BarcodeTargetKind.valueOf(it), requireNotNull(previousTargetId)) },
    BarcodeTarget(BarcodeTargetKind.valueOf(kind), targetId), recordedAt, revision)

internal fun requireExternalBarcode(context: android.content.Context, namespace: String, code: String) {
    require(namespace.isNotBlank() && !namespace.equals("bikepart", ignoreCase = true)) { context.getString(R.string.the_app_qr_namespace_is_reserved) }
    require(code.isNotEmpty()) { context.getString(R.string.scan_an_external_barcode_first) }
    require(!code.startsWith("bikepart:", ignoreCase = true)) { context.getString(R.string.the_app_qr_namespace_is_reserved) }
}
