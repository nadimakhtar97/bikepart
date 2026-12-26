package com.nadim.bikepart.shop

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONObject

/** Committed rows outlive the cart, including discard. Null ordinals are local previews only. */
@Entity(tableName = "draft_numbers", indices = [Index(value = ["origin", "day", "ordinal"], unique = true)])
internal data class DraftNumberRow(
    @PrimaryKey val cartId: String,
    val origin: String,
    val day: String,
    val ordinal: Long? = null,
)

internal fun draftDay(millis: Long): String =
    Instant.ofEpochMilli(millis).atZone(ZoneId.of("Asia/Kolkata")).toLocalDate().toString()

internal fun validDraftDay(day: String): Boolean =
    day.length == 10 && runCatching { LocalDate.parse(day).toString() == day }.getOrDefault(false)

/** Called inside the same Room transaction as the first persisted edit. */
internal suspend fun ShopDao.commitDraftNumber(id: String): Boolean {
    val row = draftNumber(id) ?: return false
    if (row.ordinal != null) return false
    val next = Math.addExact(lastDraftNumber(row.origin, row.day) ?: 0L, 1L)
    check(assignDraftNumber(id, next) == 1)
    return true
}

/** Only the opaque receipt payload carries this extension. Keep the indexed receipt unchanged. */
internal fun DraftNumberRow.receiptLabel(): JSONObject = JSONObject()
    .put("version", 1).put("day", day).put("ordinal", requireNotNull(ordinal).toString())

/** Ignore unrecognized display metadata so a confirmed sale can always settle. */
internal fun readDraftNumber(payload: JSONObject, cartId: String): DraftNumberRow? {
    val label = payload.optJSONObject("draftDisplay") ?: return null
    val origin = payload.opt("originDeviceId") as? String ?: return null
    val day = label.opt("day") as? String ?: return null
    val value = label.opt("ordinal") as? String ?: return null
    val ordinal = value.toLongOrNull() ?: return null
    if (label.opt("version") != 1 || origin.isBlank() || !validDraftDay(day) ||
        ordinal !in 1 until Long.MAX_VALUE || ordinal.toString() != value) return null
    return DraftNumberRow(cartId, origin, day, ordinal)
}
