package com.nadim.bikepart.shop

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.util.Locale
import java.util.UUID

/** A public, complete publication. Sensitive fields have no representation here. */
internal data class ConfirmedCatalog(
    val datasetId: String,
    val sequence: Long,
    val categories: List<Category>,
    val products: List<ConfirmedCatalogProduct>,
    val attributes: List<CategoryAttribute>,
    val options: List<AttributeOption>,
    val makes: List<MotorcycleMake>,
    val models: List<MotorcycleModel>,
    val locations: List<StorageLocation>,
    val templates: List<ProductTemplate>,
    val aliases: List<ConfirmedBarcodeAlias>,
    val suppliers: List<Supplier> = emptyList(),
) {
    companion object {
        fun fromSnapshot(snapshot: ShopSnapshot, sequence: Long, prices: Map<String, ConfirmedSellingPrice> = emptyMap()) =
            ConfirmedCatalog(snapshot.datasetId, sequence, snapshot.categories, snapshot.products.map { product ->
                ConfirmedCatalogProduct(
                    prices[product.id] ?: ConfirmedSellingPrice(product.id, product.sku, product.priceRupees, 0, ""),
                    CatalogDraft(
                        product.title, product.categoryId, product.description, product.attributes,
                        modelIds = product.modelIds, historicalAttributes = product.historicalAttributes,
                        unitOfMeasure = product.unitOfMeasure,
                        supplierId = product.supplierId,
                        supplierPartNumber = product.supplierPartNumber,
                    ),
                    product.locationIds, product.quantity, product.lowStockThreshold, product.archived,
                )
            }, snapshot.attributes, snapshot.options, snapshot.makes, snapshot.models, snapshot.locations,
                snapshot.templates.map { it.copy(catalog = it.catalog.copy(photo = null)) },
                snapshot.barcodeAliases.map { ConfirmedBarcodeAlias(it.namespace, it.code, it.target) },
                snapshot.suppliers)
    }
}

internal data class ConfirmedCatalogProduct(
    val price: ConfirmedSellingPrice,
    val details: CatalogDraft,
    val locationIds: Set<String>,
    val quantity: Long,
    val lowStockThreshold: Long?,
    val archived: Boolean,
) {
    val id get() = price.productId
}

internal data class ConfirmedBarcodeAlias(val namespace: String, val code: String, val target: BarcodeTarget)
internal class CatalogReceiveConflict(message: String) : IllegalArgumentException(message)

internal fun ConfirmedCatalog.validate(context: Context) {
    requireStableId(datasetId)
    require(sequence > 0)
    val categoryIds = identities(categories.map { it.id })
    val productIds = identities(products.map { it.id })
    val supplierIds = identities(suppliers.map { it.id })
    val attributeIds = identities(attributes.map { it.id })
    identities(options.map { it.id })
    val makeIds = identities(makes.map { it.id })
    val modelIds = identities(models.map { it.id })
    val locationIds = identities(locations.map { it.id })
    val templateIds = identities(templates.map { it.id })
    val definitions = attributes.associateBy { it.id }
    val choiceDomains = options.groupBy { it.definitionId }.mapValues { (_, choices) -> choices.map { it.id }.toSet() }

    requireDistinctCatalogNames(categories.map { "" to it.name })
    requireDistinctCatalogNames(suppliers.map { "" to it.name })
    requireDistinctCatalogNames(makes.map { "" to it.name })
    requireDistinctCatalogNames(models.map { it.makeId to it.name })
    requireDistinctCatalogNames(locations.map { "" to it.name })
    requireDistinctCatalogNames(attributes.map { (it.productId?.let { id -> "product:$id" } ?: "category:${it.categoryId}") to it.name })
    requireDistinctCatalogNames(options.map { it.definitionId to it.name })
    require(models.all { it.makeId in makeIds })
    require(attributes.all { it.categoryId in categoryIds && (it.productId == null || it.productId in productIds) })
    require(options.all { it.definitionId in attributeIds && definitions.getValue(it.definitionId).type.isChoice })

    fun validateDetails(draft: CatalogDraft, productId: String?) {
        require(draft.title.isNotBlank() && draft.categoryId in categoryIds && draft.photo == null)
        require(draft.unitOfMeasure.isNotBlank())
        require(draft.supplierId?.let { it in supplierIds } != false)
        require(draft.modelIds.all { it in modelIds })
        require(productId == null || draft.customFields.isEmpty())
        draft.requireDistinctCustomIdentities()
        requireDistinctCatalogNames(draft.customFields.map { "" to it.name })
        val customFields = draft.customFields.associateBy { it.id }
        for (field in draft.customFields) {
            requireStableId(field.id)
            require(field.id !in definitions && (field.type.isChoice || field.options.isEmpty()))
            requireDistinctCatalogNames(field.options.map { "" to it.name })
            field.options.forEach { requireStableId(it.id); require(it.definitionId == field.id && !it.retired) }
        }
        fun validateValue(id: String, value: AttributeValue, historical: Boolean) {
            val custom = customFields[id]
            if (custom != null) {
                checkCatalogValue(custom.type, value, custom.options.map { it.id }.toSet())
            } else {
                val field = definitions.getValue(id)
                require(if (field.productId == null) historical || field.categoryId == draft.categoryId else field.productId == productId)
                checkCatalogValue(field.type, value, choiceDomains[id].orEmpty())
            }
        }
        identities(draft.historicalAttributes.map { it.id })
        draft.attributes.forEach { (id, value) -> validateValue(id, value, false) }
        draft.historicalAttributes.forEach { validateValue(it.definitionId, it.value, true) }
    }

    for (product in products) {
        val price = product.price
        require(price.sku == "BP-${product.id.uppercase(Locale.ROOT)}" && price.priceRupees >= 0)
        require(price.version >= 0 && (price.version == 0L) == price.operationId.isEmpty())
        require(product.quantity >= 0 && product.lowStockThreshold?.let { it >= 0 } != false)
        require(!product.archived || product.quantity == 0L)
        require(product.locationIds.all { it in locationIds })
        validateDetails(product.details, product.id)
    }
    templates.forEach { validateDetails(it.catalog, null) }
    require(aliases.map { it.namespace to it.code }.toSet().size == aliases.size)
    for (alias in aliases) {
        requireExternalBarcode(context, alias.namespace, alias.code)
        require(alias.target.id in if (alias.target.kind == BarcodeTargetKind.Product) productIds else templateIds)
    }
}

