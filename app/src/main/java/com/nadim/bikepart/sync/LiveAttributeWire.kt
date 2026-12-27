package com.nadim.bikepart.sync

import com.nadim.bikepart.shop.AttributeValue
import com.nadim.bikepart.shop.liveAliasId
import com.nadim.bikepart.shop.requireStableId
import org.json.JSONArray
import org.json.JSONObject

/** Shared by accepted heads and immutable local patches. Coherent groups are never partial. */
internal fun validateLiveFields(key: String, fields: JSONObject, complete: Boolean) {
    requireLiveRecordKey(key)
    if (key.substringBefore('-') == "carts") {
        validateLiveCartFields(key, fields)
        return
    }
    if (key.substringBefore('-') == "productPhotos") {
        validateLivePhotoFields(key, fields, complete)
        return
    }
    val required = when (key.substringBefore('-')) {
        "products" -> setOf("sku", "title", "description", "priceRupees", "threshold", "archived", "categoryAttributes")
        "categories" -> setOf("name")
        "attributes" -> setOf("owner", "name", "type", "required", "unit", "retired")
        "options" -> setOf("definitionId", "name", "retired")
        "makes", "locations" -> setOf("name", "retired")
        "models" -> setOf("makeId", "name", "retired")
        "templates" -> setOf("catalog")
        "aliases" -> setOf("namespace", "code", "targetKind", "targetId")
        "productCosts" -> setOf("buyingPrice")
        "openingCosts" -> setOf("openingOperationId", "buyingPrice")
        else -> error("unsupported-record")
    }
    val optional = when (key.substringBefore('-')) {
        "categories" -> setOf("position")
        "products" -> setOf("fitments", "locations")
        "templates" -> setOf("retired")
        else -> emptySet()
    }
    fields.liveShape(if (complete) required else emptySet(), if (complete) optional else required + optional)
    fields.keys().forEach { field ->
        when (field) {
            "sku" -> require(fields.get(field) == "BP-${key.substringAfter('-').uppercase(java.util.Locale.ROOT)}") { "immutable-sku" }
            "name", "title" -> fields.liveText(field, false)
            "description", "unit" -> fields.liveText(field, true)
            "priceRupees", "buyingPrice" -> fields.liveDecimal(field)
            "position" -> require(fields.liveDecimal(field) <= Int.MAX_VALUE) { "invalid-position" }
            "threshold" -> if (!fields.isNull(field)) fields.liveDecimal(field)
            "required", "retired", "archived" -> require(fields.get(field) is Boolean) { "invalid-boolean" }
            "definitionId", "makeId", "openingOperationId" -> fields.liveId(field)
            "fitments", "locations" -> fields.getJSONArray(field).liveFindingIds()
            "type" -> require(fields.get(field) in setOf("Text", "Decimal", "SingleChoice", "MultipleChoice")) { "invalid-attribute-type" }
            "owner" -> fields.getJSONObject(field).let { owner ->
                owner.liveShape(setOf("categoryId", "productId"))
                owner.liveId("categoryId")
                if (!owner.isNull("productId")) owner.liveId("productId")
            }
            "categoryAttributes" -> validateLiveAttributeGroup(fields.getJSONObject(field))
            "catalog" -> validateLiveTemplate(fields.getJSONObject(field))
            "namespace" -> {
                val text = fields.get(field) as? String ?: throw IllegalArgumentException("invalid-namespace")
                require(text.isNotBlank() && text.length <= 4096 && !text.equals("bikepart", ignoreCase = true)) { "invalid-namespace" }
            }
            "code" -> {
                val text = fields.get(field) as? String ?: throw IllegalArgumentException("invalid-code")
                require(text.isNotEmpty() && text.length <= 4096 && !text.startsWith("bikepart:", ignoreCase = true)) { "invalid-code" }
            }
            "targetKind" -> require(fields.get(field) in setOf("Product", "Template")) { "invalid-target-kind" }
            "targetId" -> fields.liveId(field)
        }
    }
    if (key.startsWith("aliases-") && fields.has("namespace") && fields.has("code")) {
        require(key.substringAfter('-') == liveAliasId(fields.getString("namespace"), fields.getString("code"))) {
            "alias-identity-mismatch"
        }
    }
}

