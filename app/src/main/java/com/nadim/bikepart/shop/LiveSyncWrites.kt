package com.nadim.bikepart.shop

import com.nadim.bikepart.sync.LiveClockState
import com.nadim.bikepart.sync.issueLiveEditStamp
import com.nadim.bikepart.sync.liveFieldDependencies
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * Complete cart-draft aggregate. Kept unbound until explicit enrollment; cart upload and apply
 * belong to a later card.
 */
internal suspend fun ShopDao.queueLiveCartEdit(
    cartId: String,
    number: Long,
    customer: String,
    lines: List<CartLineRow>,
    originDeviceId: String,
    originLabel: String,
    editVersion: Long,
    terminal: Boolean,
    actorUid: String,
    operation: String,
    groups: Set<String>? = null,
    firstSave: Boolean = false,
) {
    require(actorUid.isNotBlank())
    val fields = JSONObject()
        .put("cartId", cartId)
        .put("number", number.toString())
        .put("customer", customer)
        .put("lines", JSONArray().apply {
            lines.sortedBy { it.productId }.forEach { line ->
                put(JSONObject().put("productId", line.productId)
                    .put("quantity", line.quantity.toString())
                    .put("quotedPriceRupees", line.quotedPriceRupees.toString()))
            }
        })
        .put("originDeviceId", originDeviceId)
        .put("originLabel", originLabel)
        .put("editVersion", editVersion.toString())
        .put("terminal", terminal)
    val change = JSONObject().put("audience", "cart").put("recordKey", "carts-$cartId")
        .put("fields", fields).put("dependencies", JSONArray())
    if (groups != null) change.put("groups", JSONArray(groups.sorted()))
    val changes = JSONArray().put(change)
    val kind = if (terminal) "delete" else if (firstSave || editVersion == 0L) "create" else "edit"
    initializeLiveSyncClock(LiveSyncClockRow(deviceId = UUID.randomUUID().toString()))
    val clock = requireNotNull(liveSyncClock())
    val (stamp, nextClock) = issueLiveEditStamp(
        LiveClockState(clock.lastIssuedMillis, clock.counter, clock.serverTimeOffsetMillis),
        System.currentTimeMillis(), actorUid, operation,
    )
    val datasetId = requireNotNull(datasetId())
    val payload = canonicalLiveJson(JSONObject()
        .put("schemaVersion", 2).put("datasetId", datasetId).put("epoch", JSONObject.NULL)
        .put("operationId", operation).put("actorUid", actorUid).put("deviceId", clock.deviceId)
        .put("kind", kind).put("editedAtMillis", stamp.editedAtMillis.toString())
        .put("counter", stamp.counter.toString()).put("changes", changes))
    putLiveSyncClock(clock.copy(lastIssuedMillis = nextClock.lastIssuedMillis, counter = nextClock.counter))
    enqueueLiveSync(LiveSyncOutboxRow(operation, datasetId, null, actorUid, clock.deviceId, kind,
        stamp.editedAtMillis, stamp.counter, payload, LocalBackup.hash(payload.toByteArray(Charsets.UTF_8)),
        state = "awaiting-enrollment"))
}

internal suspend fun ShopDao.markLiveCartTerminal(cartId: String, acceptedRevision: Long) {
    putLiveRecordVersion(LiveRecordVersionRow(
        audience = "cart",
        recordKey = "carts-$cartId",
        payloadJson = canonicalLiveJson(JSONObject().put("cartId", cartId).put("terminal", true)),
        groupStampsJson = "{}",
        tombstone = true,
        acceptedRevision = acceptedRevision,
    ))
}

/**
 * Bounded public catalog capture. Kept unbound until explicit v2 enrollment: neither the legacy
 * uploader nor a later arbitrary sign-in may adopt these intents. No network work here.
 */
