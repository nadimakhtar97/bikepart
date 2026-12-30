package com.nadim.bikepart

import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.canonicalLiveJson
import com.nadim.bikepart.sync.LiveSyncSession
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Local emulator fixture only. Write the same immutable catalog envelope
 * as the server, without creating an inventory quantity or checkout authority.
 * The preceding category commit is produced by the real ordinary trigger. */
internal suspend fun seedAcceptedProductFixture(
    generation: String, session: LiveSyncSession, key: String,
    productFields: JSONObject, categoryId: String, revision: Long,
    seed: suspend (String, JSONObject) -> Unit,
) {
    require(generation.startsWith("http://127.0.0.1:") &&
        "/projects/demo-bikepart-permissions/" in generation)
    val operation = UUID.randomUUID().toString()
    val stamp = JSONObject().put("editedAtMillis", System.currentTimeMillis().toString())
        .put("counter", "0").put("actorId", "fixture").put("operationId", operation)
    val stamps = JSONObject().apply { productFields.keys().forEach { put(it, stamp) } }
    val dependencies = JSONArray(listOf("categories-$categoryId"))
    val head = JSONObject().put("recordKey", key).put("fields", productFields).put("stamps", stamps)
        .put("deleted", false).put("dependencies", dependencies)
    fun digest(json: JSONObject) = LocalBackup.hash(canonicalLiveJson(json).toByteArray(Charsets.UTF_8))
    val token = LocalBackup.hash(operation.toByteArray(Charsets.UTF_8))
    val mirror = JSONObject().put("token", token).put("digest", digest(productFields))
    seed("$generation/mirrorTokens/$token", JSONObject().put("digest", digest(productFields))
        .put("recordKey", key).put("audience", "public"))
    seed("$generation/publicHeads/$key", JSONObject(head.toString()).put("mirror", mirror))
    seed("$generation/publicRecords/$key", JSONObject(productFields.toString()).put("_mirror", mirror))
    val body = JSONObject().put("schemaVersion", 2).put("datasetId", session.datasetId).put("epoch", session.epoch)
        .put("revision", revision).put("operationId", operation).put("audience", "public").put("complete", true)
        .put("chunks", JSONArray().put(JSONObject().put("id", "0").put("changes", JSONArray().put(head))))
        .put("dependencies", dependencies)
    body.put("digest", digest(body))
    seed("$generation/publicCommits/${revision.toString().padStart(16, '0')}", body)
    seed("$generation/head/public", JSONObject().put("revision", revision).put("operationId", operation))
}
