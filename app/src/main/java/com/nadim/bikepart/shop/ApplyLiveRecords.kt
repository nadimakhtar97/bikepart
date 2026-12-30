package com.nadim.bikepart.shop

import com.nadim.bikepart.sync.*
import org.json.JSONObject
import org.json.JSONArray

internal class LiveApplyDeferred(val code: String) : IllegalStateException(code)

/** Remote origin only. Caller owns the active Room transaction; never calls writeCatalog. */
internal suspend fun ShopDao.applyLiveRecords(commit: LiveCommit, session: LiveSyncSession,
    verifyPhoto: suspend (PhotoReference) -> Boolean = { false },
): Boolean {
    require(commit.datasetId == session.datasetId && commit.epoch == session.epoch)
    if (commit.audience == "private") return applyLivePrivateRecords(commit, session, verifyPhoto)
    if (commit.audience == "cart") return applyLiveCartRecords(commit, session)
    require(commit.audience == "public")
    return projectLiveRecords(commit.records.map { commit.revision to it }, session,
        commit.stockInitializations.map { it.productId }.toSet())
}

/** Merges complete shared-cart heads with independent header and line-group stamps. */
private suspend fun ShopDao.applyLiveCartRecords(commit: LiveCommit, session: LiveSyncSession): Boolean {
    val projected = commit.records.map { incoming ->
        require(incoming.recordKey.startsWith("carts-")) { "cart-audience-shape" }
        validateLiveFields(incoming.recordKey, incoming.fields, complete = true)
        val cartId = incoming.recordKey.removePrefix("carts-")
        val previous = liveRecordVersion("cart", incoming.recordKey)
        val sold = saleForCart(cartId) != null
        var accepted = mergeLiveAccepted(incoming, previous)
        if ((previous?.tombstone == true || sold) && !accepted.deleted) {
            accepted = accepted.copy(deleted = true)
        }
        validateLiveFields(accepted.recordKey, accepted.fields, complete = true)
        require(accepted.fields.getString("cartId") == cartId) { "invalid-cart-identity" }
        val rows = if (accepted.deleted) emptyList() else {
            val lines = accepted.fields.getJSONArray("lines")
            var total = 0L
            (0 until lines.length()).map { index ->
                val line = lines.getJSONObject(index)
                val productId = line.getString("productId")
                val product = product(productId) ?: throw LiveApplyDeferred("waiting-dependency")
                if (product.deleted) throw LiveApplyDeferred("waiting-dependency")
                val quantity = line.liveDecimal("quantity")
                val price = line.liveDecimal("quotedPriceRupees")
                try {
                    total = Math.addExact(total, Math.multiplyExact(quantity, price))
                } catch (_: ArithmeticException) {
                    throw IllegalArgumentException("cart-total-overflow")
                }
                CartLineRow(cartId, productId, quantity, price)
            }
        }
        Triple(incoming, accepted, rows)
    }
    var changed = false
    for ((incoming, accepted, rows) in projected) {
        val cartId = incoming.recordKey.removePrefix("carts-")
        val existing = cart(cartId)
        // Retain the immutable local offer until its verified server request
        // becomes terminal. A delayed cart head is not a checkout result.
        val frozen = hasFrozenSecondaryCart(cartId)
        if (frozen) {
            // Accepted evidence still advances below; only the draft is frozen.
        } else if (accepted.deleted) {
            if (existing != null) {
                deleteCart(cartId)
                changed = true
            }
        } else {
            val fields = accepted.fields
            val row = CartRow(cartId,
                existing?.number ?: fields.liveDecimal("number"),
                fields.getString("customer"),
                fields.liveDecimal("editVersion"),
                existing?.stockReductions ?: "{}",
                existing?.originDeviceId ?: fields.liveId("originDeviceId"),
                existing?.originLabel ?: fields.getString("originLabel"),
                existing?.customerPhone.orEmpty(), existing?.customerAddress.orEmpty())
            if (existing != row) {
                if (existing == null) insertCart(row) else updateCart(row)
                changed = true
            }
            if (cartLines().filter { it.cartId == cartId } != rows) {
                deleteCartLines(cartId)
                insertCartLines(rows)
                changed = true
            }
        }
        val stamps = JSONObject().apply { accepted.stamps.forEach { (field, stamp) ->
            put(field, JSONObject().put("editedAtMillis", stamp.editedAtMillis.toString())
                .put("counter", stamp.counter.toString()).put("actorId", stamp.actorId)
                .put("operationId", stamp.operationId))
        } }
        putLiveRecordVersion(LiveRecordVersionRow("cart", accepted.recordKey,
            canonicalLiveJson(accepted.fields), canonicalLiveJson(stamps), accepted.deleted, commit.revision))
    }
    return changed
}

/** Private projections are fetched/applied only for a verified Admin audience. */
internal suspend fun ShopDao.applyTrustedSetupPrivate(records: List<com.nadim.bikepart.sync.SetupCatalogVersion>,
    session: LiveSyncSession, verifyPhoto: suspend (PhotoReference) -> Boolean): Boolean {
    var changed = false
    for ((revision, record) in records) {
        changed = applyLivePrivateRecords(LiveCommit(session.datasetId, session.epoch, "private", revision,
            listOf(record), "", ""), session, verifyPhoto, trustedSetup = true) || changed
    }
    return changed
}