internal suspend fun ShopDao.queueLiveProductEdit(
    before: ShopSnapshot,
    after: ShopSnapshot,
    actorUid: String,
    operation: String,
    includePrivateCost: Boolean,
) {
    require(actorUid.isNotBlank())
    require(before.datasetId == after.datasetId)
    val previous = before.products.associateBy { it.id }
    val changes = JSONArray()
    var lifecycleKind: String? = null
    for (product in after.products.sortedBy { it.id }) {
        val old = previous[product.id]?.liveProductFields()
        val current = product.liveProductFields()
        val fields = JSONObject()
        current.keys().asSequence().sorted().forEach { field ->
            if (old == null || canonicalLiveJson(old.get(field)) != canonicalLiveJson(current.get(field))) {
                fields.put(field, current.get(field))
            }
        }
        if (previous[product.id]?.deleted != null && previous.getValue(product.id).deleted != product.deleted) {
            require(changes.length() == 0 && lifecycleKind == null && fields.length() == 0) { "mixed-lifecycle-operation" }
            lifecycleKind = if (product.deleted) "delete" else "restore"
            changes.put(JSONObject().put("audience", "public").put("recordKey", "products-${product.id}")
                .put("fields", JSONObject()).put("dependencies", JSONArray()))
        } else if (fields.length() > 0) {
            require(lifecycleKind == null) { "mixed-lifecycle-operation" }
            changes.put(JSONObject().put("audience", "public").put("recordKey", "products-${product.id}")
                .put("fields", fields).put("dependencies", JSONArray(com.nadim.bikepart.sync.liveFieldDependencies("products-${product.id}", fields).sorted())))
        }
    }
    val created = after.products.filter { it.id !in previous }.singleOrNull()?.takeIf { changes.length() == 1 }
    for (product in after.products.sortedBy { it.id }) {
        val old = previous[product.id] ?: continue // Product creation has its own bounded command contract.
        if (includePrivateCost && old.buyingPriceRupees != product.buyingPriceRupees) {
            changes.put(JSONObject().put("audience", "private").put("recordKey", "productCosts-${product.id}")
                .put("fields", JSONObject().put("buyingPrice", product.buyingPriceRupees.toString()))
                .put("dependencies", JSONArray(listOf("products-${product.id}"))))
        }
    }
    val oldCategories = before.categories.associateBy { it.id }
    val categoryPositions = categories().associate { it.id to it.position }
    for (category in after.categories) {
        val old = oldCategories[category.id]
        val fields = JSONObject()
        if (old == null || old.name != category.name) fields.put("name", category.name)
        // Local category creation assigns a position; a name-sort shift is not a move.
        if (old == null)
            fields.put("position", categoryPositions.getValue(category.id).toString())
        if (old != null && old.deleted != category.deleted) {
            require(lifecycleKind == null && changes.length() == 0 && fields.length() == 0) { "mixed-lifecycle-operation" }
            lifecycleKind = if (category.deleted) "delete" else "restore"
            changes.put(JSONObject().put("audience", "public").put("recordKey", "categories-${category.id}")
                .put("fields", JSONObject()).put("dependencies", JSONArray()))
        } else if (fields.length() != 0) {
            require(lifecycleKind == null) { "mixed-lifecycle-operation" }
            changes.put(JSONObject().put("audience", "public").put("recordKey", "categories-${category.id}")
                .put("fields", fields).put("dependencies", JSONArray()))
        }
    }
    val oldAttributes = before.attributes.associateBy { it.id }
    for (attribute in after.attributes.sortedBy { it.id }) {
        val old = oldAttributes[attribute.id]?.liveFields()
        val current = attribute.liveFields()
        val fields = JSONObject()
        current.keys().asSequence().sorted().forEach { field ->
            if (old == null || canonicalLiveJson(old.get(field)) != canonicalLiveJson(current.get(field))) fields.put(field, current.get(field))
        }
        if (fields.length() != 0) {
            require(lifecycleKind == null) { "mixed-lifecycle-operation" }
            changes.put(JSONObject().put("audience", "public").put("recordKey", "attributes-${attribute.id}")
                .put("fields", fields).put("dependencies", JSONArray(listOf("categories-${attribute.categoryId}") +
                    listOfNotNull(attribute.productId?.let { "products-$it" }))))
        }
    }
    val oldOptions = before.options.associateBy { it.id }
    for (option in after.options.sortedBy { it.id }) {
        val old = oldOptions[option.id]?.liveFields()
        val current = option.liveFields()
        val fields = JSONObject()
        current.keys().asSequence().sorted().forEach { field ->
            if (old == null || canonicalLiveJson(old.get(field)) != canonicalLiveJson(current.get(field))) fields.put(field, current.get(field))
        }
        if (fields.length() != 0) {
            require(lifecycleKind == null) { "mixed-lifecycle-operation" }
            changes.put(JSONObject().put("audience", "public").put("recordKey", "options-${option.id}")
                .put("fields", fields).put("dependencies", JSONArray(listOf("attributes-${option.definitionId}"))))
        }
    }
    val oldLookups = buildMap<String, JSONObject> {
        before.makes.forEach { put("makes-${it.id}", JSONObject().put("name", it.name).put("retired", it.retired)) }
        before.models.forEach { put("models-${it.id}", JSONObject().put("makeId", it.makeId).put("name", it.name).put("retired", it.retired)) }
        before.locations.forEach { put("locations-${it.id}", JSONObject().put("name", it.name).put("retired", it.retired)) }
    }
    val lookups = buildMap<String, JSONObject> {
        after.makes.forEach { put("makes-${it.id}", JSONObject().put("name", it.name).put("retired", it.retired)) }
        after.models.forEach { put("models-${it.id}", JSONObject().put("makeId", it.makeId).put("name", it.name).put("retired", it.retired)) }
        after.locations.forEach { put("locations-${it.id}", JSONObject().put("name", it.name).put("retired", it.retired)) }
    }
    for ((key, current) in lookups.toSortedMap()) {
        val old = oldLookups[key]
        val fields = JSONObject()
        current.keys().forEach { field ->
            if (old == null || canonicalLiveJson(old.get(field)) != canonicalLiveJson(current.get(field))) fields.put(field, current.get(field))
        }
        if (fields.length() != 0) {
            require(lifecycleKind == null) { "mixed-lifecycle-operation" }
            changes.put(JSONObject().put("audience", "public").put("recordKey", key).put("fields", fields)
                .put("dependencies", JSONArray(if (current.has("makeId")) listOf("makes-${current.getString("makeId")}") else emptyList<String>())))
        }
    }
    val oldTemplates = before.templates.associateBy { it.id }
    for (template in after.templates.sortedBy { it.id }) {
        val old = oldTemplates[template.id]?.let { templateLiveFields(it) }
        val current = templateLiveFields(template)
        val fields = JSONObject()
        if (old == null || canonicalLiveJson(old.get("catalog")) != canonicalLiveJson(current.get("catalog"))) fields.put("catalog", current.get("catalog"))
        if (old == null || old.optBoolean("retired") != template.retired) fields.put("retired", template.retired)
        if (fields.length() != 0) {
            require(lifecycleKind == null) { "mixed-lifecycle-operation" }
            changes.put(JSONObject().put("audience", "public").put("recordKey", "templates-${template.id}").put("fields", fields)
                .put("dependencies", JSONArray(liveFieldDependencies("templates-${template.id}", fields).sorted())))
        }
    }
    val oldAliases = before.barcodeAliases.associateBy { it.namespace to it.code }
    var newAlias = false
    for (alias in after.barcodeAliases.sortedWith(compareBy({ it.namespace }, { it.code }))) {
        val old = oldAliases[alias.namespace to alias.code]
        if (old != null && old.target == alias.target) continue
        require(lifecycleKind == null) { "mixed-lifecycle-operation" }
        if (old == null) newAlias = true
        val key = "aliases-${liveAliasId(alias.namespace, alias.code)}"
        val fields = JSONObject().put("namespace", alias.namespace).put("code", alias.code)
            .put("targetKind", alias.target.kind.name).put("targetId", alias.target.id)
        changes.put(JSONObject().put("audience", "public").put("recordKey", key).put("fields", fields)
            .put("dependencies", JSONArray(liveFieldDependencies(key, fields).sorted())))
    }
    if (changes.length() == 0) return
    val kind = lifecycleKind ?: if (created != null) "create-product"
        else if (newAlias || after.categories.any { it.id !in oldCategories } || after.attributes.any { it.id !in oldAttributes } ||
            after.options.any { it.id !in oldOptions } || lookups.keys.any { it !in oldLookups } || after.templates.any { it.id !in oldTemplates }) "create" else "edit"
    enqueueCatalogCapture(after.datasetId, actorUid, operation, kind, changes, created?.let { after.openings[it.id] })
    if (includePrivateCost && created != null && kind == "create-product") {
        // The bounded public create command must never contain private amounts. Capture the
        // initial current price and immutable historical opening cost in a separate private
        // edit, within the same Room transaction. It binds only after the public create settles.
        val dependency = JSONArray(listOf("products-${created.id}"))
        val privateChanges = JSONArray().put(JSONObject().put("audience", "private")
            .put("recordKey", "productCosts-${created.id}")
            .put("fields", JSONObject().put("buyingPrice", created.buyingPriceRupees.toString()))
            .put("dependencies", dependency))
        after.openings[created.id]?.let { opening ->
            check(opening.quantity > 0)
            privateChanges.put(JSONObject().put("audience", "private").put("recordKey", "openingCosts-${created.id}")
                .put("fields", JSONObject().put("openingOperationId", operation)
                    .put("buyingPrice", opening.buyingPriceRupees.toString()))
                .put("dependencies", dependency))
        }
        enqueueCatalogCapture(after.datasetId, actorUid, UUID.randomUUID().toString(), "edit", privateChanges)
    }
}