internal fun requireStableId(id: String) {
    require(UUID.fromString(id).toString() == id) { "Invalid catalog identity" }
}

private fun identities(ids: List<String>): Set<String> {
    ids.forEach(::requireStableId)
    return ids.toSet().also { require(it.size == ids.size) { "Duplicate catalog identity" } }
}

private fun requireDistinctCatalogNames(names: List<Pair<String, String>>) {
    val keys = names.map { (owner, name) -> owner to LookupNames.key(name) }
    require(keys.all { it.second.isNotEmpty() } && keys.toSet().size == keys.size) { "Invalid or duplicate catalog name" }
}

private fun checkCatalogValue(type: AttributeType, value: AttributeValue, choices: Set<String>) {
    require(when (value) {
        is AttributeValue.Text -> type == AttributeType.Text
        is AttributeValue.Decimal -> { exactDecimal(value.exact); type == AttributeType.Decimal }
        is AttributeValue.Choices -> type.isChoice && value.optionIds.all { it in choices } &&
            (type != AttributeType.SingleChoice || value.optionIds.size <= 1)
    }) { "Attribute value does not match its definition" }
}

@Entity(tableName = "catalog_receive_checkpoint")
internal data class CatalogReceiveCheckpoint(
    @PrimaryKey val id: Int = 1,
    val sequence: Long,
    @ColumnInfo(defaultValue = "0") val liveRevision: Long = 0,
)

@Entity(tableName = "catalog_confirmed_aliases", primaryKeys = ["namespace", "code"])
internal data class ConfirmedCatalogAlias(val namespace: String, val code: String, val kind: String, val targetId: String)

/** A confirmed count establishes a baseline between locally recorded stock events. */
@Entity(tableName = "catalog_stock_confirmations", primaryKeys = ["productId", "revision"],
    foreignKeys = [ForeignKey(entity = ProductRow::class, parentColumns = ["id"], childColumns = ["productId"])])
internal data class CatalogStockConfirmation(val productId: String, val revision: Long, val quantity: Long)

internal val CATALOG_RECEIVE_MIGRATION = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE catalog_receive_checkpoint (id INTEGER NOT NULL PRIMARY KEY, sequence INTEGER NOT NULL)")
        db.execSQL("""
            CREATE TABLE catalog_confirmed_aliases (
                namespace TEXT NOT NULL, code TEXT NOT NULL, kind TEXT NOT NULL, targetId TEXT NOT NULL,
                PRIMARY KEY(namespace, code)
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE catalog_stock_confirmations (
                productId TEXT NOT NULL, revision INTEGER NOT NULL, quantity INTEGER NOT NULL,
                PRIMARY KEY(productId, revision), FOREIGN KEY(productId) REFERENCES products(id)
            )
        """.trimIndent())
    }
}