private suspend fun ShopDao.applyLivePrivateRecords(commit: LiveCommit, session: LiveSyncSession,
    verifyPhoto: suspend (PhotoReference) -> Boolean, trustedSetup: Boolean = false,
): Boolean {
    require(session.member.role == ShopRole.Admin) { "private-audience-denied" }
    // Preflight the new immutable evidence before applying any record in its private commit.
    // A delayed public opening must not leave a partially applied current-price change.
    commit.records.filter { it.recordKey.startsWith("openingCosts-") }.forEach { verifyLiveOpeningCost(it, trustedSetup) }
    var changed = false
    for (incoming in commit.records) {
        changed = when (incoming.recordKey.substringBefore('-')) {
            "productCosts" -> applyLivePrivateCost(incoming, commit.revision, trustedSetup) || changed
            "openingCosts" -> applyLiveOpeningCost(incoming, commit.revision, trustedSetup) || changed
            "productPhotos" -> applyLivePrivatePhotos(incoming, commit.revision, verifyPhoto, trustedSetup) || changed
            else -> throw IllegalArgumentException("private-audience-shape")
        }
    }
    return changed
}

private suspend fun ShopDao.applyLivePrivateCost(incoming: LiveRecord, revision: Long, trustedSetup: Boolean): Boolean {
    require(incoming.recordKey.startsWith("productCosts-")) { "private-audience-shape" }
    require(incoming.fields.length() == 1 && incoming.fields.has("buyingPrice")) { "invalid-private-cost" }
    val productId = incoming.recordKey.removePrefix("productCosts-")
    val product = product(productId) ?: throw LiveApplyDeferred("waiting-dependency")
    require(trustedSetup || !product.deleted) { "product-deleted" }
    val accepted = mergeLiveAccepted(incoming, liveRecordVersion("private", incoming.recordKey))
    val buyingPrice = accepted.fields.liveDecimal("buyingPrice")
    var changed = false
    if (product.buyingPriceRupees != buyingPrice) {
        updateProduct(product.copy(buyingPriceRupees = buyingPrice))
        changed = true
    }
    putLiveRecordVersion(LiveRecordVersionRow("private", accepted.recordKey, canonicalLiveJson(accepted.fields),
        acceptedStampsJson(accepted), accepted.deleted, revision))
    return changed
}

/** Bind historical cost to the accepted original opening, never a later stock movement. */
private suspend fun ShopDao.verifyLiveOpeningCost(incoming: LiveRecord, trustedSetup: Boolean): OpeningRow {
    require(incoming.recordKey.startsWith("openingCosts-") && !incoming.deleted) { "invalid-opening-cost" }
    validateLiveFields(incoming.recordKey, incoming.fields, complete = true)
    val productId = incoming.recordKey.removePrefix("openingCosts-")
    val product = product(productId) ?: throw LiveApplyDeferred("waiting-dependency")
    require(trustedSetup || !product.deleted) { "product-deleted" }
    val evidence = liveRecordVersion("public", "openingStock-$productId")
        ?: throw LiveApplyDeferred("waiting-opening-evidence")
    val opening = openings(productId).singleOrNull() ?: throw LiveApplyDeferred("waiting-opening-history")
    val fields = JSONObject(evidence.payloadJson)
    require(!evidence.tombstone && opening.quantity > 0 &&
        fields.getString("operationId") == incoming.fields.getString("openingOperationId") &&
        fields.liveDecimal("quantity") == opening.quantity &&
        fields.liveDecimal("recordedAtMillis") == opening.recordedAt) { "opening-cost-identity-mismatch" }
    val previous = liveRecordVersion("private", incoming.recordKey)
    require(previous == null || !previous.tombstone && previous.payloadJson == canonicalLiveJson(incoming.fields)) { "immutable-opening-cost" }
    return opening
}

private suspend fun ShopDao.applyLiveOpeningCost(incoming: LiveRecord, revision: Long, trustedSetup: Boolean): Boolean {
    val opening = verifyLiveOpeningCost(incoming, trustedSetup)
    val value = incoming.fields.liveDecimal("buyingPrice")
    val changed = opening.buyingPriceRupees != value
    if (changed) check(applyVerifiedOpeningCost(opening.productId, value) == 1)
    putLiveRecordVersion(LiveRecordVersionRow("private", incoming.recordKey, canonicalLiveJson(incoming.fields),
        acceptedStampsJson(incoming), false, revision))
    return changed
}

private suspend fun ShopDao.applyLivePrivatePhotos(incoming: LiveRecord, revision: Long,
    verifyPhoto: suspend (PhotoReference) -> Boolean, trustedSetup: Boolean,
): Boolean {
    require(incoming.recordKey.startsWith("productPhotos-")) { "private-audience-shape" }
    val productId = incoming.recordKey.removePrefix("productPhotos-")
    val product = product(productId) ?: throw LiveApplyDeferred("waiting-dependency")
    require(trustedSetup || !product.deleted) { "product-deleted" }
    val accepted = mergeLiveAccepted(incoming, liveRecordVersion("private", incoming.recordKey))
    val references = if (accepted.deleted) emptyList() else parseLivePhotoReferences(accepted.fields.getJSONArray("photos"))
    val version = accepted.fields.liveDecimal("version")
    val changed = projectProductPhotos(requireNotNull(datasetId()), productId, version, references) { reference ->
        if (verifyPhoto(reference)) true else throw LiveApplyDeferred("waiting-photo-blob")
    }
    putLiveRecordVersion(LiveRecordVersionRow("private", accepted.recordKey, canonicalLiveJson(accepted.fields),
        acceptedStampsJson(accepted), accepted.deleted, revision))
    return changed
}

private fun parseLivePhotoReferences(photos: JSONArray): List<PhotoReference> = buildList {
    for (index in 0 until photos.length()) {
        val photo = photos.getJSONObject(index)
        add(PhotoReference(photo.getString("sha256"), photo.liveDecimal("sizeBytes")))
    }
}

