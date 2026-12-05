package com.nadim.bikepart.sync

import com.nadim.bikepart.shop.AttributeOption
import com.nadim.bikepart.shop.AttributeType
import com.nadim.bikepart.shop.BarcodeTarget
import com.nadim.bikepart.shop.BarcodeTargetKind
import com.nadim.bikepart.shop.Category
import com.nadim.bikepart.shop.CategoryAttribute
import com.nadim.bikepart.shop.ConfirmedBarcodeAlias
import com.nadim.bikepart.shop.ConfirmedCatalog
import com.nadim.bikepart.shop.ConfirmedCatalogProduct
import com.nadim.bikepart.shop.ConfirmedSellingPrice
import com.nadim.bikepart.shop.MotorcycleMake
import com.nadim.bikepart.shop.MotorcycleModel
import com.nadim.bikepart.shop.ProductTemplate
import com.nadim.bikepart.shop.StorageLocation
import com.nadim.bikepart.shop.Supplier
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.decodeCatalog
import com.nadim.bikepart.shop.encode
import org.json.JSONArray
import org.json.JSONObject

/** Version 1 contains public records. The manifest supplies the publication identity. */
internal object RoomCatalogWire {
    const val VERSION = 1L

    fun encode(catalog: ConfirmedCatalog): ByteArray =
        publication(catalog).toString().toByteArray(Charsets.UTF_8)

    private fun publication(catalog: ConfirmedCatalog) = record(
        "categories" to catalog.categories.rows { record("id" to it.id, "name" to it.name) },
        "suppliers" to catalog.suppliers.rows {
            record("id" to it.id, "name" to it.name, "contact" to it.contact, "notes" to it.notes, "retired" to it.retired)
        },
        "products" to catalog.products.rows {
            record("id" to it.id, "sku" to it.price.sku, "price" to it.price.priceRupees,
                "priceVersion" to it.price.version, "priceOperationId" to it.price.operationId,
                "details" to it.details.copy(photo = null).encode(), "locations" to JSONArray(it.locationIds.sorted()),
                "quantity" to it.quantity, "threshold" to it.lowStockThreshold, "archived" to it.archived)
        },
        "attributes" to catalog.attributes.rows {
            record("id" to it.id, "category" to it.categoryId, "name" to it.name, "type" to it.type.name,
                "required" to it.required, "unit" to it.unit, "product" to it.productId, "retired" to it.retired)
        },
        "options" to catalog.options.rows {
            record("id" to it.id, "definition" to it.definitionId, "name" to it.name, "retired" to it.retired)
        },
        "makes" to catalog.makes.rows { record("id" to it.id, "name" to it.name, "retired" to it.retired) },
        "models" to catalog.models.rows {
            record("id" to it.id, "make" to it.makeId, "name" to it.name, "retired" to it.retired)
        },
        "locations" to catalog.locations.rows { record("id" to it.id, "name" to it.name, "retired" to it.retired) },
        "templates" to catalog.templates.rows {
            record("id" to it.id, "details" to it.catalog.copy(photo = null).encode(), "retired" to it.retired)
        },
        "aliases" to catalog.aliases.rows {
            record("namespace" to it.namespace, "code" to it.code, "kind" to it.target.kind.name, "target" to it.target.id)
        },
    )

    fun decode(bytes: ByteArray, datasetId: String, sequence: Long): ConfirmedCatalog {
        return decode(JSONObject(bytes.decodeToString(throwOnInvalidSequence = true)), datasetId, sequence)
    }

