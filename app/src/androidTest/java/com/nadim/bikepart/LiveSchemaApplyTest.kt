package com.nadim.bikepart

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.AttributeType
import com.nadim.bikepart.shop.AttributeValue
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.canonicalLiveJson
import com.nadim.bikepart.sync.LiveSyncSession
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LiveSchemaApplyTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Test fun acceptedAttributeOptionAndProductGroupCommitTogetherWithoutEcho() = runBlocking {
        val name = "live-schema-apply-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, name).use { shop ->
                val originalCategory = shop.snapshot().categories.first().id
                val productId = shop.createProduct("Synthetic typed pad", originalCategory, "", "3", "80")
                val before = shop.snapshot()
                val product = before.products.single { it.id == productId }
                val categoryId = UUID.randomUUID().toString()
                val definitionId = UUID.randomUUID().toString()
                val optionId = UUID.randomUUID().toString()
                val session = LiveSyncSession(before.datasetId, UUID.randomUUID().toString(),
                    ShopMembership("synthetic-admin", ShopRole.Admin, emptySet()))
                val operation = UUID.randomUUID().toString()
                val stamp = JSONObject().put("editedAtMillis", "100").put("counter", "0")
                    .put("actorId", "synthetic-console").put("operationId", operation)
                fun record(key: String, fields: JSONObject, dependencies: List<String>) = JSONObject()
                    .put("recordKey", key).put("fields", fields)
                    .put("stamps", JSONObject().apply { fields.keys().forEach { put(it, stamp) } })
                    .put("deleted", false).put("dependencies", JSONArray(dependencies))
                // Deliberately not FK order: the complete graph must be validated and planned first.
                val records = listOf(
                    record("products-$productId", JSONObject().put("sku", product.sku).put("title", product.title)
                        .put("description", product.description).put("priceRupees", product.priceRupees.toString())
                        .put("threshold", JSONObject.NULL).put("archived", false)
                        .put("categoryAttributes", JSONObject().put("categoryId", categoryId)
                            .put("attributes", JSONObject().put(definitionId,
                                JSONObject().put("choices", JSONArray(listOf(optionId)))))
                            .put("historicalAttributes", JSONArray())),
                        listOf("categories-$categoryId", "attributes-$definitionId", "options-$optionId")),
                    record("options-$optionId", JSONObject().put("definitionId", definitionId)
                        .put("name", "Synthetic ceramic").put("retired", false), listOf("attributes-$definitionId")),
                    record("attributes-$definitionId", JSONObject()
                        .put("owner", JSONObject().put("categoryId", categoryId).put("productId", JSONObject.NULL))
                        .put("name", "Synthetic material").put("type", "SingleChoice")
                        .put("required", true).put("unit", "").put("retired", false), listOf("categories-$categoryId")),
                    record("categories-$categoryId", JSONObject().put("name", "Synthetic typed category")
                        .put("position", "9"), emptyList()),
                )
                val body = JSONObject().put("schemaVersion", 2).put("datasetId", session.datasetId)
                    .put("epoch", session.epoch).put("revision", 1).put("operationId", operation)
                    .put("audience", "public").put("complete", true)
                    .put("chunks", JSONArray(listOf(JSONObject().put("id", "0").put("changes", JSONArray(records)))))
                    .put("dependencies", JSONArray(listOf("categories-$categoryId", "attributes-$definitionId", "options-$optionId")))
                val payload = body.put("digest", LocalBackup.hash(canonicalLiveJson(body).toByteArray(Charsets.UTF_8))).toString()
                val queuedBefore = outboxCount(name)

                assertTrue("The accepted schema graph and typed product group must apply atomically",
                    shop.stageLiveCommit(payload, session) { true })

                Shop.open(context, name).use { reopened ->
                    val after = reopened.snapshot()
                    assertEquals("Synthetic typed category", after.categories.single { it.id == categoryId }.name)
                    val definition = after.attributes.single { it.id == definitionId }
                    assertEquals(categoryId, definition.categoryId)
                    assertEquals(AttributeType.SingleChoice, definition.type)
                    assertTrue(definition.required)
                    assertNull(definition.productId)
                    assertEquals(definitionId, after.options.single { it.id == optionId }.definitionId)
                    val projected = after.products.single { it.id == productId }
                    assertEquals(categoryId, projected.categoryId)
                    assertEquals(mapOf(definitionId to AttributeValue.Choices(setOf(optionId))), projected.attributes)
                    assertTrue(projected.historicalAttributes.isEmpty())
                    assertEquals(product.quantity, projected.quantity)
                    assertEquals(before.revision + 1L, after.revision)
                    assertEquals(1L, reopened.liveSyncAppliedRevision(session))
                    assertEquals("Remote projection must not enqueue a local edit", queuedBefore, outboxCount(name))
                    assertFalse(reopened.stageLiveCommit(payload, session) { true })
                    assertEquals(after, reopened.snapshot())
                }
                SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                    db.rawQuery("PRAGMA foreign_key_check", null).use { assertFalse(it.moveToFirst()) }
                }
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun retiredOptionRetainsExistingChoiceButRejectsANewSelection() = runBlocking {
        val name = "live-schema-retired-${UUID.randomUUID()}.db"
        try { Shop.open(context, name).use { shop ->
            val category = shop.snapshot().categories.first().id
            val definition = shop.createAttribute(category, "Synthetic retained material", AttributeType.SingleChoice)
            val option = shop.createOption(definition, "Synthetic retired ceramic")
            val selected = shop.createProduct("Synthetic existing choice", category, "", "0", "80")
            val unselected = shop.createProduct("Synthetic new choice", category, "", "0", "80")
            shop.editProduct(selected, "Synthetic existing choice", category, "",
                mapOf(definition to AttributeValue.Choices(setOf(option))))
            shop.retireOption(option)
            val session = LiveSyncSession(shop.snapshot().datasetId, UUID.randomUUID().toString(),
                ShopMembership("synthetic-admin", ShopRole.Admin, emptySet()))
            val choice = JSONObject().put(definition, JSONObject().put("choices", JSONArray(listOf(option))))
            val current = shop.snapshot().products.single { it.id == selected }
            shop.stageLiveCommit(productCommit(session, current, choice, 1), session) { true }
            assertEquals(AttributeValue.Choices(setOf(option)), shop.snapshot().products.single { it.id == selected }.attributes[definition])
            val before = shop.snapshot()
            val next = before.products.single { it.id == unselected }
            val failure = try {
                shop.stageLiveCommit(productCommit(session, next, choice, 2), session) { true }
                null
            } catch (expected: IllegalArgumentException) { expected }
            assertNotNull("A retired option cannot become a new product selection", failure)
            assertEquals("retired-option-selection", failure?.message)
            assertEquals(before, shop.snapshot())
            assertEquals(1L, shop.liveSyncAppliedRevision(session))
        } } finally { context.deleteDatabase(name) }
    }

    @Test fun customAttributeOwnerMustMatchItsProductsCategoryBeforeAnyBusinessWrite() = runBlocking {
        val name = "live-schema-owner-${UUID.randomUUID()}.db"
        try { Shop.open(context, name).use { shop ->
            val category = shop.snapshot().categories.first().id
            val product = shop.createProduct("Synthetic custom owner", category, "", "0", "80")
            val wrongCategory = shop.createCategory("Synthetic different owner category")
            val definition = UUID.randomUUID().toString()
            val session = LiveSyncSession(shop.snapshot().datasetId, UUID.randomUUID().toString(),
                ShopMembership("synthetic-admin", ShopRole.Admin, emptySet()))
            val fields = JSONObject().put("owner", JSONObject().put("categoryId", wrongCategory).put("productId", product))
                .put("name", "Synthetic mismatched owner").put("type", "Text")
                .put("required", false).put("unit", "").put("retired", false)
            val operation = UUID.randomUUID().toString()
            val stamp = JSONObject().put("editedAtMillis", "1").put("counter", "0")
                .put("actorId", "synthetic-console").put("operationId", operation)
            val dependencies = JSONArray(listOf("categories-$wrongCategory", "products-$product"))
            val record = JSONObject().put("recordKey", "attributes-$definition").put("fields", fields)
                .put("stamps", JSONObject().apply { fields.keys().forEach { put(it, stamp) } })
                .put("deleted", false).put("dependencies", dependencies)
            val body = JSONObject().put("schemaVersion", 2).put("datasetId", session.datasetId).put("epoch", session.epoch)
                .put("revision", 1).put("operationId", operation).put("audience", "public").put("complete", true)
                .put("chunks", JSONArray(listOf(JSONObject().put("id", "0").put("changes", JSONArray(listOf(record))))))
                .put("dependencies", dependencies)
            val payload = body.put("digest", LocalBackup.hash(canonicalLiveJson(body).toByteArray(Charsets.UTF_8))).toString()
            val before = shop.snapshot()
            val failure = try {
                shop.stageLiveCommit(payload, session) { true }
                null
            } catch (expected: IllegalArgumentException) { expected }
            assertNotNull("A custom definition cannot claim a category different from its product", failure)
            assertEquals("attribute-owner-mismatch", failure?.message)
            assertEquals(before, shop.snapshot())
            assertEquals(0L, shop.liveSyncAppliedRevision(session))
        } } finally { context.deleteDatabase(name) }
    }

    @Test fun retiredAttributeNameIsReservedByNormalizedPreflight() = runBlocking {
        val name = "live-schema-unique-${UUID.randomUUID()}.db"
        try { Shop.open(context, name).use { shop ->
            val category = shop.snapshot().categories.first().id
            val retained = shop.createAttribute(category, "Synthetic Reserved Material", AttributeType.Text)
            shop.retireAttribute(retained)
            val session = LiveSyncSession(shop.snapshot().datasetId, UUID.randomUUID().toString(),
                ShopMembership("synthetic-admin", ShopRole.Admin, emptySet()))
            val fields = JSONObject().put("owner", JSONObject().put("categoryId", category).put("productId", JSONObject.NULL))
                .put("name", "synthetic reserved material").put("type", "Text")
                .put("required", false).put("unit", "").put("retired", false)
            val payload = schemaCommit(session, "attributes-${UUID.randomUUID()}", fields, listOf("categories-$category"))
            val before = shop.snapshot()
            val failure = runCatching { shop.stageLiveCommit(payload, session) { true } }.exceptionOrNull()
            assertTrue("Normalized collisions with retained retired rows must fail graph preflight, not a SQL write: $failure",
                failure is IllegalArgumentException)
            assertEquals("duplicate-attribute-name", failure?.message)
            assertEquals(before, shop.snapshot())
            assertEquals(0L, shop.liveSyncAppliedRevision(session))
        } } finally { context.deleteDatabase(name) }
    }

    @Test fun invalidAcceptedValueCannotBeHiddenByANewerPendingProductGroup() = runBlocking {
        val name = "live-schema-masked-${UUID.randomUUID()}.db"
        try { Shop.open(context, name).use { shop ->
            val category = shop.snapshot().categories.first().id
            val definition = shop.createAttribute(category, "Synthetic accepted type", AttributeType.Text)
            val product = shop.createProduct("Synthetic pending typed pad", category, "", "0", "80")
            val queuedBefore = outboxCount(name)
            shop.writeCatalog("synthetic-admin") {
                editProduct(product, "Synthetic pending typed pad", category, "",
                    mapOf(definition to AttributeValue.Text("Synthetic local pending value")))
            }
            assertTrue("The newer coherent group must exist as a durable pending intent", outboxCount(name) > queuedBefore)
            val before = shop.snapshot()
            val session = LiveSyncSession(before.datasetId, UUID.randomUUID().toString(),
                ShopMembership("synthetic-admin", ShopRole.Admin, emptySet()))
            val malformed = JSONObject().put(definition, JSONObject().put("decimal", "1.5"))
            val payload = productCommit(session, before.products.single { it.id == product }, malformed, 1)
            val failure = runCatching { shop.stageLiveCommit(payload, session) { true } }.exceptionOrNull()
            assertTrue("An invalid accepted Text definition/Decimal value graph cannot be masked by pending local fields: $failure",
                failure is IllegalArgumentException)
            assertEquals("attribute-value-type", failure?.message)
            assertEquals(before, shop.snapshot())
            assertEquals(0L, shop.liveSyncAppliedRevision(session))
            assertEquals(queuedBefore + 1L, outboxCount(name))
        } } finally { context.deleteDatabase(name) }
    }

    @Test fun retiredOptionNameIsReservedByNormalizedPreflight() = runBlocking {
        val name = "live-schema-option-unique-${UUID.randomUUID()}.db"
        try { Shop.open(context, name).use { shop ->
            val category = shop.snapshot().categories.first().id
            val definition = shop.createAttribute(category, "Synthetic option scope", AttributeType.SingleChoice)
            val retained = shop.createOption(definition, "Synthetic Reserved Option")
            shop.retireOption(retained)
            val before = shop.snapshot()
            val session = LiveSyncSession(before.datasetId, UUID.randomUUID().toString(),
                ShopMembership("synthetic-admin", ShopRole.Admin, emptySet()))
            val fields = JSONObject().put("definitionId", definition).put("name", "synthetic reserved option")
                .put("retired", false)
            val failure = runCatching { shop.stageLiveCommit(schemaCommit(session, "options-${UUID.randomUUID()}",
                fields, listOf("attributes-$definition")), session) { true } }.exceptionOrNull()
            assertTrue("A retired option reserves its normalized name before SQL: $failure", failure is IllegalArgumentException)
            assertEquals("duplicate-option-name", failure?.message)
            assertEquals(before, shop.snapshot())
            assertEquals(0L, shop.liveSyncAppliedRevision(session))
        } } finally { context.deleteDatabase(name) }
    }

    @Test fun retainedCustomDefinitionKeepsOriginalCategoryWhenProductMoves() = runBlocking {
        val name = "live-schema-retained-owner-${UUID.randomUUID()}.db"
        try { Shop.open(context, name).use { shop ->
            val category = shop.snapshot().categories.first().id
            val product = shop.createProduct("Synthetic moved custom owner", category, "", "0", "80")
            val definition = shop.createCustomAttribute(product, "Synthetic retained custom field", AttributeType.Text)
            val destination = shop.createCategory("Synthetic custom destination")
            val before = shop.snapshot()
            val current = before.products.single { it.id == product }
            val session = LiveSyncSession(before.datasetId, UUID.randomUUID().toString(),
                ShopMembership("synthetic-admin", ShopRole.Admin, emptySet()))
            val attributes = JSONObject().put(definition, JSONObject().put("text", "Synthetic retained value"))
            assertTrue(shop.stageLiveCommit(productCommit(session, current.copy(categoryId = destination), attributes, 1), session) { true })
            val after = shop.snapshot()
            assertEquals(destination, after.products.single { it.id == product }.categoryId)
            assertEquals(category, after.attributes.single { it.id == definition }.categoryId)
            assertEquals(AttributeValue.Text("Synthetic retained value"), after.products.single { it.id == product }.attributes[definition])
        } } finally { context.deleteDatabase(name) }
    }

    @Test fun acceptedCategoryCollisionCannotBeHiddenByPendingRenameOfAnotherHead() = runBlocking {
        val name = "live-schema-masked-name-${UUID.randomUUID()}.db"
        try { Shop.open(context, name).use { shop ->
            val category = shop.createCategory("Synthetic accepted reserved category")
            val session = LiveSyncSession(shop.snapshot().datasetId, UUID.randomUUID().toString(),
                ShopMembership("synthetic-admin", ShopRole.Admin, emptySet()))
            shop.stageLiveCommit(schemaCommit(session, "categories-$category",
                JSONObject().put("name", "Synthetic accepted reserved category"), emptyList()), session) { true }
            val queuedBefore = outboxCount(name)
            shop.writeCatalog("synthetic-admin") { renameCategory(category, "Synthetic pending renamed category") }
            assertEquals(queuedBefore + 1L, outboxCount(name))
            val before = shop.snapshot()
            val failure = runCatching { shop.stageLiveCommit(schemaCommit(session, "categories-${UUID.randomUUID()}",
                JSONObject().put("name", "synthetic accepted reserved category"), emptyList(), revision = 2), session) { true } }.exceptionOrNull()
            assertTrue("Accepted heads, not optimistic renamed rows, reserve normalized names: $failure", failure is IllegalArgumentException)
            assertEquals("duplicate-category-name", failure?.message)
            assertEquals(before, shop.snapshot())
            assertEquals(1L, shop.liveSyncAppliedRevision(session))
            assertEquals(queuedBefore + 1L, outboxCount(name))
        } } finally { context.deleteDatabase(name) }
    }

    @Test fun validAcceptedNamesStageAnInvalidOptimisticGraphWithoutBusinessWrites() = runBlocking {
        val name = "live-schema-optimistic-name-${UUID.randomUUID()}.db"
        try { Shop.open(context, name).use { shop ->
            val category = shop.createCategory("Synthetic original optimistic category")
            val session = LiveSyncSession(shop.snapshot().datasetId, UUID.randomUUID().toString(),
                ShopMembership("synthetic-admin", ShopRole.Admin, emptySet()))
            shop.stageLiveCommit(schemaCommit(session, "categories-$category",
                JSONObject().put("name", "Synthetic original optimistic category"), emptyList()), session) { true }
            val queuedBefore = outboxCount(name)
            shop.writeCatalog("synthetic-admin") { renameCategory(category, "Synthetic optimistic collision") }
            assertEquals(queuedBefore + 1L, outboxCount(name))
            val before = shop.snapshot()
            assertFalse(shop.stageLiveCommit(schemaCommit(session, "categories-${UUID.randomUUID()}",
                JSONObject().put("name", "synthetic optimistic collision"), emptyList(), revision = 2), session) { true })
            SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT messageCode,retryState FROM live_sync_errors", null).use { rows ->
                    assertTrue(rows.moveToFirst())
                    assertEquals("pending-uniqueness-conflict", rows.getString(0))
                    assertEquals("waiting", rows.getString(1))
                }
                db.rawQuery("SELECT COUNT(*) FROM live_sync_inbox WHERE revision=2", null).use { rows ->
                    assertTrue(rows.moveToFirst()); assertEquals("Complete commit stays durably staged", 1L, rows.getLong(0))
                }
            }
            assertEquals(before, shop.snapshot())
            assertEquals(1L, shop.liveSyncAppliedRevision(session))
            assertEquals(queuedBefore + 1L, outboxCount(name))
        } } finally { context.deleteDatabase(name) }
    }

    @Test fun deletedCategoryNameIsReservedByNormalizedPreflight() = runBlocking {
        val name = "live-schema-deleted-name-${UUID.randomUUID()}.db"
        try { Shop.open(context, name).use { shop ->
            val category = shop.createCategory("Synthetic Deleted Reserved Category")
            val session = LiveSyncSession(shop.snapshot().datasetId, UUID.randomUUID().toString(),
                ShopMembership("synthetic-admin", ShopRole.Admin, emptySet()))
            shop.stageLiveCommit(schemaCommit(session, "categories-$category",
                JSONObject().put("name", "Synthetic Deleted Reserved Category"), emptyList(), deleted = true), session) { true }
            val before = shop.snapshot()
            val failure = runCatching { shop.stageLiveCommit(schemaCommit(session, "categories-${UUID.randomUUID()}",
                JSONObject().put("name", "synthetic deleted reserved category"), emptyList(), revision = 2), session) { true } }.exceptionOrNull()
            assertTrue("Deleted categories reserve their normalized names before SQL: $failure", failure is IllegalArgumentException)
            assertEquals("duplicate-category-name", failure?.message)
            assertEquals(before, shop.snapshot())
            assertEquals(1L, shop.liveSyncAppliedRevision(session))
        } } finally { context.deleteDatabase(name) }
    }

    @Test fun newerHistoryTruncationAndClearWinWithoutOldGroupResurrection() = runBlocking {
        val name = "live-schema-history-lww-${UUID.randomUUID()}.db"
        try { Shop.open(context, name).use { shop ->
            val category = shop.snapshot().categories.first().id
            val first = shop.createAttribute(category, "Synthetic first historical field", AttributeType.Text)
            val second = shop.createAttribute(category, "Synthetic second historical field", AttributeType.Text)
            val productId = shop.createProduct("Synthetic historical product", category, "", "3", "80")
            val product = shop.snapshot().products.single { it.id == productId }
            val session = LiveSyncSession(shop.snapshot().datasetId, UUID.randomUUID().toString(), ShopMembership("synthetic-admin", ShopRole.Admin, emptySet()))
            val firstHistory = JSONObject().put("id", UUID.randomUUID().toString()).put("definitionId", first).put("value", JSONObject().put("text", "Synthetic old A"))
            val secondHistory = JSONObject().put("id", UUID.randomUUID().toString()).put("definitionId", second).put("value", JSONObject().put("text", "Synthetic old B"))
            val history = JSONArray(listOf(firstHistory, secondHistory))
            val queuedBefore = outboxCount(name)
            assertTrue(shop.stageLiveCommit(productCommit(session, product, JSONObject(), 1, history), session) { true })
            assertEquals(2, shop.snapshot().products.single().historicalAttributes.size)
            assertTrue(shop.stageLiveCommit(productCommit(session, product, JSONObject(), 2, JSONArray(listOf(firstHistory))), session) { true })
            assertEquals(listOf(firstHistory.getString("id")), shop.snapshot().products.single().historicalAttributes.map { it.id })
            assertTrue(shop.stageLiveCommit(productCommit(session, product, JSONObject(), 3, JSONArray()), session) { true })
            assertTrue(shop.snapshot().products.single().historicalAttributes.isEmpty())
            assertFalse(shop.stageLiveCommit(productCommit(session, product, JSONObject(), 4, history, editedAtMillis = 1), session) { true })
            assertTrue(shop.snapshot().products.single().historicalAttributes.isEmpty())
            assertEquals(4L, shop.liveSyncAppliedRevision(session))
            assertEquals(3L, shop.snapshot().products.single().quantity)
            assertEquals(queuedBefore, outboxCount(name))
            Shop.open(context, name).use { reopened -> assertTrue(reopened.snapshot().products.single().historicalAttributes.isEmpty()) }
        } } finally { context.deleteDatabase(name) }
    }

    private fun schemaCommit(session: LiveSyncSession, key: String, fields: JSONObject, dependencies: List<String>,
        revision: Long = 1, deleted: Boolean = false): String {
        val operation = UUID.randomUUID().toString()
        val stamp = JSONObject().put("editedAtMillis", "1").put("counter", "0")
            .put("actorId", "synthetic-console").put("operationId", operation)
        val record = JSONObject().put("recordKey", key).put("fields", fields)
            .put("stamps", JSONObject().apply {
                fields.keys().forEach { put(it, stamp) }
                if (deleted) put("\$deleted", stamp)
            })
            .put("deleted", deleted).put("dependencies", JSONArray(dependencies))
        val body = JSONObject().put("schemaVersion", 2).put("datasetId", session.datasetId).put("epoch", session.epoch)
            .put("revision", revision).put("operationId", operation).put("audience", "public").put("complete", true)
            .put("chunks", JSONArray(listOf(JSONObject().put("id", "0").put("changes", JSONArray(listOf(record))))))
            .put("dependencies", JSONArray(dependencies))
        return body.put("digest", LocalBackup.hash(canonicalLiveJson(body).toByteArray(Charsets.UTF_8))).toString()
    }

    private fun productCommit(session: LiveSyncSession, product: com.nadim.bikepart.shop.Product,
        attributes: JSONObject, revision: Long, history: JSONArray = JSONArray(), editedAtMillis: Long = revision): String {
        val fields = JSONObject().put("sku", product.sku).put("title", product.title)
            .put("description", product.description).put("priceRupees", product.priceRupees.toString())
            .put("threshold", JSONObject.NULL).put("archived", false)
            .put("categoryAttributes", JSONObject().put("categoryId", product.categoryId)
                .put("attributes", attributes).put("historicalAttributes", history))
        val dependencies = mutableSetOf("categories-${product.categoryId}")
        attributes.keys().forEach { id ->
            dependencies += "attributes-$id"
            val choices = attributes.getJSONObject(id).optJSONArray("choices")
            if (choices != null) for (i in 0 until choices.length()) dependencies += "options-${choices.getString(i)}"
        }
        for (index in 0 until history.length()) dependencies += "attributes-${history.getJSONObject(index).getString("definitionId")}"
        val operation = UUID.randomUUID().toString()
        val stamp = JSONObject().put("editedAtMillis", editedAtMillis.toString()).put("counter", "0")
            .put("actorId", "synthetic-console").put("operationId", operation)
        val record = JSONObject().put("recordKey", "products-${product.id}").put("fields", fields)
            .put("stamps", JSONObject().apply { fields.keys().forEach { put(it, stamp) } })
            .put("deleted", false).put("dependencies", JSONArray(dependencies.toList()))
        val body = JSONObject().put("schemaVersion", 2).put("datasetId", session.datasetId).put("epoch", session.epoch)
            .put("revision", revision).put("operationId", operation).put("audience", "public").put("complete", true)
            .put("chunks", JSONArray(listOf(JSONObject().put("id", "0").put("changes", JSONArray(listOf(record))))))
            .put("dependencies", JSONArray(dependencies.toList()))
        return body.put("digest", LocalBackup.hash(canonicalLiveJson(body).toByteArray(Charsets.UTF_8))).toString()
    }

    private fun outboxCount(name: String): Long = SQLiteDatabase.openDatabase(
        context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY,
    ).use { db -> db.rawQuery("SELECT COUNT(*) FROM live_sync_outbox", null).use { row ->
        assertTrue(row.moveToFirst())
        row.getLong(0)
    } }
}
