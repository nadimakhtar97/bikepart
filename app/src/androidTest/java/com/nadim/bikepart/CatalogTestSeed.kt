package com.nadim.bikepart

import android.content.Context
import androidx.room.withTransaction
import com.nadim.bikepart.shop.AttributeRow
import com.nadim.bikepart.shop.AttributeValue
import com.nadim.bikepart.shop.AttributeValueRow
import com.nadim.bikepart.shop.BalanceRow
import com.nadim.bikepart.shop.BarcodeAliasRow
import com.nadim.bikepart.shop.CatalogReceiveCheckpoint
import com.nadim.bikepart.shop.CategoryRow
import com.nadim.bikepart.shop.ConfirmedSellingPrice
import com.nadim.bikepart.shop.FitmentRow
import com.nadim.bikepart.shop.LiveSyncCheckpointRow
import com.nadim.bikepart.shop.LocationRow
import com.nadim.bikepart.shop.LookupNames
import com.nadim.bikepart.shop.MakeRow
import com.nadim.bikepart.shop.ModelRow
import com.nadim.bikepart.shop.OptionRow
import com.nadim.bikepart.shop.ProductLocationRow
import com.nadim.bikepart.shop.ProductRow
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.StateRow
import com.nadim.bikepart.shop.TemplateRow
import com.nadim.bikepart.shop.encode
import org.json.JSONArray

internal suspend fun seedCatalog(
    context: Context,
    databaseName: String,
    snapshot: ShopSnapshot,
    adoptDataset: Boolean = true,
    productIds: Set<String>? = null,
) {
    val db = Shop.openDatabase(context, databaseName)
    try {
        db.withTransaction {
            val dao = db.dao()
            val state = dao.state() ?: StateRow(datasetId = snapshot.datasetId)
            if (adoptDataset && state.datasetId != snapshot.datasetId) {
                dao.deletePristineOptions()
                dao.deletePristineAttributes()
                dao.deletePristineCategories()
            }
            dao.putState(state.copy(
                datasetId = if (adoptDataset) snapshot.datasetId else state.datasetId,
                revision = state.revision + 1,
            ))

            val existingCategories = dao.categories().associateBy { it.id }
            snapshot.categories.forEachIndexed { position, category ->
                val row = CategoryRow(category.id, category.name, LookupNames.key(category.name), position,
                    deleted = existingCategories[category.id]?.deleted ?: false)
                if (category.id in existingCategories) dao.updateCategory(row) else dao.insertCategory(row)
            }

            val existingMakes = dao.makes().associateBy { it.id }
            snapshot.makes.forEach { make ->
                val row = MakeRow(make.id, make.name, LookupNames.key(make.name), make.retired)
                if (make.id in existingMakes) dao.updateMake(row) else dao.insertMake(row)
            }

            val existingModels = dao.models().associateBy { it.id }
            snapshot.models.forEach { model ->
                val row = ModelRow(model.id, model.makeId, model.name, LookupNames.key(model.name), model.retired)
                if (model.id in existingModels) dao.updateModel(row) else dao.insertModel(row)
            }

            val existingLocations = dao.locations().associateBy { it.id }
            snapshot.locations.forEach { location ->
                val row = LocationRow(location.id, location.name, LookupNames.key(location.name), location.retired)
                if (location.id in existingLocations) dao.updateLocation(row) else dao.insertLocation(row)
            }

            val existingProducts = dao.products().associateBy { it.id }
            val existingBalances = dao.balances().associateBy { it.productId }
            val selectedProducts = snapshot.products.filter { productIds == null || it.id in productIds }
            selectedProducts.forEach { product ->
                val existing = existingProducts[product.id]
                val row = ProductRow(product.id, product.sku, product.title, product.categoryId, product.description,
                    product.priceRupees, product.lowStockThreshold, product.archived, product.buyingPriceRupees,
                    existing?.deleted ?: false)
                if (existing == null) dao.insertProduct(row) else dao.updateProduct(row)
                dao.putConfirmedSellingPrice(ConfirmedSellingPrice(product.id, product.sku, product.priceRupees, 0, ""))

                val balance = BalanceRow(product.id, product.quantity)
                if (existingBalances[product.id] == null) dao.insertBalance(balance) else dao.updateBalance(balance)
            }

            val existingAttributes = dao.attributes().associateBy { it.id }
            snapshot.attributes.forEach { field ->
                val ownerKey = field.productId?.let { "product:$it" } ?: "category:${field.categoryId}"
                val row = AttributeRow(field.id, field.categoryId, field.name, LookupNames.key(field.name),
                    field.type.name, field.required, field.unit, field.productId, ownerKey, field.retired)
                if (field.id in existingAttributes) dao.updateAttribute(row) else dao.insertAttribute(row)
            }

            val existingOptions = dao.options().associateBy { it.id }
            snapshot.options.forEach { option ->
                val row = OptionRow(option.id, option.definitionId, option.name, LookupNames.key(option.name), option.retired)
                if (option.id in existingOptions) dao.updateOption(row) else dao.insertOption(row)
            }

            selectedProducts.forEach { product ->
                dao.deleteValues(product.id)
                dao.insertValues(
                    product.attributes.map { (definitionId, value) -> value.toRow(product.id, definitionId, "") } +
                        product.historicalAttributes.map { value -> value.value.toRow(product.id, value.definitionId, value.id) }
                )

                dao.deleteFitments(product.id)
                dao.insertFitments(product.modelIds.map { FitmentRow(product.id, it) })

                dao.deleteLocations(product.id)
                dao.insertLocations(product.locationIds.map { ProductLocationRow(product.id, it) })
            }

            val existingTemplates = dao.templates().associateBy { it.id }
            snapshot.templates.forEach { template ->
                val row = TemplateRow(template.id, template.catalog.categoryId,
                    template.catalog.copy(photo = null).encode(), template.retired)
                if (template.id in existingTemplates) dao.updateTemplate(row) else dao.insertTemplate(row)
            }

            snapshot.barcodeAliases.forEach { alias ->
                dao.putBarcodeAlias(BarcodeAliasRow(alias.namespace, alias.code, alias.target.kind.name, alias.target.id, 0))
            }

            dao.putCatalogCheckpoint(CatalogReceiveCheckpoint(sequence = 1))
        }
    } finally {
        db.close()
    }
}

internal suspend fun seedLiveBaseline(context: Context, databaseName: String, epoch: String) {
    val db = Shop.openDatabase(context, databaseName)
    try {
        db.dao().putLiveSyncCheckpoint(LiveSyncCheckpointRow(epoch, "public", appliedRevision = 1))
    } finally {
        db.close()
    }
}

private fun AttributeValue.toRow(productId: String, definitionId: String, historyId: String): AttributeValueRow = when (this) {
    is AttributeValue.Text -> AttributeValueRow(productId, definitionId, text, null, null, historyId)
    is AttributeValue.Decimal -> AttributeValueRow(productId, definitionId, null, exact, null, historyId)
    is AttributeValue.Choices -> AttributeValueRow(productId, definitionId, null, null,
        JSONArray(optionIds.sorted()).toString(), historyId)
}
