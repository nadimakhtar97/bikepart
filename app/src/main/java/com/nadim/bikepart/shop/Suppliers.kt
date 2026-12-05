package com.nadim.bikepart.shop

import org.json.JSONObject

data class Supplier(
    val id: String,
    val name: String,
    val contact: String = "",
    val notes: String = "",
    val retired: Boolean = false,
)

/** Deterministic conflict-free timestamp + tie-breaker for mutable catalog metadata fields. */
data class LwwStamp(
    val updatedAtMillis: Long,
    val actorUid: String,
    val operationId: String,
) : Comparable<LwwStamp> {
    override fun compareTo(other: LwwStamp): Int =
        compareValuesBy(this, other, LwwStamp::updatedAtMillis, LwwStamp::actorUid, LwwStamp::operationId)

    fun toJson(): JSONObject = JSONObject()
        .put("updatedAtMillis", updatedAtMillis)
        .put("actorUid", actorUid)
        .put("operationId", operationId)

    fun toMap(): Map<String, Any> = mapOf(
        "updatedAtMillis" to updatedAtMillis,
        "actorUid" to actorUid,
        "operationId" to operationId,
    )

    companion object {
        fun fromJson(json: JSONObject): LwwStamp? {
            if (!json.has("updatedAtMillis") || !json.has("actorUid") || !json.has("operationId")) return null
            val millis = json.optLong("updatedAtMillis", -1L)
            if (millis < 0L) return null
            val actor = json.optString("actorUid", "")
            val op = json.optString("operationId", "")
            if (op.isBlank()) return null
            return LwwStamp(millis, actor, op)
        }

        fun fromMap(map: Map<*, *>?): LwwStamp? {
            if (map == null) return null
            val millis = (map["updatedAtMillis"] as? Number)?.toLong() ?: return null
            val actor = map["actorUid"] as? String ?: return null
            val op = map["operationId"] as? String ?: return null
            if (millis < 0L || op.isBlank()) return null
            return LwwStamp(millis, actor, op)
        }
    }
}

internal fun LwwStamp.winsOver(other: LwwStamp?): Boolean = other == null || this > other

internal object LwwCatalogFields {
    val productDetailsLwwFields = setOf(
        "title",
        "description",
        "unitOfMeasure",
        "supplierId",
        "supplierPartNumber",
        "models",
    )

    val productTopLevelLwwFields = setOf(
        "threshold",
        "locations",
    )

    val supplierLwwFields = setOf(
        "name",
        "contact",
        "notes",
        "retired",
    )

    fun isProductDetailLwwField(field: String): Boolean = field in productDetailsLwwFields
    fun isProductTopLevelLwwField(field: String): Boolean = field in productTopLevelLwwFields
    fun isSupplierLwwField(field: String): Boolean = field in supplierLwwFields
}
