package com.nadim.bikepart.shop

import com.nadim.bikepart.sync.LiveSyncSession
import com.nadim.bikepart.sync.LiveRecordWire
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.liveDecimal
import com.nadim.bikepart.sync.liveShape
import com.nadim.bikepart.sync.requireLiveRecordKey
import com.nadim.bikepart.sync.validateLiveFields
import com.nadim.bikepart.sync.liveFieldDependencies
import org.json.JSONObject

internal val liveExistingProductFields = setOf("title", "description", "priceRupees", "threshold", "categoryAttributes", "fitments", "locations")
internal data class LiveProductCapture(val body: JSONObject, val recordKeys: Set<String>)

/** Capture is immutable. Enrollment may bind its separate epoch column, never rewrite this evidence. */
internal fun readLiveProductCapture(row: LiveSyncOutboxRow): LiveProductCapture {
    require(row.kind in setOf("create", "edit", "create-product", "delete", "restore") && row.actorUid?.isNotBlank() == true && !row.datasetId.isNullOrBlank()) { "unsupported-product-edit" }
    requireStableId(row.operationId)
    requireStableId(requireNotNull(row.datasetId))
    require(LocalBackup.hash(row.payloadJson.toByteArray(Charsets.UTF_8)) == row.payloadDigest) { "intent-digest-mismatch" }
    val body = JSONObject(row.payloadJson)
    body.liveShape(setOf("schemaVersion", "datasetId", "epoch", "operationId", "actorUid", "deviceId", "kind", "editedAtMillis", "counter", "changes"))
    require(body.get("schemaVersion") == 2 && body.get("datasetId") == row.datasetId && body.get("actorUid") == row.actorUid &&
        body.get("operationId") == row.operationId && body.get("deviceId") == row.deviceId && body.get("kind") == row.kind &&
        body.liveDecimal("editedAtMillis") == row.editedAtMillis && body.liveDecimal("counter") == row.counter &&
        (body.isNull("epoch") || body.get("epoch") == row.epoch)) { "intent-identity-mismatch" }
    require(canonicalLiveJson(body) == row.payloadJson) { "noncanonical-intent" }
    val changes = body.getJSONArray("changes")
    require(changes.length() in 1..16) { "change-budget" }
    val keys = linkedSetOf<String>()
    for (index in 0 until changes.length()) {
        val change = changes.getJSONObject(index)
        change.liveShape(setOf("audience", "recordKey", "fields", "dependencies"))
        val key = change.getString("recordKey")
        requireLiveRecordKey(key)
        val audience = change.getString("audience")
        val supported = (audience == "public" && !key.startsWith("productCosts-") && !key.startsWith("openingCosts-") && !key.startsWith("productPhotos-")) ||
            (audience == "private" && row.kind == "edit" &&
                (key.startsWith("productCosts-") || key.startsWith("openingCosts-") || key.startsWith("productPhotos-")))
        require(supported) { "unsupported-product-edit" }
        require(keys.add(key)) { "duplicate-record" }
        val fields = change.getJSONObject("fields")
        if (audience == "private" && key.startsWith("productPhotos-")) {
            validateLiveFields(key, fields, complete = true)
            val dependencies = change.getJSONArray("dependencies")
            require(dependencies.length() == 1 && dependencies.getString(0) == "products-${key.removePrefix("productPhotos-")}") {
                "invalid-private-photo-dependency"
            }
        } else if (audience == "private" && key.startsWith("openingCosts-")) {
            validateLiveFields(key, fields, complete = true)
            val dependencies = change.getJSONArray("dependencies")
            require(dependencies.length() == 1 && dependencies.getString(0) == "products-${key.removePrefix("openingCosts-")}") { "invalid-opening-cost-dependency" }
        } else if (audience == "private") {
            fields.liveShape(setOf("buyingPrice"))
            fields.liveDecimal("buyingPrice")
            val dependencies = change.getJSONArray("dependencies")
            require(dependencies.length() == 1 && dependencies.getString(0) == "products-${key.removePrefix("productCosts-")}") { "invalid-private-cost-dependency" }
        } else if (row.kind in setOf("delete", "restore")) {
            require(changes.length() == 1 && (key.startsWith("products-") || key.startsWith("categories-")) && fields.length() == 0 &&
                change.getJSONArray("dependencies").length() == 0) { "invalid-product-lifecycle" }
        } else if (row.kind == "create-product") validateCreatedFields(row, key, fields, change)
        else if (key.startsWith("aliases-")) {
            require(row.kind in setOf("create", "edit") && fields.length() > 0) { "unsupported-alias-operation" }
            validateLiveFields(key, fields, complete = true)
            val expected = liveFieldDependencies(key, fields)
            val dependencies = change.getJSONArray("dependencies")
            require(expected.size == 1 && dependencies.length() == 1 && dependencies.getString(0) in expected) {
                "invalid-alias-dependency"
            }
        }
        else if (key.substringBefore('-') in setOf("attributes", "options", "makes", "models", "locations", "templates")) {
            require(row.kind in setOf("create", "edit")) { "unsupported-schema-operation" }
            require(fields.length() > 0) { "empty-schema-edit" }
            validateLiveFields(key, fields, complete = false)
        }
        else if (key.startsWith("categories-")) {
            fields.liveShape(if (row.kind == "create") setOf("name", "position") else emptySet(), setOf("name", "position"))
            require(fields.length() > 0) { "empty-category-edit" }
            if (fields.has("name")) require(fields.get("name") is String && fields.getString("name").isNotBlank() &&
                fields.getString("name").length <= 4096) { "invalid-text" }
            if (fields.has("position")) require(fields.liveDecimal("position") <= Int.MAX_VALUE) { "invalid-position" }
        }
        else {
            // A schema creation may atomically patch its already accepted product.
            // hasLiveProductBaseline still forbids generic product enrollment.
            require(row.kind in setOf("create", "edit")) { "unsupported-product-create" }
            require(key.startsWith("products-")) { "unsupported-product-edit" }
            fields.liveShape(emptySet(), liveExistingProductFields)
            require(fields.length() > 0) { "empty-product-edit" }
            validateLiveFields(key, fields, complete = false)
        }
        val dependencies = change.getJSONArray("dependencies")
        require(dependencies.length() <= 16) { "dependency-budget" }
        val distinct = hashSetOf<String>()
        for (offset in 0 until dependencies.length()) {
            val dependency = dependencies.get(offset) as? String ?: throw IllegalArgumentException("invalid-dependency")
            requireLiveRecordKey(dependency)
            require(distinct.add(dependency)) { "duplicate-dependency" }
        }
    }
    if (row.kind == "create-product") {
        require(changes.length() in 1..16 && keys.count { it.startsWith("products-") } == 1) { "create-product-budget" }
        val product = (0 until changes.length()).map { changes.getJSONObject(it) }.single { it.getString("recordKey").startsWith("products-") }
        val category = product.getJSONObject("fields").getJSONObject("categoryAttributes").getString("categoryId")
        require(keys.filter { it.startsWith("categories-") }.all { it == "categories-$category" }) { "unrelated-created-category" }
    }
    require(row.payloadJson.toByteArray(Charsets.UTF_8).size <= 100 * 1024) { "request-byte-budget" }
    return LiveProductCapture(body, keys)
}