/** Capture one stock-affecting catalog command in the primary transaction.
 * The caller signs this exact v2 envelope inside the primary stock envelope.
 * No independent catalog outbox entry is created for the stock operation. */
internal suspend fun ShopDao.capturePrimaryCatalog(
    datasetId: String, epoch: String, actorUid: String, operationId: String,
    kind: String, productId: String, fields: JSONObject, extraChanges: List<JSONObject> = emptyList(),
): JSONObject {
    initializeLiveSyncClock(LiveSyncClockRow(deviceId = UUID.randomUUID().toString()))
    val clock = requireNotNull(liveSyncClock())
    val now = System.currentTimeMillis()
    val (stamp, nextClock) = issueLiveEditStamp(
        LiveClockState(clock.lastIssuedMillis, clock.counter, clock.serverTimeOffsetMillis),
        now, actorUid, operationId,
    )
    require(stamp.editedAtMillis <= Math.addExact(Math.addExact(now, clock.serverTimeOffsetMillis ?: 0L), 300_000L)) { "catalog-clock-ahead" }
    requireStableId(productId)
    requireStableId(operationId)
    val key = "products-$productId"
    val dependencies = liveFieldDependencies(key, fields).sorted()
    // Match the server's bounded v2 command before committing an immutable
    // primary journal entry. A permanently rejected opening would block sales.
    require(dependencies.size <= 16) { "catalog-dependency-budget" }
    val change = JSONObject().put("audience", "public").put("recordKey", key)
        .put("fields", fields).put("dependencies", JSONArray(dependencies))
    val body = JSONObject().put("schemaVersion", 2).put("datasetId", datasetId).put("epoch", epoch)
        .put("kind", kind).put("operationId", operationId).put("actorUid", actorUid).put("deviceId", clock.deviceId)
        .put("editedAtMillis", stamp.editedAtMillis.toString()).put("counter", stamp.counter.toString())
        .put("changes", JSONArray().put(change).also { changes -> extraChanges.forEach { changes.put(it) } })
    require(extraChanges.size < 16 && canonicalLiveJson(body).encodeToByteArray().size <= 100 * 1024) { "catalog-change-budget" }
    putLiveSyncClock(clock.copy(lastIssuedMillis = nextClock.lastIssuedMillis, counter = nextClock.counter))
    return body
}