private fun validateLivePhotoFields(key: String, fields: JSONObject, complete: Boolean) {
    val required = setOf("productId", "operationId", "version", "photos")
    fields.liveShape(if (complete) required else emptySet(), if (complete) emptySet() else required)
    if (fields.has("productId")) {
        val productId = fields.get("productId") as? String ?: throw IllegalArgumentException("invalid-product-id")
        require(productId == key.substringAfter('-')) { "invalid-product-id" }
    }
    if (fields.has("operationId")) fields.liveId("operationId")
    if (fields.has("version")) require(fields.liveDecimal("version") <= 9_007_199_254_740_991L) { "invalid-version" }
    if (fields.has("photos")) {
        val photos = fields.get("photos") as? JSONArray ?: throw IllegalArgumentException("invalid-photos")
        require(photos.length() <= 20) { "invalid-photos" }
        val fileIds = mutableSetOf<String>()
        val hashes = mutableSetOf<String>()
        for (index in 0 until photos.length()) {
            val photo = photos.get(index) as? JSONObject ?: throw IllegalArgumentException("invalid-photos")
            photo.liveShape(setOf("fileId", "sha256", "sizeBytes"))
            val fileId = photo.get("fileId") as? String ?: throw IllegalArgumentException("invalid-photo-file-id")
            require(fileId.matches(Regex("[A-Za-z0-9_-]{1,128}"))) { "invalid-photo-file-id" }
            val sha256 = photo.get("sha256") as? String ?: throw IllegalArgumentException("invalid-photo-sha256")
            require(sha256.matches(Regex("[0-9a-f]{64}"))) { "invalid-photo-sha256" }
            val sizeBytes = photo.liveDecimal("sizeBytes")
            require(sizeBytes in 1..20_971_520L) { "invalid-photo-size" }
            require(fileIds.add(fileId)) { "duplicate-photo-file-id" }
            require(hashes.add(sha256)) { "duplicate-photo-sha256" }
        }
    }
}

private fun validateLiveCartFields(key: String, fields: JSONObject) {
    fields.liveShape(setOf("cartId", "number", "customer", "lines", "originDeviceId", "originLabel", "editVersion", "terminal"))
    require(fields.liveId("cartId") == key.substringAfter('-')) { "invalid-cart-identity" }
    fields.liveDecimal("number")
    fields.liveText("customer", true)
    val lines = fields.getJSONArray("lines")
    require(lines.length() <= 200) { "invalid-cart-lines" }
    var previousProduct: String? = null
    for (index in 0 until lines.length()) {
        val line = lines.getJSONObject(index)
        line.liveShape(setOf("productId", "quantity", "quotedPriceRupees"))
        val productId = line.liveId("productId")
        require(previousProduct == null || previousProduct < productId) { "invalid-cart-lines" }
        previousProduct = productId
        require(line.liveDecimal("quantity") >= 1) { "invalid-cart-lines" }
        line.liveDecimal("quotedPriceRupees")
    }
    fields.liveId("originDeviceId")
    fields.liveText("originLabel", true)
    fields.liveDecimal("editVersion")
    require(fields.get("terminal") is Boolean) { "invalid-boolean" }
}

private fun validateLiveTemplate(catalog: JSONObject) {
    catalog.liveShape(setOf("version", "title", "category", "description", "models", "history", "fields", "values"))
    require(catalog.get("version") == 1)
    catalog.getString("category").also(::requireStableId)
    require(catalog.getString("title").isNotBlank() && catalog.getString("title").length <= 4096)
    require(catalog.getString("description").length <= 4096)
    val models = catalog.getJSONArray("models")
    for (i in 0 until models.length()) models.getString(i).also(::requireStableId)
    val values = catalog.getJSONObject("values")
    values.keys().forEach { id -> requireStableId(id); readLiveAttributeValue(values.getJSONObject(id)) }
    val fields = catalog.getJSONArray("fields")
    val fieldIds = mutableSetOf<String>()
    for (i in 0 until fields.length()) {
        val field = fields.getJSONObject(i)
        field.liveShape(setOf("id", "name", "type", "required", "unit", "options"))
        val id = field.getString("id").also(::requireStableId)
        require(fieldIds.add(id) && field.getString("name").isNotBlank())
        require(field.get("required") is Boolean)
        require(field.get("type") in setOf("Text", "Decimal", "SingleChoice", "MultipleChoice"))
        val options = field.getJSONArray("options")
        val optionIds = mutableSetOf<String>()
        for (j in 0 until options.length()) {
            val option = options.getJSONObject(j)
            option.liveShape(setOf("id", "name"))
            require(optionIds.add(option.getString("id").also(::requireStableId)) && option.getString("name").isNotBlank())
        }
    }
    val history = catalog.getJSONArray("history")
    val historyIds = mutableSetOf<String>()
    for (i in 0 until history.length()) {
        val item = history.getJSONObject(i)
        item.liveShape(setOf("id", "definition", "value"))
        require(historyIds.add(item.getString("id").also(::requireStableId)))
        item.getString("definition").also(::requireStableId)
        readLiveAttributeValue(item.getJSONObject("value"))
    }
}