private fun validateCreatedFields(row: LiveSyncOutboxRow, key: String, fields: JSONObject, change: JSONObject) {
    val business = JSONObject(fields.toString())
    if (key.startsWith("products-")) {
        val opening = business.getJSONObject("openingStock")
        opening.liveShape(setOf("quantity", "recordedAtMillis"))
        opening.liveDecimal("quantity")
        opening.liveDecimal("recordedAtMillis")
        business.remove("openingStock")
        require(business.get("archived") == false) { "unsupported-created-lifecycle" }
    }
    val stamp = JSONObject().put("editedAtMillis", row.editedAtMillis.toString()).put("counter", row.counter.toString())
        .put("actorId", row.actorUid).put("operationId", row.operationId)
    LiveRecordWire.readRecord(JSONObject().put("recordKey", key).put("fields", business).put("deleted", false)
        .put("stamps", JSONObject().apply { business.keys().forEach { put(it, stamp) } })
        .put("dependencies", change.getJSONArray("dependencies")))
}

internal suspend fun ShopDao.enrollLiveProductEdits(shopPath: String, session: LiveSyncSession) {
    require(session.member.allows(ShopPermission.EditProducts)) { "permission-denied" }
    require(shopPath.matches(Regex("shops/[^/]+"))) { "invalid-shop-path" }
    require(datasetId() == session.datasetId) { "dataset-mismatch" }
    requireStableId(session.datasetId)
    requireStableId(session.epoch)
    val device = localOriginDeviceId()
    val existing = liveSyncEnrollment(session.datasetId, session.member.uid)
    val enrollment = LiveSyncEnrollmentRow(session.datasetId, session.member.uid, shopPath, session.epoch, device, System.currentTimeMillis())
    require(existing == null || existing.copy(approvedAtMillis = enrollment.approvedAtMillis) == enrollment) { "enrollment-rebind-blocked" }
    if (existing == null) insertLiveSyncEnrollment(enrollment)
    for (row in liveSyncOutbox().filter { it.datasetId == session.datasetId && it.actorUid == session.member.uid && it.epoch == null && it.state == "awaiting-enrollment" }) {
        val capture = try { readLiveProductCapture(row) } catch (_: IllegalArgumentException) {
            markLiveSyncState(row.operationId, row.payloadDigest, "awaiting-enrollment", "unsupported-product-edit")
            continue
        }
        val privatePhotos = capture.recordKeys.any { it.startsWith("productPhotos-") }
        val privateCosts = capture.recordKeys.any { it.startsWith("productCosts-") || it.startsWith("openingCosts-") }
        if ((privatePhotos || privateCosts) && session.member.role != com.nadim.bikepart.sync.ShopRole.Admin) {
            markLiveSyncState(row.operationId, row.payloadDigest, "awaiting-enrollment",
                if (privatePhotos) "private-photo-requires-admin" else "private-cost-requires-admin")
            continue
        }
        val hasBaseline = hasLiveProductBaseline(row, capture, enrollment)
        if (hasBaseline) bindLiveSync(row.operationId, session.member.uid, session.datasetId, session.epoch, row.payloadDigest)
        else markLiveSyncState(row.operationId, row.payloadDigest, "awaiting-enrollment", "waiting-product-baseline")
    }
}