/** Product-owned definitions and options are part of the same signed opening.
 * They are public catalog metadata, never private photo or cost evidence. */
internal fun primaryCatalogCustomChanges(draft: CatalogDraft, productId: String): List<JSONObject> = buildList {
    fun addChange(key: String, fields: JSONObject) {
        require(liveFieldDependencies(key, fields).size <= 16)
        add(JSONObject().put("audience", "public").put("recordKey", key).put("fields", fields)
            .put("dependencies", JSONArray(liveFieldDependencies(key, fields).sorted())))
    }
    for (field in draft.customFields) {
        addChange("attributes-${field.id}", CategoryAttribute(field.id, draft.categoryId, field.name,
            field.type, field.required, field.unit, productId).liveFields())
        for (option in field.options) addChange("options-${option.id}", option.liveFields())
    }
}

internal suspend fun ShopDao.queuePrimaryOpeningCosts(productId: String, actorUid: String,
    openingOperationId: String, quantity: Long, cost: Long) {
    val dependency = JSONArray(listOf("products-$productId"))
    val changes = JSONArray().put(JSONObject().put("audience", "private")
        .put("recordKey", "productCosts-$productId")
        .put("fields", JSONObject().put("buyingPrice", cost.toString())).put("dependencies", dependency))
    if (quantity > 0) changes.put(JSONObject().put("audience", "private")
        .put("recordKey", "openingCosts-$productId")
        .put("fields", JSONObject().put("openingOperationId", openingOperationId)
            .put("buyingPrice", cost.toString())).put("dependencies", dependency))
    enqueueCatalogCapture(requireNotNull(datasetId()), actorUid, UUID.randomUUID().toString(), "edit", changes)
}