private fun acceptedStampsJson(accepted: LiveRecord): String {
    val stamps = JSONObject().apply { accepted.stamps.forEach { (field, stamp) ->
        put(field, JSONObject().put("editedAtMillis", stamp.editedAtMillis.toString()).put("counter", stamp.counter.toString())
            .put("actorId", stamp.actorId).put("operationId", stamp.operationId))
    } }
    return canonicalLiveJson(stamps)
}

/** Revision zero is the setup baseline. Later revisions always carry complete field stamps. */
private fun LiveRecordVersionRow.readPublicRecord(): LiveRecord {
    val fields = JSONObject(payloadJson)
    val change = JSONObject().put("recordKey", recordKey).put("fields", fields)
        .put("stamps", JSONObject(groupStampsJson)).put("deleted", tombstone)
        .put("dependencies", JSONArray(liveFieldDependencies(recordKey, fields).toList()))
    return LiveRecordWire.readRecord(change, allowUnversioned = acceptedRevision == 0L)
}

/** Rebuild optimistic fields after retirement from actual accepted evidence, not a synthetic commit. */
internal suspend fun ShopDao.reprojectLiveProducts(keys: Set<String>, session: LiveSyncSession): Boolean {
    val records = keys.map { key ->
        val version = requireNotNull(liveRecordVersion("public", key)) { "missing-accepted-evidence" }
        version.acceptedRevision to version.readPublicRecord()
    }
    return projectLiveRecords(records, session)
}

/** Applies a seeded head as authoritative creation evidence (#156). */
internal suspend fun ShopDao.applyAcceptedHeadRecords(
    records: List<Pair<Long, LiveRecord>>,
    session: LiveSyncSession,
    newProducts: Set<String>,
): Boolean = projectLiveRecords(records, session, newProducts)

/** Materialize an already proven, complete fresh-setup graph once. This is
 * unavailable to normal incremental and optimistic record application. */
internal suspend fun ShopDao.applyTrustedSetupHeads(records: List<Pair<Long, LiveRecord>>, session: LiveSyncSession,
    newProducts: Set<String>, retainedHistory: Map<String, JSONArray>): Boolean =
    projectLiveRecords(records, session, newProducts, trustedSetup = true, retainedHistory = retainedHistory)

