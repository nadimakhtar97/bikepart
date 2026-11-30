package com.nadim.bikepart.shop

import org.json.JSONArray
import org.json.JSONObject

/** The caller holds the transaction and has already validated the remote reference graph. */
internal suspend fun ShopDao.applyCatalogRecords(catalog: ConfirmedCatalog): Map<String, Long> {
    val categoryIds = categories().map { it.id }.toSet()
    val makeIds = makes().map { it.id }.toSet()
    val modelIds = models().map { it.id }.toSet()
    val locationIds = locations().map { it.id }.toSet()
    val definitions = attributes().associateBy { it.id }
    val options = options().associateBy { it.id }
    val templates = templates().associateBy { it.id }
    val existingProducts = products().associateBy { it.id }
    val pendingEdits = pendingCatalogSync().groupBy { it.productId }
    val prices = confirmedSellingPrices().associateBy { it.productId }
    val pendingPrice = allPendingSellingPrices().associateBy { it.productId }
    val repriced = mutableMapOf<String, Long>()

    catalog.categories.forEachIndexed { position, category ->
        val row = CategoryRow(category.id, category.name, LookupNames.key(category.name), position)
        if (category.id in categoryIds) updateCategory(row) else insertCategory(row)
    }
    for (make in catalog.makes) {
        val row = MakeRow(make.id, make.name, LookupNames.key(make.name), make.retired)
        if (make.id in makeIds) updateMake(row) else insertMake(row)
    }
    for (model in catalog.models) {
        val row = ModelRow(model.id, model.makeId, model.name, LookupNames.key(model.name), model.retired)
        if (model.id in modelIds) updateModel(row) else insertModel(row)
    }
    for (location in catalog.locations) {
        val row = LocationRow(location.id, location.name, LookupNames.key(location.name), location.retired)
        if (location.id in locationIds) updateLocation(row) else insertLocation(row)
    }
    val localChanges = catalog.products.associate { product ->
        product.id to pendingEdits[product.id].orEmpty().changedProductFields()
    }
    for (product in catalog.products) {
        val existing = existingProducts[product.id]
        val remotePrice = product.price
        if (existing != null && existing.sku != remotePrice.sku) throw CatalogReceiveConflict("SKU differs for ${product.id}")
        val knownPrice = prices[product.id]
        val latestPrice = if (knownPrice == null || knownPrice.version < remotePrice.version) {
            putConfirmedSellingPrice(remotePrice)
            remotePrice
        } else knownPrice
        val changed = localChanges.getValue(product.id)
        val preservePrice = pendingPrice[product.id] != null || "priceRupees" in changed
        val visiblePrice = if (preservePrice && existing != null) existing.priceRupees else latestPrice.priceRupees
        val details = product.details
        val row = ProductRow(product.id, remotePrice.sku,
            if ("title" in changed) requireNotNull(existing).title else details.title,
            if ("categoryId" in changed) requireNotNull(existing).categoryId else details.categoryId,
            if ("description" in changed) requireNotNull(existing).description else details.description,
            visiblePrice,
            if ("lowStockThreshold" in changed) requireNotNull(existing).lowStockThreshold else product.lowStockThreshold,
            if ("archived" in changed) requireNotNull(existing).archived else product.archived,
            existing?.buyingPriceRupees ?: 0L)
        if (row.archived && product.quantity != 0L) throw CatalogReceiveConflict("Archived product has confirmed stock")
        if (existing == null) insertProduct(row) else {
            updateProduct(row)
            if (existing.priceRupees != visiblePrice) repriced[product.id] = visiblePrice
        }
    }
    for (field in catalog.attributes) {
        val owner = field.productId?.let { "product:$it" } ?: "category:${field.categoryId}"
        val row = AttributeRow(field.id, field.categoryId, field.name, LookupNames.key(field.name),
            field.type.name, field.required, field.unit, field.productId, owner, field.retired)
        if (field.id in definitions) updateAttribute(row) else insertAttribute(row)
    }
    for (option in catalog.options) {
        val row = OptionRow(option.id, option.definitionId, option.name, LookupNames.key(option.name), option.retired)
        if (option.id in options) updateOption(row) else insertOption(row)
    }
    for (product in catalog.products) {
        val id = product.id
        val changed = localChanges.getValue(id)
        if ("categoryId" !in changed && "attributeValues" !in changed) {
            deleteValues(id)
            insertValues(product.details.attributes.map { (definition, value) -> value.toCatalogRow(id, definition, "") } +
                product.details.historicalAttributes.map { it.value.toCatalogRow(id, it.definitionId, it.id) })
        } else if ("categoryId" !in changed && existingProducts[id]?.categoryId != product.details.categoryId) {
            throw CatalogReceiveConflict("A confirmed category change overlaps a local attribute edit")
        }
        if ("modelIds" !in changed) {
            deleteFitments(id)
            insertFitments(product.details.modelIds.map { FitmentRow(id, it) })
        }
        if ("locationIds" !in changed) {
            deleteLocations(id)
            insertLocations(product.locationIds.map { ProductLocationRow(id, it) })
        }
    }
    for (template in catalog.templates) {
        val previous = templates[template.id]
        val photo = previous?.let { decodeCatalog(it.catalog).photo }
        val row = TemplateRow(template.id, template.catalog.categoryId, template.catalog.copy(photo = photo).encode(), template.retired)
        if (previous == null) insertTemplate(row) else updateTemplate(row)
    }
    return repriced
}

private fun List<CatalogSyncRow>.changedProductFields(): Set<String> = buildSet {
    for (edit in this@changedProductFields) {
        val before = edit.beforeJson?.let(::JSONObject) ?: continue
        val after = JSONObject(edit.afterJson)
        after.keys().forEach { field ->
            if (before.opt(field)?.toString() != after.opt(field)?.toString() &&
                (field != "priceRupees" || edit.priceSyncState == null)) add(field)
        }
    }
}

private fun AttributeValue.toCatalogRow(productId: String, definitionId: String, historyId: String): AttributeValueRow = when (this) {
    is AttributeValue.Text -> AttributeValueRow(productId, definitionId, text, null, null, historyId)
    is AttributeValue.Decimal -> AttributeValueRow(productId, definitionId, null, exact, null, historyId)
    is AttributeValue.Choices -> AttributeValueRow(productId, definitionId, null, null, JSONArray(optionIds.sorted()).toString(), historyId)
}
