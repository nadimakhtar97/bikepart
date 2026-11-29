package com.nadim.bikepart.shop

import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

@Entity(tableName = "catalog_sync_outbox")
internal data class CatalogSyncRow(
    @PrimaryKey val operationId: String,
    val productId: String,
    val revision: Long,
    val beforeJson: String?,
    val afterJson: String,
)

internal val CATALOG_SYNC_MIGRATION = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE catalog_sync_outbox (
                operationId TEXT NOT NULL PRIMARY KEY,
                productId TEXT NOT NULL,
                revision INTEGER NOT NULL,
                beforeJson TEXT,
                afterJson TEXT NOT NULL
            )
        """.trimIndent())
    }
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
internal suspend fun ShopDao.queueCatalogProduct(id: String, before: JSONObject?) {
    val after = catalogProductState(id)
    if (before?.toString() == after.toString()) return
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
    ))
}