/** An arrival may update catalog prices, but those are metadata, not a
 * stock writer. Capture only the changed price fields rather than scanning
 * the full catalog. Buying price is only included for an Admin caller. */
internal suspend fun ShopDao.queuePrimaryArrivalMetadata(
    productId: String, actorUid: String, operation: String, sellingPrice: Long?, buyingPrice: Long?,
) {
    val changes = JSONArray()
    sellingPrice?.let {
        changes.put(JSONObject().put("audience", "public").put("recordKey", "products-$productId")
            .put("fields", JSONObject().put("priceRupees", it.toString())).put("dependencies", JSONArray()))
    }
    buyingPrice?.let {
        changes.put(JSONObject().put("audience", "private").put("recordKey", "productCosts-$productId")
            .put("fields", JSONObject().put("buyingPrice", it.toString()))
            .put("dependencies", JSONArray(listOf("products-$productId"))))
    }
    if (changes.length() > 0) enqueueCatalogCapture(requireNotNull(datasetId()), actorUid, operation, "edit", changes)
}

/** Assign a unique immutable stamp and leave dependent requests held until enrollment proves their parent. */
private suspend fun ShopDao.enqueueCatalogCapture(
    datasetId: String, actorUid: String, operation: String, kind: String, changes: JSONArray,
    opening: OpeningStock? = null,
) {
    initializeLiveSyncClock(LiveSyncClockRow(deviceId = UUID.randomUUID().toString()))
    val clock = requireNotNull(liveSyncClock())
    val (stamp, nextClock) = issueLiveEditStamp(
        LiveClockState(clock.lastIssuedMillis, clock.counter, clock.serverTimeOffsetMillis),
        System.currentTimeMillis(), actorUid, operation,
    )
    if (kind == "create-product") {
        // Capture original opening event, never the mutable balance or its private price.
        changes.getJSONObject(0).getJSONObject("fields").put("openingStock", JSONObject()
            .put("quantity", (opening?.quantity ?: 0L).toString())
            .put("recordedAtMillis", (opening?.recordedAt ?: stamp.editedAtMillis).toString()))
    }
    val payload = canonicalLiveJson(JSONObject()
        .put("schemaVersion", 2).put("datasetId", datasetId).put("epoch", JSONObject.NULL)
        .put("operationId", operation).put("actorUid", actorUid).put("deviceId", clock.deviceId)
        .put("kind", kind).put("editedAtMillis", stamp.editedAtMillis.toString())
        .put("counter", stamp.counter.toString()).put("changes", changes))
    putLiveSyncClock(clock.copy(lastIssuedMillis = nextClock.lastIssuedMillis, counter = nextClock.counter))
    val captured = LiveSyncOutboxRow(operation, datasetId, null, actorUid, clock.deviceId, kind,
        stamp.editedAtMillis, stamp.counter, payload, LocalBackup.hash(payload.toByteArray(Charsets.UTF_8)),
        state = "awaiting-enrollment")
    val enrollment = liveSyncEnrollment(datasetId, actorUid)
    val eligible = enrollment != null && runCatching { readLiveProductCapture(captured) }.getOrNull()?.let {
        hasLiveProductBaseline(captured, it, enrollment)
    } == true
    val queued = if (eligible) {
        val bound = canonicalLiveJson(JSONObject(payload).put("epoch", requireNotNull(enrollment).epoch))
        captured.copy(epoch = enrollment.epoch, payloadJson = bound,
            payloadDigest = LocalBackup.hash(bound.toByteArray(Charsets.UTF_8)), state = "pending")
    } else captured
    enqueueLiveSync(queued)
}

