package com.nadim.bikepart.sync

import com.nadim.bikepart.shop.AttributeOption
import com.nadim.bikepart.shop.AttributeType
import com.nadim.bikepart.shop.CatalogDraft
import com.nadim.bikepart.shop.DraftField
import com.nadim.bikepart.shop.LiveSyncOutboxRow
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.canonicalLiveJson
import com.nadim.bikepart.shop.readLiveProductCapture
import org.json.JSONArray
import org.json.JSONObject

/** Exact public catalog command from the origin. Parsing validates the same
 * complete v2 wire format as ordinary catalog capture, without persisting or
 * pretending that this unconfirmed command is an accepted public head. */
internal data class SecondaryOpeningCatalog(
    val payload: String,
    val operationId: String,
    val datasetId: String,
    val epoch: String,
    val actorUid: String,
    val draft: CatalogDraft,
    val locationIds: Set<String>,
    val quantity: Long,
    val priceRupees: Long,
    val lowStockThreshold: Long?,
    val recordedAtMillis: Long,
) {
    companion object {
        fun read(payload: String): SecondaryOpeningCatalog {
            require(payload.encodeToByteArray().size <= 100 * 1024)
            val body = JSONObject(payload)
            val id = body.liveId("operationId")
            val dataset = body.liveId("datasetId")
            val epoch = body.liveId("epoch")
            val actor = body.get("actorUid") as String
            val device = body.get("deviceId") as String
            require(body.get("kind") == "create-product" && actor.isNotBlank())
            val capture = readLiveProductCapture(LiveSyncOutboxRow(id, dataset, epoch, actor, device,
                "create-product", body.liveDecimal("editedAtMillis"), body.liveDecimal("counter"), payload,
                LocalBackup.hash(payload.encodeToByteArray())))
            val changes = capture.body.getJSONArray("changes").let { array ->
                (0 until array.length()).map { array.getJSONObject(it) }
            }
            require(changes.all { it.getString("audience") == "public" })
            val product = changes.single { it.getString("recordKey") == "products-$id" }.getJSONObject("fields")
            require(product.getString("sku") == "BP-${id.uppercase(java.util.Locale.ROOT)}" && !product.getBoolean("archived"))
            val group = product.getJSONObject("categoryAttributes")
            val category = group.liveId("categoryId")
            require((group.optJSONArray("historicalAttributes")?.length() ?: 0) == 0)
            val custom = changes.filter { it.getString("recordKey").startsWith("attributes-") }.map { change ->
                val fieldId = change.getString("recordKey").removePrefix("attributes-")
                val fields = change.getJSONObject("fields")
                require(fields.getJSONObject("owner").liveId("productId") == id &&
                    fields.getJSONObject("owner").liveId("categoryId") == category && !fields.getBoolean("retired"))
                val options = changes.filter { it.getString("recordKey").startsWith("options-") &&
                    it.getJSONObject("fields").getString("definitionId") == fieldId }.map { option ->
                    val value = option.getJSONObject("fields")
                    require(!value.getBoolean("retired"))
                    AttributeOption(option.getString("recordKey").removePrefix("options-"), fieldId, value.getString("name"))
                }
                DraftField(fieldId, fields.getString("name"), AttributeType.valueOf(fields.getString("type")),
                    fields.getBoolean("required"), fields.getString("unit"), options)
            }
            val expected = setOf("products-$id") + custom.flatMap { field ->
                listOf("attributes-${field.id}") + field.options.map { "options-${it.id}" }
            }
            require(capture.recordKeys == expected)
            fun ids(array: JSONArray?): Set<String> = if (array == null) emptySet() else (0 until array.length()).map {
                array.getString(it)
            }.toSet()
            val values = group.getJSONObject("attributes").let { attrs ->
                attrs.keys().asSequence().associateWith { readLiveAttributeValue(attrs.getJSONObject(it)) }
            }
            val opening = product.getJSONObject("openingStock")
            return SecondaryOpeningCatalog(payload, id, dataset, epoch, actor,
                CatalogDraft(product.getString("title"), category, product.getString("description"), values, custom,
                    ids(product.optJSONArray("fitments"))), ids(product.optJSONArray("locations")),
                opening.liveDecimal("quantity"), product.liveDecimal("priceRupees"),
                if (product.isNull("threshold")) null else product.liveDecimal("threshold"),
                opening.liveDecimal("recordedAtMillis"))
        }

        fun canonical(body: JSONObject): SecondaryOpeningCatalog = read(canonicalLiveJson(body))
    }
}