private fun JSONObject.liveText(key: String, allowBlank: Boolean) {
    val text = get(key) as? String ?: throw IllegalArgumentException("invalid-text")
    require(text.length <= 4096 && (allowBlank || text.isNotBlank())) { "invalid-text" }
}

private fun validateLiveAttributeGroup(group: JSONObject) {
    group.liveShape(setOf("categoryId", "attributes"), setOf("historicalAttributes"))
    group.liveId("categoryId")
    val values = group.getJSONObject("attributes")
    values.keys().forEach { id -> requireStableId(id); readLiveAttributeValue(values.getJSONObject(id)) }
    if (group.has("historicalAttributes")) {
        val history = group.getJSONArray("historicalAttributes")
        val ids = mutableSetOf<String>()
        for (i in 0 until history.length()) {
            val item = history.getJSONObject(i)
            item.liveShape(setOf("id", "definitionId", "value"))
            require(ids.add(item.liveId("id"))) { "duplicate-history" }
            item.liveId("definitionId")
            readLiveAttributeValue(item.getJSONObject("value"))
        }
    }
}

internal fun readLiveAttributeValue(value: JSONObject): AttributeValue {
    require(value.length() == 1) { "invalid-attribute-value" }
    return when (value.keys().next()) {
        "text" -> {
            value.liveText("text", true)
            AttributeValue.Text(value.getString("text"))
        }
        "decimal" -> {
            val exact = value.get("decimal") as? String ?: throw IllegalArgumentException("invalid-decimal")
            require(exact.matches(Regex("[+-]?[0-9]{1,18}(\\.[0-9]{1,12})?"))) { "invalid-decimal" }
            AttributeValue.Decimal(exact)
        }
        "choices" -> {
            val choices = value.getJSONArray("choices")
            val ids = (0 until choices.length()).map { index ->
                (choices.get(index) as? String ?: throw IllegalArgumentException("invalid-identity")).also(::requireStableId)
            }
            require(ids.distinct().size == ids.size) { "duplicate-choice" }
            AttributeValue.Choices(ids.toSet())
        }
        else -> throw IllegalArgumentException("invalid-attribute-value")
    }
}

/** Includes historical dependencies; used when replaying accepted evidence after an ack. */
internal fun liveFieldDependencies(key: String, fields: JSONObject): Set<String> = buildSet {
    if (key.startsWith("models-") && fields.has("makeId")) add("makes-${fields.getString("makeId")}")
    if (key.startsWith("products-")) {
        fields.optJSONArray("fitments")?.liveFindingIds()?.forEach { add("models-$it") }
        fields.optJSONArray("locations")?.liveFindingIds()?.forEach { add("locations-$it") }
    }
    when (key.substringBefore('-')) {
        "templates" -> fields.optJSONObject("catalog")?.let { catalog ->
            add("categories-${catalog.getString("category")}")
            catalog.getJSONArray("models").let { models -> for (i in 0 until models.length()) add("models-${models.getString(i)}") }
            catalog.getJSONObject("values").keys().forEach { definition -> add("attributes-$definition") }
            catalog.getJSONArray("history").let { history -> for (i in 0 until history.length()) add("attributes-${history.getJSONObject(i).getString("definition")}") }
        }
        "attributes" -> fields.optJSONObject("owner")?.let { owner ->
            add("categories-${owner.getString("categoryId")}")
            if (!owner.isNull("productId")) add("products-${owner.getString("productId")}")
        }
        "options" -> if (fields.has("definitionId")) add("attributes-${fields.getString("definitionId")}")
        "products" -> fields.optJSONObject("categoryAttributes")?.let { group ->
            add("categories-${group.getString("categoryId")}")
            fun value(definition: String, json: JSONObject) {
                add("attributes-$definition")
                val typed = readLiveAttributeValue(json)
                if (typed is AttributeValue.Choices) typed.optionIds.forEach { add("options-$it") }
            }
            val attributes = group.getJSONObject("attributes")
            attributes.keys().forEach { value(it, attributes.getJSONObject(it)) }
            val history = group.optJSONArray("historicalAttributes")
            if (history != null) for (i in 0 until history.length()) history.getJSONObject(i).let {
                value(it.getString("definitionId"), it.getJSONObject("value"))
            }
        }
        "aliases" -> {
            val kind = fields.optString("targetKind")
            val targetId = fields.optString("targetId")
            if (kind in setOf("Product", "Template") && targetId.isNotEmpty()) {
                add("${if (kind == "Product") "products" else "templates"}-$targetId")
            }
        }
    }
}