private suspend fun ShopDao.projectLiveRecords(records: List<Pair<Long, LiveRecord>>, session: LiveSyncSession,
    newProducts: Set<String> = emptySet(), trustedSetup: Boolean = false,
    retainedHistory: Map<String, JSONArray> = emptyMap()): Boolean {
    val accepted = mutableListOf<Pair<Long, LiveRecord>>()
    val visible = mutableListOf<LiveRecord>()
    val outbox = liveSyncOutbox()
    val pending = outbox.filter {
        it.datasetId == session.datasetId && it.actorUid == session.member.uid &&
            (it.epoch == null || it.epoch == session.epoch) &&
            it.state in setOf("awaiting-enrollment", "pending", "awaiting-result")
    }
    // Reconcile verified rejections in the same projection as incoming records,
    // not against a stale graph before catch-up. Keep immutable intent evidence.
    if (trustedSetup) check(outbox.isEmpty() && primaryAuthority() == null && liveRecordVersions().isEmpty() && products().isEmpty()) {
        "setup-graph-not-pristine"
    }
    val incomingKeys = records.map { it.second.recordKey }.toSet()
    val recovering = outbox.filter { it.datasetId == session.datasetId && it.actorUid == session.member.uid &&
        it.epoch == session.epoch && it.state == "rejected-awaiting-apply" }
        .flatMap { readLiveProductCapture(it).recordKeys }.toSet() - incomingKeys
    val recoveryRecords = recovering.mapNotNull { key -> liveRecordVersion("public", key)?.let { version ->
        version.acceptedRevision to version.readPublicRecord()
    } }
    // Resolve every accepted stamp and every optimistic overlay before planning any SQL mutation.
    for ((revision, incoming) in records + recoveryRecords) {
        if (trustedSetup) {
            accepted += revision to incoming
            val retained = retainedHistory[incoming.recordKey]
            visible += if (retained == null) incoming else incoming.copy(fields = JSONObject(incoming.fields.toString()).apply {
                getJSONObject("categoryAttributes").put("historicalAttributes", retained)
            })
            continue
        }
        val record = mergeLiveAccepted(incoming, liveRecordVersion("public", incoming.recordKey))
        accepted += revision to record
        val fields = JSONObject(record.fields.toString())
        val visibleStamps = record.stamps.toMutableMap()
        var visibleDeleted = record.deleted
        val authority = primaryAuthority()
        val primaryIntents = if (authority != null && authority.datasetId == session.datasetId &&
            authority.liveEpoch == session.epoch && record.recordKey.startsWith("products-")) {
            primaryCatalogRows(record.recordKey.substringAfter('-')).map { row ->
                val catalog = row.checkedCatalog(authority)
                val json = canonicalLiveJson(catalog)
                LiveSyncOutboxRow(row.operationId, row.datasetId, row.liveEpoch, row.actorUid,
                    catalog.getString("deviceId"), catalog.getString("kind"), catalog.getString("editedAtMillis").toLong(),
                    catalog.getString("counter").toLong(), json, LocalBackup.hash(json.encodeToByteArray()))
            }
        } else emptyList()
        for (intent in pending + primaryIntents) {
            require(LocalBackup.hash(intent.payloadJson.toByteArray(Charsets.UTF_8)) == intent.payloadDigest) { "intent-digest-mismatch" }
            val body = JSONObject(intent.payloadJson)
            require(body.getString("operationId") == intent.operationId && body.getString("actorUid") == intent.actorUid &&
                body.getString("editedAtMillis") == intent.editedAtMillis.toString() &&
                body.getString("counter") == intent.counter.toString()) { "intent-identity-mismatch" }
            val stamp = LiveEditStamp(intent.editedAtMillis, intent.counter, requireNotNull(intent.actorUid), intent.operationId)
            val changes = body.getJSONArray("changes")
            for (index in 0 until changes.length()) {
                val change = changes.getJSONObject(index)
                if (change.getString("audience") != "public" || change.getString("recordKey") != record.recordKey) continue
                if (intent.kind in setOf("delete", "restore")) {
                    val deleted = intent.kind == "delete"
                    val order = visibleStamps["\$deleted"]?.let(stamp::compareTo) ?: 1
                    require(order != 0 || visibleDeleted == deleted) { "operation-identity-reuse" }
                    if (order > 0) { visibleDeleted = deleted; visibleStamps["\$deleted"] = stamp }
                }
                val patch = change.getJSONObject("fields")
                patch.keys().forEach { field ->
                    if (intent.kind == "create-product" && field == "openingStock") return@forEach
                    val order = visibleStamps[field]?.let(stamp::compareTo) ?: 1
                    require(order != 0 || canonicalLiveJson(fields.opt(field)) == canonicalLiveJson(patch.get(field))) { "operation-identity-reuse" }
                    if (order > 0) { fields.put(field, patch.get(field)); visibleStamps[field] = stamp }
                }
            }
        }
        visible += record.copy(fields = fields, stamps = visibleStamps, deleted = visibleDeleted)
    }
    val oldCategories = categories().associateBy { it.id }
    val oldProducts = products().associateBy { it.id }
    val stockByProduct = balances().associateBy { it.productId }
    val draftProductIds = cartLines().mapTo(mutableSetOf()) { it.productId }
    val oldAttributes = attributes().associateBy { it.id }
    val oldOptions = options().associateBy { it.id }
    val oldValues = values().groupBy { it.productId }
    val oldMakes = makes().associateBy { it.id }
    val oldModels = models().associateBy { it.id }
    val oldLocations = locations().associateBy { it.id }
    val oldTemplates = templates().associateBy { it.id }
    val oldAliases = barcodeAliases().associateBy { it.namespace to it.code }
    val oldFitments = fitments().groupBy({ it.productId }, { it.modelId }).mapValues { it.value.toSet() }
    val oldProductLocations = productLocations().groupBy({ it.productId }, { it.locationId }).mapValues { it.value.toSet() }
    // Business rows contain optimistic edits; accepted evidence must be checked separately.
    // Opening evidence belongs to the immutable stock projection, not the editable graph.
    val acceptedHeads = liveRecordVersions().filter {
        it.audience == "public" && !it.recordKey.startsWith("openingStock-")
    }.associate { version ->
        version.recordKey to version.readPublicRecord()
    }
    val acceptedPreviousAttributes = oldAttributes.toMutableMap()
    for ((key, head) in acceptedHeads) if (key.startsWith("attributes-") && head.fields.has("owner")) {
        val id = key.substringAfter('-')
        val owner = head.fields.getJSONObject("owner")
        acceptedPreviousAttributes[id]?.let { previous ->
            acceptedPreviousAttributes[id] = previous.copy(categoryId = owner.getString("categoryId"),
                productId = if (owner.isNull("productId")) null else owner.getString("productId"))
        }
    }
    val acceptedPreviousValues = oldValues.toMutableMap()
    val acceptedPreviousFitments = oldFitments.toMutableMap()
    val acceptedPreviousLocations = oldProductLocations.toMutableMap()
    // Legacy omitted groups preserve their rows, but a pending replacement without
    // accepted evidence cannot establish permission to select a retired identity.
    for (intent in pending) {
        val changes = JSONObject(intent.payloadJson).getJSONArray("changes")
        for (i in 0 until changes.length()) {
            val change = changes.getJSONObject(i)
            val key = change.getString("recordKey")
            if (!key.startsWith("products-")) continue
            val product = key.substringAfter('-')
            val patch = change.getJSONObject("fields")
            if (patch.has("fitments")) acceptedPreviousFitments[product] = emptySet()
            if (patch.has("locations")) acceptedPreviousLocations[product] = emptySet()
        }
    }
    for ((key, head) in acceptedHeads) if (key.startsWith("products-")) {
        val product = key.substringAfter('-')
        head.fields.optJSONArray("fitments")?.let { acceptedPreviousFitments[product] = it.liveFindingIds() }
        head.fields.optJSONArray("locations")?.let { acceptedPreviousLocations[product] = it.liveFindingIds() }
    }
    for ((key, head) in acceptedHeads) if (key.startsWith("products-") && head.fields.has("categoryAttributes")) {
        val product = key.substringAfter('-')
        acceptedPreviousValues[product] = liveGroupRows(product, head.fields.getJSONObject("categoryAttributes"),
            oldValues[product].orEmpty())
    }
    suspend fun plan(projected: List<LiveRecord>, previousAttributes: Map<String, AttributeRow>,
        previousValues: Map<String, List<AttributeValueRow>>, previousFitments: Map<String, Set<String>>,
        previousLocations: Map<String, Set<String>>, retainedFitments: Map<String, Set<String>> = previousFitments,
        retainedLocations: Map<String, Set<String>> = previousLocations): LiveProjection {
    val categoryRows = oldCategories.toMutableMap()
    val productRows = oldProducts.toMutableMap()
    val attributeRows = oldAttributes.toMutableMap()
    val optionRows = oldOptions.toMutableMap()
    val valueRows = oldValues.toMutableMap()
    val makeRows = oldMakes.toMutableMap()
    val modelRows = oldModels.toMutableMap()
    val locationRows = oldLocations.toMutableMap()
    val templateRows = oldTemplates.toMutableMap()
    val fitmentSets = previousFitments.toMutableMap()
    val locationSets = previousLocations.toMutableMap()
    val groups = mutableMapOf<String, JSONObject>()
    for (record in projected) {
        val id = record.recordKey.substringAfter('-')
        val fields = record.fields
        if (fields.length() != 0) validateLiveFields(record.recordKey, fields, complete = true)
        when (record.recordKey.substringBefore('-')) {
            "makes" -> if (fields.length() != 0) {
                val name = fields.getString("name")
                makeRows[id] = MakeRow(id, name, LookupNames.key(name), record.deleted || fields.getBoolean("retired"))
            } else {
                makeRows[id]?.let { makeRows[id] = it.copy(retired = it.retired || record.deleted) }
            }
            "models" -> if (fields.length() != 0) {
                require(oldModels[id]?.let { it.makeId == fields.getString("makeId") } != false) { "immutable-model-make" }
                val name = fields.getString("name")
                modelRows[id] = ModelRow(id, fields.getString("makeId"), name, LookupNames.key(name), record.deleted || fields.getBoolean("retired"))
            } else {
                modelRows[id]?.let { modelRows[id] = it.copy(retired = it.retired || record.deleted) }
            }
            "locations" -> if (fields.length() != 0) {
                val name = fields.getString("name")
                locationRows[id] = LocationRow(id, name, LookupNames.key(name), record.deleted || fields.getBoolean("retired"))
            } else {
                locationRows[id]?.let { locationRows[id] = it.copy(retired = it.retired || record.deleted) }
            }
            "categories" -> {
                val existing = categoryRows[id]
                if (fields.length() == 0) {
                    if (existing != null) categoryRows[id] = existing.copy(deleted = record.deleted)
                } else {
                    val name = fields.getString("name")
                    categoryRows[id] = CategoryRow(id, name, LookupNames.key(name),
                        if (fields.has("position")) fields.liveDecimal("position").toInt() else existing?.position ?: 0,
                        deleted = record.deleted)
                }
            }
            "products" -> {
                val stored = productRows[id]
                if (fields.length() == 0) {
                    if (stored != null) productRows[id] = stored.copy(deleted = record.deleted)
                    continue
                }
                if (stored == null && id !in newProducts) throw LiveApplyDeferred("waiting-stock-baseline")
                val group = fields.getJSONObject("categoryAttributes")
                val category = group.getString("categoryId")
                val existing = stored ?: ProductRow(id, fields.getString("sku"), fields.getString("title"), category,
                    fields.getString("description"), fields.liveDecimal("priceRupees"))
                require(existing.sku == fields.getString("sku")) { "immutable-sku" }
                val archived = fields.getBoolean("archived")
                // A pristine follower gets zero placeholders only here. The
                // mandatory authoritative stock proof validates archived/deleted
                // stock before this isolated setup can become active.
                require(!archived || (trustedSetup && stored == null) ||
                    stockByProduct[id]?.quantity == 0L && id !in draftProductIds) { "unsafe-archive" }
                productRows[id] = existing.copy(title = fields.getString("title"), description = fields.getString("description"),
                    priceRupees = fields.liveDecimal("priceRupees"), categoryId = category,
                    lowStockThreshold = if (fields.isNull("threshold")) null else fields.liveDecimal("threshold"),
                    archived = archived, deleted = record.deleted)
                groups[id] = group
                fields.optJSONArray("fitments")?.let { fitmentSets[id] = it.liveFindingIds() }
                fields.optJSONArray("locations")?.let { locationSets[id] = it.liveFindingIds() }
            }
            "attributes" -> {
                val existing = attributeRows[id]
                if (fields.length() == 0) {
                    if (existing != null) attributeRows[id] = existing.copy(retired = record.deleted || existing.retired)
                } else {
                    val owner = fields.getJSONObject("owner")
                    val category = owner.getString("categoryId")
                    val product = if (owner.isNull("productId")) null else owner.getString("productId")
                    val name = fields.getString("name")
                    require(existing == null || existing.type == fields.getString("type")) { "immutable-attribute-type" }
                    attributeRows[id] = AttributeRow(id, category, name, LookupNames.key(name), fields.getString("type"),
                        fields.getBoolean("required"), fields.getString("unit"), product,
                        if (product == null) "category:$category" else "product:$product",
                        record.deleted || fields.getBoolean("retired"))
                }
            }
            "options" -> {
                val existing = optionRows[id]
                if (fields.length() == 0) {
                    if (existing != null) optionRows[id] = existing.copy(retired = record.deleted || existing.retired)
                } else {
                    val definition = fields.getString("definitionId")
                    require(existing == null || existing.definitionId == definition) { "immutable-option-definition" }
                    val name = fields.getString("name")
                    optionRows[id] = OptionRow(id, definition, name, LookupNames.key(name), record.deleted || fields.getBoolean("retired"))
                }
            }
            "templates" -> {
                val catalog = fields.getJSONObject("catalog")
                val category = catalog.getString("category")
                require(category in categoryRows) { "waiting-dependency" }
                catalog.getJSONArray("models").let { models ->
                    for (i in 0 until models.length()) require(models.getString(i) in modelRows) { "waiting-dependency" }
                }
                val retired = fields.optBoolean("retired", record.deleted)
                val privatePhoto = oldTemplates[id]?.let { decodeCatalog(it.catalog).photo }
                val encoded = canonicalLiveJson(JSONObject(catalog.toString()).apply {
                    privatePhoto?.let { put("photo", JSONObject().put("hash", it.sha256).put("size", it.sizeBytes)) }
                        ?: remove("photo")
                })
                templateRows[id] = TemplateRow(id, category, encoded, record.deleted || retired)
            }
        }
    }
    // Parent existence is checked against the entire proposed graph, never incoming document order.
    if (modelRows.values.any { it.makeId !in makeRows } ||
        fitmentSets.any { (product, ids) -> product !in productRows || ids.any { it !in modelRows } } ||
        locationSets.any { (product, ids) -> product !in productRows || ids.any { it !in locationRows } })
        throw LiveApplyDeferred("waiting-dependency")
    if (productRows.values.any { it.categoryId !in categoryRows } ||
        attributeRows.values.any { it.categoryId !in categoryRows || it.productId != null && it.productId !in productRows } ||
        optionRows.values.any { it.definitionId !in attributeRows }) throw LiveApplyDeferred("waiting-dependency")
    requireUniqueLiveNames(categoryRows.values.map { "categories" to it.normalizedName }, "duplicate-category-name")
    requireUniqueLiveNames(makeRows.values.map { "makes" to it.normalizedName }, "duplicate-make-name")
    requireUniqueLiveNames(modelRows.values.map { it.makeId to it.normalizedName }, "duplicate-model-name")
    requireUniqueLiveNames(locationRows.values.map { "locations" to it.normalizedName }, "duplicate-location-name")
    for ((product, ids) in fitmentSets) for (modelId in ids) {
        val model = modelRows.getValue(modelId)
        require(!model.retired && !makeRows.getValue(model.makeId).retired || trustedSetup || modelId in retainedFitments[product].orEmpty()) {
            "retired-model-selection"
        }
    }
    for ((product, ids) in locationSets) for (locationId in ids) {
        require(!locationRows.getValue(locationId).retired || trustedSetup || locationId in retainedLocations[product].orEmpty()) {
            "retired-location-selection"
        }
    }
    requireUniqueLiveNames(attributeRows.values.map { it.ownerKey to it.normalizedName }, "duplicate-attribute-name")
    requireUniqueLiveNames(optionRows.values.map { it.definitionId to it.normalizedName }, "duplicate-option-name")
    for ((id, definition) in attributeRows) {
        val product = definition.productId ?: continue
        // A retained custom definition keeps its original category metadata when its product moves.
        // A newly established product scope, however, must start in the product's current category.
        if (!trustedSetup && previousAttributes[id]?.productId != product) {
            require(definition.categoryId == productRows.getValue(product).categoryId) { "attribute-owner-mismatch" }
        }
    }
    for ((product, group) in groups) {
        valueRows[product] = liveGroupRows(product, group, previousValues[product].orEmpty())
    }
    for ((product, rows) in valueRows) {
        for (row in rows) {
            val definition = attributeRows[row.definitionId] ?: throw LiveApplyDeferred("waiting-dependency")
            if (row.historyId.isEmpty()) require(definition.productId == product ||
                definition.productId == null && definition.categoryId == productRows.getValue(product).categoryId) { "attribute-owner-mismatch" }
            require(when (AttributeType.valueOf(definition.type)) {
                AttributeType.Text -> row.textValue != null
                AttributeType.Decimal -> row.decimalValue != null
                AttributeType.SingleChoice, AttributeType.MultipleChoice -> row.choiceIds != null
            }) { "attribute-value-type" }
            row.choiceIds?.let { json ->
                val choices = JSONArray(json)
                require(definition.type != "SingleChoice" || choices.length() <= 1) { "single-choice-cardinality" }
                for (i in 0 until choices.length()) {
                    val option = optionRows[choices.getString(i)] ?: throw LiveApplyDeferred("waiting-dependency")
                    require(option.definitionId == definition.id) { "option-definition-mismatch" }
                    if (option.retired) {
                        val previouslySelected = previousValues[product].orEmpty().any { previous ->
                            previous.definitionId == definition.id && previous.choiceIds?.let { encoded ->
                                val ids = JSONArray(encoded)
                                (0 until ids.length()).any { ids.getString(it) == option.id }
                            } == true
                        }
                        require(trustedSetup || previouslySelected) { "retired-option-selection" }
                    }
                }
            }
        }
    }
    return LiveProjection(categoryRows, productRows, attributeRows, optionRows, valueRows,
        makeRows, modelRows, locationRows, templateRows, fitmentSets, locationSets)
    }
    if (!trustedSetup) plan((acceptedHeads + accepted.associate { it.second.recordKey to it.second }).values.toList(),
        acceptedPreviousAttributes, acceptedPreviousValues, acceptedPreviousFitments, acceptedPreviousLocations)
    val projection = try {
        plan(visible, oldAttributes, oldValues, oldFitments, oldProductLocations,
            acceptedPreviousFitments, acceptedPreviousLocations)
    } catch (failure: IllegalArgumentException) {
        // Accepted validity was established above. A local optimistic unique
        // name can temporarily collide until its authoritative result arrives.
        if (pending.isNotEmpty() && failure.message in setOf("duplicate-category-name", "duplicate-attribute-name", "duplicate-option-name",
                "duplicate-make-name", "duplicate-model-name", "duplicate-location-name"))
            throw LiveApplyDeferred("pending-uniqueness-conflict")
        if (pending.isNotEmpty() && failure.message in setOf("retired-model-selection", "retired-location-selection"))
            throw LiveApplyDeferred("pending-retired-selection-conflict")
        throw failure
    }
    // No business writes above this line: stageLiveCommit catches deferred dependencies inside its transaction.
    val (categoryRows, productRows, attributeRows, optionRows, valueRows, _, _, _, templateRows) = projection
    val aliasApplications = mutableListOf<LiveAliasApplication>()
    for (record in visible.filter { it.recordKey.startsWith("aliases-") }) {
        require(!record.deleted) { "unsupported-alias-lifecycle" }
        validateLiveFields(record.recordKey, record.fields, complete = true)
        val namespace = record.fields.getString("namespace")
        val code = record.fields.getString("code")
        require(record.recordKey == "aliases-${liveAliasId(namespace, code)}") { "alias-identity-mismatch" }
        val targetKind = record.fields.getString("targetKind")
        val targetId = record.fields.getString("targetId")
        val targetActive = when (targetKind) {
            "Product" -> productRows[targetId]?.let { !it.deleted } == true
            "Template" -> templateRows[targetId]?.let { !it.retired } == true
            else -> false
        }
        if (!targetActive) throw LiveApplyDeferred("waiting-dependency")
        val local = oldAliases[namespace to code]
        val localTarget = local?.let { BarcodeTarget(BarcodeTargetKind.valueOf(it.kind), it.targetId) }
        val target = BarcodeTarget(BarcodeTargetKind.valueOf(targetKind), targetId)
        if (localTarget == target) continue
        val evidence = liveRecordVersion("public", record.recordKey)?.takeUnless { it.tombstone }?.let { version ->
            val fields = JSONObject(version.payloadJson)
            BarcodeTarget(BarcodeTargetKind.valueOf(fields.getString("targetKind")), fields.getString("targetId"))
        }
        aliasApplications += LiveAliasApplication(namespace, code, target,
            previous = evidence, insertHistory = evidence != target,
            recordedAt = record.stamps["targetId"]?.editedAtMillis
                ?: record.stamps.values.maxOfOrNull { it.editedAtMillis } ?: 0L)
    }
    var changed = false
    for ((id, row) in projection.makes) if (row != oldMakes[id]) {
        if (id in oldMakes) updateMake(row) else insertMake(row)
        changed = true
    }
    for ((id, row) in projection.models) if (row != oldModels[id]) {
        if (id in oldModels) updateModel(row) else insertModel(row)
        changed = true
    }
    for ((id, row) in projection.locations) if (row != oldLocations[id]) {
        if (id in oldLocations) updateLocation(row) else insertLocation(row)
        changed = true
    }
    for ((id, row) in categoryRows) if (row != oldCategories[id]) {
        if (id in oldCategories) updateCategory(row) else insertCategory(row)
        changed = true
    }
    for ((id, row) in productRows) if (row != oldProducts[id]) {
        if (id in oldProducts) updateProduct(row) else { insertProduct(row); insertBalance(BalanceRow(id, 0)) }
        changed = true
    }
    for ((id, row) in attributeRows) if (row != oldAttributes[id]) {
        if (id in oldAttributes) updateAttribute(row) else insertAttribute(row)
        changed = true
    }
    for ((id, row) in optionRows) if (row != oldOptions[id]) {
        if (id in oldOptions) updateOption(row) else insertOption(row)
        changed = true
    }
    for ((id, rows) in valueRows) if (rows.toSet() != oldValues[id].orEmpty().toSet()) {
        deleteValues(id)
        if (rows.isNotEmpty()) insertValues(rows)
        changed = true
    }
    for ((id, row) in projection.templates) if (row != oldTemplates[id]) {
        if (id in oldTemplates) updateTemplate(row) else insertTemplate(row)
        changed = true
    }
    if (aliasApplications.isNotEmpty()) {
        var revision = requireNotNull(state()).revision
        for (alias in aliasApplications) {
            revision = Math.addExact(revision, 1)
            putBarcodeAlias(BarcodeAliasRow(alias.namespace, alias.code, alias.target.kind.name, alias.target.id, revision))
            if (alias.insertHistory) insertBarcodeAssignment(BarcodeAssignmentRow(revision, alias.namespace, alias.code,
                alias.previous?.kind?.name, alias.previous?.id, alias.target.kind.name, alias.target.id, alias.recordedAt))
            changed = true
        }
        putState(requireNotNull(state()).copy(revision = revision))
    }
    for ((id, ids) in projection.fitments) if (ids != oldFitments[id].orEmpty()) {
        deleteFitments(id)
        if (ids.isNotEmpty()) insertFitments(ids.map { FitmentRow(id, it) })
        changed = true
    }
    for ((id, ids) in projection.productLocations) if (ids != oldProductLocations[id].orEmpty()) {
        deleteLocations(id)
        if (ids.isNotEmpty()) insertLocations(ids.map { ProductLocationRow(id, it) })
        changed = true
    }
    for ((revision, record) in accepted) {
        // Version evidence is committed only after both complete graphs and join replacements succeed.
        val stamps = JSONObject().apply { record.stamps.forEach { (field, stamp) ->
            put(field, JSONObject().put("editedAtMillis", stamp.editedAtMillis.toString()).put("counter", stamp.counter.toString())
                .put("actorId", stamp.actorId).put("operationId", stamp.operationId))
        } }
        putLiveRecordVersion(LiveRecordVersionRow("public", record.recordKey,
            canonicalLiveJson(record.fields), canonicalLiveJson(stamps), record.deleted, revision))
    }
    return changed
}

