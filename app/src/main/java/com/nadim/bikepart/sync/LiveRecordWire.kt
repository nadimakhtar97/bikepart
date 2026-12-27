package com.nadim.bikepart.sync

import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.canonicalLiveJson
import com.nadim.bikepart.shop.requireStableId
import org.json.JSONArray
import org.json.JSONObject

/** Supplied by the verified protocol/membership owner, never from an editable record. */
internal data class LiveSyncSession(val datasetId: String, val epoch: String, val member: ShopMembership)

internal data class LiveRecord(
    val recordKey: String,
    val fields: JSONObject,
    val stamps: Map<String, LiveEditStamp>,
    val deleted: Boolean,
    val dependencies: Set<String>,
)

internal data class LiveCommit(
    val datasetId: String,
    val epoch: String,
    val audience: String,
    val revision: Long,
    val records: List<LiveRecord>,
    val digest: String,
    val payloadJson: String,
    val stockInitializations: List<LiveStockInitialization> = emptyList(),
)

/** Immutable create-once stock evidence, never an editable field or an LWW balance. */
internal data class LiveStockInitialization(val productId: String, val operationId: String,
    val quantity: Long, val recordedAtMillis: Long) {
    fun json(): JSONObject = JSONObject().put("productId", productId).put("operationId", operationId)
        .put("quantity", quantity.toString()).put("recordedAtMillis", recordedAtMillis.toString())
}

/** Strict decoder for the backend's complete single-inline-chunk public catalog graph. */
internal object LiveRecordWire {
    fun read(payloadJson: String): LiveCommit {
        require(payloadJson.toByteArray(Charsets.UTF_8).size <= 400 * 1024 + 128) { "commit-byte-budget" }
        val json = JSONObject(payloadJson)
        json.liveShape(setOf("schemaVersion", "datasetId", "epoch", "audience", "revision", "operationId", "complete", "chunks", "dependencies", "digest"),
            setOf("stockInitializations"))
        require(json.get("schemaVersion") == 2 && json.get("complete") == true) { "incomplete-commit" }
        val dataset = json.liveId("datasetId")
        val epoch = json.liveId("epoch")
        val operationId = json.liveId("operationId")
        val revision = json.get("revision")
        require(revision is Int || revision is Long) { "invalid-revision" }
        val number = (revision as Number).toLong()
        require(number in 1..9_007_199_254_740_991L) { "invalid-revision" }
        val audience = json.getString("audience")
        require(audience in setOf("public", "private", "cart")) { "unsupported-audience" }
        val digest = json.getString("digest")
        require(digest.matches(Regex("[a-f0-9]{64}"))) { "invalid-digest" }
        val body = JSONObject(json.toString()).apply { remove("digest") }
        require(LocalBackup.hash(canonicalLiveJson(body).toByteArray(Charsets.UTF_8)) == digest) { "digest-mismatch" }
        val chunks = json.getJSONArray("chunks")
        require(chunks.length() == 1) { "unsupported-chunks" }
        val chunk = chunks.getJSONObject(0)
        chunk.liveShape(setOf("id", "changes"))
        require(chunk.get("id") == "0") { "invalid-chunk" }
        val changes = chunk.getJSONArray("changes")
        require(changes.length() in 1..16) { "change-budget" }
        val records = (0 until changes.length()).map { readRecord(changes.getJSONObject(it)) }
        require(records.map { it.recordKey }.distinct().size == records.size) { "duplicate-record" }
        require(when (audience) {
            "private" -> records.all { it.recordKey.startsWith("productCosts-") || it.recordKey.startsWith("openingCosts-") || it.recordKey.startsWith("productPhotos-") }
            "cart" -> records.all { it.recordKey.startsWith("carts-") }
            else -> records.none { it.recordKey.startsWith("productCosts-") || it.recordKey.startsWith("openingCosts-") || it.recordKey.startsWith("productPhotos-") || it.recordKey.startsWith("carts-") }
        }) {
            "private-audience-shape"
        }
        if (audience == "private") records.forEach { record ->
            val type = record.recordKey.substringBefore('-')
            val expected = setOf("products-${record.recordKey.substringAfter('-')}")
            require(record.dependencies == expected) {
                if (type == "productPhotos") "invalid-private-photo-dependency" else "invalid-private-cost-dependency"
            }
        }
        require(json.getJSONArray("dependencies").liveKeys() == records.flatMap { it.dependencies }.toSet()) { "dependency-manifest" }
        val openings = if (json.has("stockInitializations")) {
            val values = json.getJSONArray("stockInitializations")
            require(values.length() == 1) { "opening-budget" }
            val opening = values.getJSONObject(0)
            opening.liveShape(setOf("productId", "operationId", "quantity", "recordedAtMillis"))
            val productId = opening.liveId("productId")
            require(opening.liveId("operationId") == operationId) { "opening-operation-mismatch" }
            val product = records.singleOrNull { it.recordKey == "products-$productId" }
                ?: throw IllegalArgumentException("opening-product-mismatch")
            require(!product.deleted && product.fields.get("archived") == false &&
                product.stamps.values.all { it.operationId == operationId }) { "invalid-opening-product" }
            listOf(LiveStockInitialization(productId, operationId, opening.liveDecimal("quantity"), opening.liveDecimal("recordedAtMillis")))
        } else emptyList()
        return LiveCommit(dataset, epoch, audience, number, records, digest, canonicalLiveJson(json), openings)
    }