internal suspend fun ShopDao.hasLiveProductBaseline(row: LiveSyncOutboxRow, capture: LiveProductCapture,
    enrollment: LiveSyncEnrollmentRow): Boolean {
    if (row.deviceId != enrollment.deviceId || row.actorUid != enrollment.actorUid || row.datasetId != enrollment.datasetId) return false
    if (row.kind == "create-product") {
        val changes = capture.body.getJSONArray("changes")
        val change = (0 until changes.length()).map { changes.getJSONObject(it) }.single { it.getString("recordKey").startsWith("products-") }
        val key = change.getString("recordKey")
        val fields = change.getJSONObject("fields")
        val product = product(key.removePrefix("products-")) ?: return false
        if (product.deleted || product.sku != fields.getString("sku") || liveRecordVersion("public", key) != null) return false
        // Finding-bearing creation requires an explicit complete typed set, never strip it.
        if (fitments().any { it.productId == product.id } && !fields.has("fitments") ||
            productLocations().any { it.productId == product.id } && !fields.has("locations")) return false
        val opening = fields.getJSONObject("openingStock")
        val stored = openings(product.id).singleOrNull()
        if (opening.liveDecimal("quantity") == 0L) { if (stored != null) return false }
        else if (stored == null || stored.quantity != opening.liveDecimal("quantity") || stored.recordedAt != opening.liveDecimal("recordedAtMillis")) return false
        val category = "categories-${fields.getJSONObject("categoryAttributes").getString("categoryId")}"
        return category in capture.recordKeys || liveRecordVersion("public", category)?.tombstone == false
    }
    for (key in capture.recordKeys) {
        if (key.startsWith("aliases-")) {
            val change = capture.body.getJSONArray("changes").let { all ->
                (0 until all.length()).map { all.getJSONObject(it) }.single { it.getString("recordKey") == key }
            }
            val fields = change.getJSONObject("fields")
            require(runCatching { validateLiveFields(key, fields, complete = true) }.isSuccess) { "invalid-alias-record" }
            val namespace = fields.getString("namespace")
            val code = fields.getString("code")
            if (key != "aliases-${liveAliasId(namespace, code)}") return false
            val targetKind = fields.getString("targetKind")
            val targetId = fields.getString("targetId")
            val local = barcodeAliases().singleOrNull { it.namespace == namespace && it.code == code } ?: return false
            if (local.kind != targetKind || local.targetId != targetId) return false
            val targetKey = "${if (targetKind == "Product") "products" else "templates"}-$targetId"
            val targetVersion = liveRecordVersion("public", targetKey)
            if (targetKey !in capture.recordKeys && targetVersion?.tombstone != false) return false
            val targetActive = when (targetKind) {
                "Product" -> product(targetId)?.let { !it.deleted } == true
                "Template" -> templates().singleOrNull { it.id == targetId }?.let { !it.retired } == true
                else -> false
            }
            if (!targetActive) return false
            val version = liveRecordVersion("public", key)
            if (row.kind == "create") { if (version != null) return false }
            else if (row.kind == "edit") { if (version == null || version.tombstone) return false }
            else return false
            continue
        }
        if (key.startsWith("openingCosts-")) {
            val productId = key.removePrefix("openingCosts-")
            val product = product(productId) ?: return false
            val accepted = liveRecordVersion("public", "products-$productId") ?: return false
            val opening = liveRecordVersion("public", "openingStock-$productId") ?: return false
            val fields = capture.body.getJSONArray("changes").let { all ->
                (0 until all.length()).map { all.getJSONObject(it) }.single { it.getString("recordKey") == key }.getJSONObject("fields")
            }
            if (product.deleted || accepted.tombstone || opening.tombstone ||
                JSONObject(opening.payloadJson).optString("operationId") != fields.getString("openingOperationId") ||
                openings(productId).singleOrNull()?.quantity?.let { it > 0 } != true) return false
            continue
        }
        if (key.startsWith("productCosts-")) {
            val productId = key.removePrefix("productCosts-")
            val product = product(productId) ?: return false
            val baseline = liveRecordVersion("public", "products-$productId") ?: return false
            if (baseline.tombstone || product.deleted || JSONObject(baseline.payloadJson).optString("sku") != product.sku) return false
            continue
        }
        if (key.startsWith("productPhotos-")) {
            val productId = key.removePrefix("productPhotos-")
            val product = product(productId) ?: return false
            val baseline = liveRecordVersion("public", "products-$productId") ?: return false
            if (product.deleted || baseline.tombstone) return false
            continue
        }
        if (key.substringBefore('-') in setOf("attributes", "options", "makes", "models", "locations")) {
            val id = key.substringAfter('-')
            if (key.startsWith("attributes-")) {
                if (attributes().none { it.id == id }) return false
            } else if (key.startsWith("templates-")) {
                if (templates().none { it.id == id }) return false
            } else if (when (key.substringBefore('-')) {
                "options" -> options().none { it.id == id }
                "makes" -> makes().none { it.id == id }
                "models" -> models().none { it.id == id }
                else -> locations().none { it.id == id }
            }) return false
            val change = capture.body.getJSONArray("changes").let { all ->
                (0 until all.length()).map { all.getJSONObject(it) }.single { it.getString("recordKey") == key }
            }
            val fields = change.getJSONObject("fields")
            val version = liveRecordVersion("public", key)
            if (version == null && runCatching { validateLiveFields(key, fields, complete = true) }.isFailure) return false
            if (version?.tombstone == true) return false
            val dependencies = liveFieldDependencies(key, fields) + change.getJSONArray("dependencies").let { all ->
                (0 until all.length()).map { all.getString(it) }
            }
            if (dependencies.any { it !in capture.recordKeys && liveRecordVersion("public", it) == null }) return false
            continue
        }
        if (key.startsWith("categories-")) {
            val category = categories().singleOrNull { it.id == key.removePrefix("categories-") } ?: return false
            val version = liveRecordVersion("public", key)
            if (row.kind == "create") {
                if (category.deleted || version != null) return false
            } else if (version == null || (row.kind !in setOf("delete", "restore") && (version.tombstone || category.deleted))) return false
            continue
        }
        if (key.startsWith("templates-")) {
            val template = templates().singleOrNull { it.id == key.removePrefix("templates-") } ?: return false
            val version = liveRecordVersion("public", key)
            if (row.kind == "create") {
                if (template.retired || version != null) return false
            } else if (version == null || (version.tombstone || template.retired)) return false
            continue
        }
        val version = liveRecordVersion("public", key) ?: return false
        val product = product(key.removePrefix("products-")) ?: return false
        if (JSONObject(version.payloadJson).optString("sku") != product.sku) return false
        if (row.kind !in setOf("delete", "restore") && (version.tombstone || product.deleted)) return false
    }
    return true
}