internal suspend fun ShopDao.applyTrustedSetupAliasHistory(
    finalVersions: List<com.nadim.bikepart.sync.SetupCatalogVersion>,
    transitions: List<com.nadim.bikepart.sync.SetupCatalogVersion>,
): Boolean {
    check(barcodeAliases().isEmpty()) { "setup-alias-not-pristine" }
    if (finalVersions.isEmpty()) {
        check(transitions.isEmpty())
        return false
    }
    val heads = finalVersions.associateBy { it.record.recordKey }
    val targets = mutableMapOf<String, BarcodeTarget>()
    val productIds = products().mapTo(mutableSetOf()) { it.id }
    val templateIds = templates().mapTo(mutableSetOf()) { it.id }
    var revision = requireNotNull(state()).revision
    for ((_, record) in transitions) {
        require(record.recordKey in heads && !record.deleted)
        val namespace = record.fields.getString("namespace")
        val code = record.fields.getString("code")
        require(record.recordKey == "aliases-${liveAliasId(namespace, code)}") { "alias-identity-mismatch" }
        val target = BarcodeTarget(BarcodeTargetKind.valueOf(record.fields.getString("targetKind")), record.fields.getString("targetId"))
        require(if (target.kind == BarcodeTargetKind.Product) target.id in productIds else target.id in templateIds) { "alias-history-target-missing" }
        val previous = targets.put(record.recordKey, target)
        require(previous != target) { "duplicate-alias-transition" }
        revision = Math.addExact(revision, 1L)
        putBarcodeAlias(BarcodeAliasRow(namespace, code, target.kind.name, target.id, revision))
        insertBarcodeAssignment(BarcodeAssignmentRow(revision, namespace, code, previous?.kind?.name, previous?.id,
            target.kind.name, target.id, record.stamps["targetId"]?.editedAtMillis ?: record.stamps.values.maxOfOrNull { it.editedAtMillis } ?: 0L))
    }
    require(targets.keys == heads.keys) { "alias-history-incomplete" }
    for ((acceptedRevision, record) in finalVersions) {
        val expected = BarcodeTarget(BarcodeTargetKind.valueOf(record.fields.getString("targetKind")), record.fields.getString("targetId"))
        require(targets.getValue(record.recordKey) == expected)
        putLiveRecordVersion(LiveRecordVersionRow("public", record.recordKey, canonicalLiveJson(record.fields),
            acceptedStampsJson(record), record.deleted, acceptedRevision))
    }
    if (transitions.isNotEmpty()) putState(requireNotNull(state()).copy(revision = revision))
    return transitions.isNotEmpty()
}