    /** Only a marked migration seed or its revision-zero Room copy may lack all field stamps. */
    internal fun readRecord(json: JSONObject, allowUnversioned: Boolean = false): LiveRecord {
        json.liveShape(setOf("recordKey", "fields", "stamps", "deleted", "dependencies"))
        val key = json.getString("recordKey").also(::requireLiveRecordKey)
        val fields = json.getJSONObject("fields")
        val deleted = json.get("deleted")
        require(deleted is Boolean) { "invalid-deletion" }
        val stampsJson = json.getJSONObject("stamps")
        val names = fields.keys().asSequence().toSet()
        val stampsPresent = stampsJson.keys().asSequence().toSet()
        require(stampsPresent == names || stampsPresent == names + "\$deleted" ||
            (allowUnversioned && !deleted && stampsPresent.isEmpty())) { "invalid-stamps" }
        require(!deleted || stampsJson.has("\$deleted")) { "missing-deletion-stamp" }
        val stamps = stampsJson.keys().asSequence().associateWith { field ->
            stampsJson.getJSONObject(field).liveStamp()
        }
        if (!(deleted && fields.length() == 0)) validateLiveFields(key, fields, complete = true)
        return LiveRecord(key, fields, stamps, deleted as Boolean, json.getJSONArray("dependencies").liveKeys())
    }
}

internal fun requireLiveRecordKey(key: String) {
    require(key.substringBefore('-') in setOf("products", "categories", "attributes", "options", "makes", "models", "locations", "templates", "aliases", "productCosts", "openingCosts", "productPhotos", "carts")) { "unsupported-record" }
    requireStableId(key.substringAfter('-'))
}

internal fun JSONObject.liveShape(required: Set<String>, optional: Set<String> = emptySet()) {
    val keys = keys().asSequence().toSet()
    require(keys.containsAll(required) && (keys - required - optional).isEmpty()) { "invalid-shape" }
}

internal fun JSONObject.liveId(key: String): String = (get(key) as? String
    ?: throw IllegalArgumentException("invalid-identity")).also(::requireStableId)

internal fun JSONObject.liveDecimal(key: String): Long {
    val text = get(key) as? String ?: throw IllegalArgumentException("invalid-decimal")
    require(text.matches(Regex("0|[1-9][0-9]*"))) { "invalid-decimal" }
    return requireNotNull(text.toLongOrNull()) { "invalid-decimal" }
}

internal fun JSONObject.liveStamp(): LiveEditStamp {
    liveShape(setOf("editedAtMillis", "counter", "actorId", "operationId"))
    val actor = getString("actorId")
    require(actor.matches(Regex("[A-Za-z0-9_:.@-]{1,128}"))) { "invalid-actor" }
    return LiveEditStamp(liveDecimal("editedAtMillis"), liveDecimal("counter"), actor, liveId("operationId"))
}

private fun JSONObject.liveText(key: String, allowBlank: Boolean) {
    val text = get(key) as? String ?: throw IllegalArgumentException("invalid-text")
    require(text.length <= 4096 && (allowBlank || text.isNotBlank())) { "invalid-text" }
}

private fun JSONArray.liveKeys(): Set<String> {
    val keys = (0 until length()).map {
        (get(it) as? String ?: throw IllegalArgumentException("invalid-dependency")).also(::requireLiveRecordKey)
    }
    require(keys.none { it.startsWith("productCosts-") || it.startsWith("openingCosts-") }) { "private-dependency" }
    require(keys.size <= 16 && keys.distinct().size == keys.size) { "dependency-budget" }
    return keys.toSet()
}
