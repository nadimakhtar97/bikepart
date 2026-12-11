package com.nadim.bikepart.shop

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class SellingPriceBase(val rupees: Long, val operationId: String)
internal data class SellingPriceEdit(
    val operationId: String,
    val productId: String,
    val sku: String,
    val basePriceRupees: Long,
    val baseOperationId: String,
    val priceRupees: Long,
)

internal data class SellingPriceResolution(val operationId: String, val conflict: Boolean)
internal enum class SellingPriceSyncStatus { Pending, Conflict }

internal fun CatalogSyncRow.sellingPriceEdit(): SellingPriceEdit {
    val after = JSONObject(afterJson)
    return SellingPriceEdit(operationId, productId, after.getString("sku"),
        requireNotNull(priceBaseRupees), requireNotNull(priceBaseOperationId), after.getLong("priceRupees"))
}

internal suspend fun ShopDao.sellingPriceBase(product: ProductRow): SellingPriceBase {
    val pending = latestPendingSellingPrice(product.id)
    val confirmed = confirmedSellingPrice(product.id)
    return SellingPriceBase(product.priceRupees,
        pending?.operationId ?: confirmed?.operationId.orEmpty())
}

internal suspend fun ShopDao.catalogProductState(id: String): JSONObject {
    val product = requireNotNull(product(id))
    return JSONObject()
        .put("sku", product.sku)
        .put("title", product.title)
        .put("description", product.description)
        .put("categoryId", product.categoryId)
        .put("priceRupees", product.priceRupees)
        .put("buyingPriceRupees", product.buyingPriceRupees)
        .put("lowStockThreshold", product.lowStockThreshold ?: JSONObject.NULL)
        .put("archived", product.archived)
        .put("modelIds", JSONArray(productModelIds(id)))
        .put("locationIds", JSONArray(productLocationIds(id)))
        .put("attributeValues", JSONArray().apply {
            catalogValues(id).forEach { value ->
                put(JSONObject().put("definitionId", value.definitionId).put("historyId", value.historyId)
                    .put("textValue", value.textValue ?: JSONObject.NULL)
                    .put("decimalValue", value.decimalValue ?: JSONObject.NULL)
                    .put("choiceIds", value.choiceIds ?: JSONObject.NULL))
            }
        })
}

// The caller holds the transaction that owns the product change and revision.
internal suspend fun ShopDao.queueCatalogProduct(id: String, before: JSONObject?, priceActorUid: String? = null, priceBase: SellingPriceBase? = null) {
    val after = catalogProductState(id)
    if (priceBase == null && before?.toString() == after.toString()) return
    if (before == null) {
        // Creation through a template adds product-owned values before the enclosing transaction commits.
        after.put("openingStock", catalogOpeningStock(id) ?: 0L)
    }
    putCatalogSyncRow(CatalogSyncRow(
        operationId = if (before == null) id else UUID.randomUUID().toString(),
        productId = id,
        revision = requireNotNull(state()).revision,
        beforeJson = before?.toString(),
        afterJson = after.toString(),
        priceActorUid = priceActorUid,
        priceBaseRupees = priceBase?.rupees,
        priceBaseOperationId = priceBase?.operationId,
        priceSyncState = priceBase?.let { "pending" },
    ))
}
