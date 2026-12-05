package com.nadim.bikepart.shop

import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.nadim.bikepart.sync.RoomCatalogWire
import com.nadim.bikepart.sync.toCatalogMap
import org.json.JSONArray
import org.json.JSONObject

@Entity(tableName = "catalog_mutations")
internal data class CatalogMutation(
    @PrimaryKey val operationId: String,
    val revision: Long,
    val actorUid: String,
    val changes: String,
    val conflict: String? = null,
) {
    fun edits(): List<CatalogRecordEdit> {
        val source = JSONArray(changes)
        return List(source.length()) { index ->
            val record = source.getJSONObject(index)
            CatalogRecordEdit(record.getString("key"),
                record.optJSONObject("before")?.toCatalogMap(), record.getJSONObject("after").toCatalogMap())
        }
    }
}

internal val CATALOG_MUTATION_MIGRATION = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE catalog_receive_checkpoint ADD COLUMN liveRevision INTEGER NOT NULL DEFAULT 0")
        db.execSQL("""
            CREATE TABLE catalog_mutations (
                operationId TEXT NOT NULL PRIMARY KEY,
                revision INTEGER NOT NULL,
                actorUid TEXT NOT NULL,
                changes TEXT NOT NULL,
                conflict TEXT
            )
        """.trimIndent())
    }
}

internal data class CatalogRecordEdit(
    val key: String,
    val before: Map<String, Any?>?,
    val after: Map<String, Any?>,
) {
    fun fields() = after.filter { (field, value) ->
        field != "_lww" && (before == null || before[field] != value)
    }

    fun dependencies(): Set<String> = buildSet {
        fun reference(kind: String, id: Any?) { if (id is String) add("$kind-$id") }
        when (key.substringBefore('-')) {
            "models" -> reference("makes", after["make"])
            "attributes" -> {
                reference("categories", after["category"])
                reference("products", after["product"])
            }
            "options" -> reference("attributes", after["definition"])
            "products", "templates" -> {
                val draft = decodeCatalog(after["details"] as String)
                reference("categories", draft.categoryId)
                reference("suppliers", draft.supplierId)
                draft.modelIds.forEach { reference("models", it) }
                (after["locations"] as? List<*>)?.forEach { reference("locations", it) }
                val templateFields = draft.customFields.map { it.id }.toSet()
                val values = draft.attributes.toList() + draft.historicalAttributes.map { it.definitionId to it.value }
                for ((field, value) in values) {
                    if (field in templateFields) continue
                    reference("attributes", field)
                    if (value is AttributeValue.Choices) value.optionIds.forEach { reference("options", it) }
                }
            }
            "aliases" -> reference(
                if (after["kind"] == BarcodeTargetKind.Product.name) "products" else "templates",
                after["target"],
            )
        }
    }

    fun encode() = JSONObject()
        .put("key", key)
        .put("before", before?.let(::JSONObject) ?: JSONObject.NULL)
        .put("after", JSONObject(after))
}

internal fun catalogRecordEdits(before: ShopSnapshot, after: ShopSnapshot): List<CatalogRecordEdit> {
    val previous = RoomCatalogWire.rows(ConfirmedCatalog.fromSnapshot(before, 1))
    val updated = RoomCatalogWire.rows(ConfirmedCatalog.fromSnapshot(after, 1))
    return updated.mapNotNull { (key, new) ->
        val old = previous[key]
        val local = if (key.startsWith("products-") && old != null) {
            // Stock changes have their own transport. New products carry their opening stock.
            new + ("quantity" to old["quantity"])
        } else new
        CatalogRecordEdit(key, old, local).takeIf { it.fields().isNotEmpty() }
    }
}

internal fun List<CatalogRecordEdit>.encodeCatalogEdits() = JSONArray(map(CatalogRecordEdit::encode)).toString()