private fun liveGroupRows(product: String, group: JSONObject, previous: List<AttributeValueRow>): List<AttributeValueRow> {
    val rows = mutableListOf<AttributeValueRow>()
    val attributes = group.getJSONObject("attributes")
    attributes.keys().forEach { definition ->
        rows += readLiveAttributeValue(attributes.getJSONObject(definition)).liveRow(product, definition, "")
    }
    val history = group.optJSONArray("historicalAttributes")
    if (history == null) rows += previous.filter { it.historyId.isNotEmpty() }
    else for (i in 0 until history.length()) history.getJSONObject(i).let { item ->
        rows += readLiveAttributeValue(item.getJSONObject("value")).liveRow(product, item.getString("definitionId"), item.getString("id"))
    }
    return rows
}

private data class LiveProjection(
    val categories: Map<String, CategoryRow>,
    val products: Map<String, ProductRow>,
    val attributes: Map<String, AttributeRow>,
    val options: Map<String, OptionRow>,
    val values: Map<String, List<AttributeValueRow>>,
    val makes: Map<String, MakeRow>,
    val models: Map<String, ModelRow>,
    val locations: Map<String, LocationRow>,
    val templates: Map<String, TemplateRow>,
    val fitments: Map<String, Set<String>>,
    val productLocations: Map<String, Set<String>>,
)