    private fun decode(source: JSONObject, datasetId: String, sequence: Long): ConfirmedCatalog {
        source.requireFieldsWithOptional(
            required = setOf("categories", "products", "attributes", "options", "makes", "models", "locations", "templates", "aliases"),
            optional = setOf("suppliers"),
        )
        val suppliers = if (source.has("suppliers")) {
            source.rows("suppliers") {
                requireFields("id", "name", "contact", "notes", "retired")
                Supplier(text("id"), text("name"), text("contact"), text("notes"), bool("retired"))
            }
        } else emptyList()
        return ConfirmedCatalog(
            datasetId, sequence,
            source.rows("categories") {
                requireFields("id", "name")
                Category(text("id"), text("name"))
            },
            source.rows("products") {
                requireFields("id", "sku", "price", "priceVersion", "priceOperationId", "details", "locations", "quantity", "threshold", "archived")
                ConfirmedCatalogProduct(
                    ConfirmedSellingPrice(text("id"), text("sku"), whole("price"), whole("priceVersion"), text("priceOperationId")),
                    decodeCatalog(text("details")), strings("locations"), whole("quantity"),
                    if (isNull("threshold")) null else whole("threshold"), bool("archived"),
                )
            },
            source.rows("attributes") {
                requireFields("id", "category", "name", "type", "required", "unit", "product", "retired")
                CategoryAttribute(text("id"), text("category"), text("name"), AttributeType.valueOf(text("type")),
                    bool("required"), text("unit"), if (isNull("product")) null else text("product"), bool("retired"))
            },
            source.rows("options") {
                requireFields("id", "definition", "name", "retired")
                AttributeOption(text("id"), text("definition"), text("name"), bool("retired"))
            },
            source.rows("makes") {
                requireFields("id", "name", "retired")
                MotorcycleMake(text("id"), text("name"), bool("retired"))
            },
            source.rows("models") {
                requireFields("id", "make", "name", "retired")
                MotorcycleModel(text("id"), text("make"), text("name"), bool("retired"))
            },
            source.rows("locations") {
                requireFields("id", "name", "retired")
                StorageLocation(text("id"), text("name"), bool("retired"))
            },
            source.rows("templates") {
                requireFields("id", "details", "retired")
                ProductTemplate(text("id"), decodeCatalog(text("details")), bool("retired"))
            },
            source.rows("aliases") {
                requireFields("namespace", "code", "kind", "target")
                ConfirmedBarcodeAlias(text("namespace"), text("code"), BarcodeTarget(BarcodeTargetKind.valueOf(text("kind")), text("target")))
            },
            suppliers = suppliers,
        )
    }

    private val kinds = listOf("categories", "suppliers", "products", "attributes", "options", "makes",
        "models", "locations", "templates", "aliases")

    fun rows(catalog: ConfirmedCatalog): Map<String, Map<String, Any?>> {
        val source = publication(catalog)
        return buildMap {
            for (kind in kinds) {
                val array = source.getJSONArray(kind)
                for (index in 0 until array.length()) {
                    val row = array.getJSONObject(index)
                    val id = if (kind == "aliases") {
                        aliasId(row.getString("namespace"), row.getString("code"))
                    } else row.getString("id")
                    put("$kind-$id", row.toCatalogMap())
                }
            }
        }
    }

    fun assemble(seed: ConfirmedCatalog, rows: Map<String, Map<String, Any?>>): ConfirmedCatalog {
        val result = JSONObject()
        for (kind in kinds) {
            val values = rows.filterKeys { it.startsWith("$kind-") }.values.map { row -> JSONObject(row - "_lww") }
            result.put(kind, JSONArray(values))
        }
        return decode(result, seed.datasetId, seed.sequence)
    }

    fun aliasId(namespace: String, code: String) =
        LocalBackup.hash(JSONArray(listOf(namespace, code)).toString().toByteArray(Charsets.UTF_8))

    private fun record(vararg fields: Pair<String, Any?>) =
        JSONObject().apply { fields.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) } }

    private fun <T> List<T>.rows(write: (T) -> JSONObject) = JSONArray(map(write))

    private fun <T> JSONObject.rows(key: String, read: JSONObject.() -> T): List<T> {
        val array = getJSONArray(key)
        return List(array.length()) { read(array.getJSONObject(it)) }
    }

    private fun JSONObject.text(key: String): String = get(key) as String
    private fun JSONObject.bool(key: String): Boolean = get(key) as Boolean
    private fun JSONObject.whole(key: String): Long = when (val value = get(key)) {
        is Int -> value.toLong()
        is Long -> value
        else -> throw IllegalArgumentException("Catalog field $key must be an integer")
    }

    private fun JSONObject.strings(key: String): Set<String> {
        val array = getJSONArray(key)
        return List(array.length()) { array.get(it) as String }.toSet().also { require(it.size == array.length()) }
    }

    private fun JSONObject.requireFields(vararg fields: String) {
        require(keys().asSequence().toSet() == fields.toSet()) { "Invalid public catalog fields" }
    }

    private fun JSONObject.requireFieldsWithOptional(required: Set<String>, optional: Set<String>) {
        val present = keys().asSequence().toSet()
        require(present.containsAll(required) && (present - required).all { it in optional }) {
            "Invalid public catalog fields"
        }
    }
}


internal fun JSONObject.toCatalogMap(): Map<String, Any?> =
    keys().asSequence().associateWith { key -> get(key).catalogValue() }

private fun Any?.catalogValue(): Any? = when {
    this == null || this == JSONObject.NULL -> null
    this is JSONObject -> toCatalogMap()
    this is JSONArray -> List(length()) { index -> get(index).catalogValue() }
    this is Int -> toLong()
    else -> this
}