private fun AttributeOption.liveFields(): JSONObject = JSONObject()
    .put("definitionId", definitionId).put("name", name).put("retired", retired)

private fun CategoryAttribute.liveFields(): JSONObject = JSONObject()
    .put("owner", JSONObject().put("categoryId", categoryId).put("productId", productId ?: JSONObject.NULL))
    .put("name", name).put("type", type.name).put("required", required).put("unit", unit).put("retired", retired)

internal fun Product.liveProductFields(): JSONObject = JSONObject()
    .put("fitments", JSONArray(modelIds.sorted())).put("locations", JSONArray(locationIds.sorted()))
    .put("sku", sku).put("title", title).put("description", description)
    .put("priceRupees", priceRupees.toString()).put("threshold", lowStockThreshold?.toString() ?: JSONObject.NULL)
    .put("archived", archived)
    .put("categoryAttributes", JSONObject().put("categoryId", categoryId)
        .put("attributes", JSONObject().apply {
            attributes.toSortedMap().forEach { (id, value) -> put(id, when (value) {
                is AttributeValue.Text -> JSONObject().put("text", value.text)
                is AttributeValue.Decimal -> JSONObject().put("decimal", value.exact)
                is AttributeValue.Choices -> JSONObject().put("choices", JSONArray(value.optionIds.sorted()))
            }) }
        }).put("historicalAttributes", JSONArray(historicalAttributes.sortedBy { it.id }.map { historical ->
            JSONObject().put("id", historical.id).put("definitionId", historical.definitionId)
                .put("value", when (val value = historical.value) {
                    is AttributeValue.Text -> JSONObject().put("text", value.text)
                    is AttributeValue.Decimal -> JSONObject().put("decimal", value.exact)
                    is AttributeValue.Choices -> JSONObject().put("choices", JSONArray(value.optionIds.sorted()))
                })
        })))

private fun templateLiveFields(template: ProductTemplate): JSONObject = JSONObject()
    .put("catalog", JSONObject(template.catalog.encode()).apply { remove("photo") })
    .put("retired", template.retired)

/** Stable object ordering; array order is business data and must not be sorted. */
internal fun canonicalLiveJson(value: Any?): String = when (value) {
    null, JSONObject.NULL -> "null"
    is JSONObject -> value.keys().asSequence().sorted().joinToString(",", "{", "}") {
        quoteLiveJson(it) + ":" + canonicalLiveJson(value.get(it))
    }
    is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonicalLiveJson(value.get(it)) }
    is String -> quoteLiveJson(value)
    is Boolean, is Int, is Long -> value.toString()
    else -> throw IllegalArgumentException("Unsupported live intent value")
}

/** Match Node JSON.stringify: Android JSONObject.quote also escapes forward slashes. */
private fun quoteLiveJson(text: String): String = buildString {
    append('"')
    var index = 0
    while (index < text.length) {
        val char = text[index]
        when (char) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\b' -> append("\\b")
            '\t' -> append("\\t")
            '\n' -> append("\\n")
            '\u000C' -> append("\\f")
            '\r' -> append("\\r")
            else -> when {
                char.isHighSurrogate() && index + 1 < text.length && text[index + 1].isLowSurrogate() -> {
                    append(char)
                    append(text[++index])
                }
                char.code < 0x20 || char.isSurrogate() -> append("\\u" + char.code.toString(16).padStart(4, '0'))
                else -> append(char)
            }
        }
        index++
    }
    append('"')
}

internal fun requireStableId(id: String) {
    require(UUID.fromString(id).toString() == id) { "Invalid catalog identity" }
}