private data class LiveAliasApplication(
    val namespace: String,
    val code: String,
    val target: BarcodeTarget,
    val previous: BarcodeTarget?,
    val insertHistory: Boolean,
    val recordedAt: Long,
)

private fun requireUniqueLiveNames(names: List<Pair<String, String>>, code: String) {
    require(names.distinct().size == names.size) { code }
}

private fun AttributeValue.liveRow(product: String, definition: String, history: String): AttributeValueRow = when (this) {
    is AttributeValue.Text -> AttributeValueRow(product, definition, text, null, null, history)
    is AttributeValue.Decimal -> AttributeValueRow(product, definition, null, exact, null, history)
    is AttributeValue.Choices -> AttributeValueRow(product, definition, null, null, JSONArray(optionIds.sorted()).toString(), history)
}

private fun mergeLiveAccepted(incoming: LiveRecord, previous: LiveRecordVersionRow?): LiveRecord {
    if (previous == null) return incoming
    val fields = JSONObject(previous.payloadJson)
    val storedStamps = JSONObject(previous.groupStampsJson)
    val stamps = storedStamps.keys().asSequence().associateWith { storedStamps.getJSONObject(it).liveStamp() }.toMutableMap()
    var deleted = previous.tombstone
    incoming.stamps.forEach { (field, stamp) ->
        val value = if (field == "\$deleted") incoming.deleted else incoming.fields.get(field)
        val old = if (field == "\$deleted") deleted else fields.opt(field)
        val current = stamps[field]?.let { LiveStampedValue(canonicalLiveJson(old), it) }
        val winner = liveWinner(current, LiveStampedValue(canonicalLiveJson(value), stamp))
        if (winner.stamp == stamp) {
            if (field == "\$deleted") deleted = value as Boolean else fields.put(field, value)
            stamps[field] = stamp
        }
    }
    return incoming.copy(fields = fields, stamps = stamps, deleted = deleted)
}
