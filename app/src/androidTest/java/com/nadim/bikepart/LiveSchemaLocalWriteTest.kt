package com.nadim.bikepart

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.AttributeType
import com.nadim.bikepart.shop.AttributeValue
import com.nadim.bikepart.shop.Shop
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LiveSchemaLocalWriteTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private suspend fun withShop(action: suspend (Shop, String) -> Unit) {
        val name = "live-schema-local-${UUID.randomUUID()}.db"
        try { Shop.open(context, name).use { action(it, name) } } finally { context.deleteDatabase(name) }
    }
    private fun intents(name: String): List<JSONObject> = SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null,
        SQLiteDatabase.OPEN_READONLY).use { db -> db.rawQuery("SELECT payloadJson FROM live_sync_outbox ORDER BY editedAtMillis,counter,operationId", null).use { rows ->
            buildList { while (rows.moveToNext()) add(JSONObject(rows.getString(0))) }
        } }

    @Test fun deletedCategoryRejectsSchemaMutationsWithoutChangingRowsOrIntents() = runBlocking { withShop { shop, name ->
        val category = shop.createCategory("Synthetic frozen schema")
        val field = shop.createAttribute(category, "Synthetic choice", com.nadim.bikepart.shop.AttributeType.SingleChoice)
        val option = shop.createOption(field, "Synthetic retained option")
        val admin = com.nadim.bikepart.sync.ShopMembership("synthetic-admin", com.nadim.bikepart.sync.ShopRole.Admin, emptySet())
        shop.deleteCategory(category, admin)
        val before = shop.snapshot()
        val captured = intents(name).map { it.toString() }
        val actions: List<suspend Shop.() -> Unit> = listOf(
            { setAttributeRequired(field, true) }, { retireOption(option) },
            { replaceAttribute(field, "Synthetic replacement", com.nadim.bikepart.shop.AttributeType.Text) },
            { retireAttribute(field) }, { createOption(field, "New unavailable option") })
        for (action in actions) {
            assertTrue("Deleted-category schema mutations must fail at the domain boundary", runCatching { shop.writeCatalog(admin.uid, action) }.isFailure)
            assertEquals(before, shop.snapshot())
            assertEquals(captured, intents(name).map { it.toString() })
        }
    } }

    @Test fun enrolledAttributeCreationBecomesPendingAgainstItsAcceptedCategory() = runBlocking { withShop { shop, name ->
        val category = shop.snapshot().categories.first()
        val session = com.nadim.bikepart.sync.LiveSyncSession(shop.snapshot().datasetId, UUID.randomUUID().toString(),
            com.nadim.bikepart.sync.ShopMembership("synthetic-admin", com.nadim.bikepart.sync.ShopRole.Admin, emptySet()))
        val database = Shop.openDatabase(context, name)
        try { database.dao().putLiveRecordVersion(com.nadim.bikepart.shop.LiveRecordVersionRow("public", "categories-${category.id}",
            "{\"name\":\"Synthetic accepted category\",\"position\":\"0\"}", "{}", false, 1)) } finally { database.close() }
        assertTrue(shop.enrollLiveProductEdits("shops/synthetic", session) { true })
        val id = shop.writeCatalog(session.member.uid) { createAttribute(category.id, "Synthetic bound field", com.nadim.bikepart.shop.AttributeType.Text) }
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT state FROM live_sync_outbox", null).use {
                assertTrue("Attribute intent must be durable", it.moveToFirst())
                assertEquals("An explicitly enrolled attribute with accepted parent must be uploadable", "pending", it.getString(0))
            }
        }
        assertEquals(setOf("attributes-$id"), com.nadim.bikepart.shop.readLiveProductCapture(shop.liveProductOutbox(session).single()).recordKeys)
    } }

    @Test fun categoryRenameDoesNotInventOtherCategoriesPositionEdits() = runBlocking { withShop { shop, name ->
        val first = shop.createCategory("Synthetic aaa")
        val second = shop.createCategory("Synthetic middle")
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, 0).use { db ->
            db.execSQL("UPDATE categories SET position=0 WHERE id IN (?,?)", arrayOf(first, second))
        }
        shop.writeCatalog("synthetic-admin") { renameCategory(first, "Synthetic zzz") }
        val changes = intents(name).single().getJSONArray("changes")
        assertEquals("Renaming a category must not stamp incidental list-order changes", 1, changes.length())
        assertEquals("categories-$first", changes.getJSONObject(0).getString("recordKey"))
        assertEquals(setOf("name"), changes.getJSONObject(0).getJSONObject("fields").keys().asSequence().toSet())
    } }

    @Test fun categorySwapCapturesTheOriginalHistoricalValueIdentity() = runBlocking { withShop { shop, name ->
        val oldCategory = shop.createCategory("Synthetic original category")
        val newCategory = shop.createCategory("Synthetic replacement category")
        val field = shop.createAttribute(oldCategory, "Synthetic old marking", com.nadim.bikepart.shop.AttributeType.Text)
        val id = shop.createProduct("Synthetic moved pad", oldCategory, "", "2", "80", attributes = mapOf(
            field to com.nadim.bikepart.shop.AttributeValue.Text("Retained marking")))
        shop.writeCatalog("synthetic-admin") { editProduct(id, "Synthetic moved pad", newCategory, "Moved coherently") }
        val historical = shop.snapshot().products.single().historicalAttributes.single()
        val group = intents(name).single().getJSONArray("changes").getJSONObject(0).getJSONObject("fields").getJSONObject("categoryAttributes")
        assertNotNull("A category swap must capture historical values, not silently drop them", group.optJSONArray("historicalAttributes"))
        val captured = group.getJSONArray("historicalAttributes").getJSONObject(0)
        assertEquals(historical.id, captured.getString("id"))
        assertEquals(field, captured.getString("definitionId"))
        assertEquals("Retained marking", captured.getJSONObject("value").getString("text"))
        assertEquals(2L, shop.snapshot().products.single().quantity)
    } }

    @Test fun optionCreationBeforePublicationCommitsItsDurableIntent() = runBlocking { withShop { shop, name ->
        val field = shop.snapshot().attributes.first { it.type.isChoice }
        val id = shop.writeCatalog("synthetic-admin") { createOption(field.id, "Synthetic option") }
        Shop.open(context, name).use { reopened ->
            assertEquals("Synthetic option", reopened.snapshot().options.single { it.id == id }.name)
            val queued = intents(name)
            assertEquals("An option change and its durable intent must commit together", 1, queued.size)
            val change = queued.single().getJSONArray("changes").getJSONObject(0)
            assertEquals("options-$id", change.getString("recordKey"))
            assertEquals(field.id, change.getJSONObject("fields").getString("definitionId"))
        }
    } }

    @Test fun standaloneAttributeBeforePublicationCommitsItsDurableIntent() = runBlocking { withShop { shop, name ->
        val category = shop.snapshot().categories.first().id
        val id = shop.writeCatalog("synthetic-admin") {
            createAttribute(category, "Synthetic schema marking", com.nadim.bikepart.shop.AttributeType.Text)
        }
        Shop.open(context, name).use { reopened ->
            assertEquals("Synthetic schema marking", reopened.snapshot().attributes.single { it.id == id }.name)
            val queued = intents(name)
            assertEquals("An attribute change and its durable intent must commit before publication", 1, queued.size)
            val change = queued.single().getJSONArray("changes").getJSONObject(0)
            assertEquals("attributes-$id", change.getString("recordKey"))
            assertEquals(category, change.getJSONObject("fields").getJSONObject("owner").getString("categoryId"))
            assertTrue(change.getJSONObject("fields").getJSONObject("owner").isNull("productId"))
            assertEquals("Text", change.getJSONObject("fields").getString("type"))
        }
    } }

    @Test fun templateEmbeddedChoiceOptionDoesNotRequireStandaloneOptionHead() = runBlocking { withShop { shop, name ->
        val category = shop.snapshot().categories.first().id
        val definition = UUID.randomUUID().toString()
        val option = UUID.randomUUID().toString()
        shop.saveTemplate(com.nadim.bikepart.shop.CatalogDraft(
            title = "Synthetic choice template", categoryId = category,
            customFields = listOf(com.nadim.bikepart.shop.DraftField(
                definition, "Synthetic finish", AttributeType.SingleChoice, false, "",
                listOf(com.nadim.bikepart.shop.AttributeOption(option, definition, "Synthetic red"))
            ))
        ))
        val change = intents(name).single().getJSONArray("changes").getJSONObject(0)
        assertEquals("templates-", change.getString("recordKey").substring(0, 10))
        assertEquals(setOf("categories-$category"), change.getJSONArray("dependencies").let { values ->
            (0 until values.length()).map { values.getString(it) }.toSet()
        })
        assertFalse("Embedded options are part of the template payload, not standalone heads",
            change.getJSONArray("dependencies").toString().contains("options-$option"))
        assertFalse("Private template photos must stay out of the public payload", change.toString().contains("photo"))
    } }

    @Test fun legacyCatalogRefreshCannotRestoreADeletedCategory() = runBlocking { withShop { shop, _ ->
        val category = shop.createCategory("Synthetic legacy category")
        val before = shop.snapshot()
        shop.applyConfirmedCatalog(com.nadim.bikepart.shop.ConfirmedCatalog.fromSnapshot(before, 1), false)
        val admin = com.nadim.bikepart.sync.ShopMembership("synthetic-admin", com.nadim.bikepart.sync.ShopRole.Admin, emptySet())
        shop.deleteCategory(category, admin)
        shop.applyConfirmedCatalog(com.nadim.bikepart.shop.ConfirmedCatalog.fromSnapshot(before, 2), false)
        assertTrue("Legacy copies cannot clear a newer category lifecycle marker", shop.snapshot().categories.single { it.id == category }.deleted)
    } }

    @Test fun categoryDeletionRetainsChildrenAndOnlyExplicitAdminRestorationClearsIt() = runBlocking { withShop { shop, name ->
        val category = shop.createCategory("Synthetic retained category")
        val product = shop.createProduct("Synthetic retained pad", category, "", "3", "80")
        val admin = com.nadim.bikepart.sync.ShopMembership("synthetic-admin", com.nadim.bikepart.sync.ShopRole.Admin, emptySet())
        val before = shop.snapshot()
        shop.deleteCategory(category, admin)
        assertTrue("Category deletion must retain a durable independent marker", shop.snapshot().categories.single { it.id == category }.deleted)
        assertEquals(before.products, shop.snapshot().products)
        assertTrue(runCatching { shop.createProduct("Synthetic blocked pad", category, "", "1", "10") }.isFailure)
        assertTrue(runCatching { shop.createAttribute(category, "Synthetic blocked field", com.nadim.bikepart.shop.AttributeType.Text) }.isFailure)
        assertTrue(runCatching { shop.renameCategory(category, "Implicit restore") }.isFailure)
        assertTrue(runCatching { shop.createCategory("Synthetic retained category") }.isFailure)
        shop.editProduct(product, "Synthetic retained pad", category, "Edited retained description")
        assertEquals("Edited retained description", shop.snapshot().products.single().description)
        val staff = com.nadim.bikepart.sync.ShopMembership("synthetic-staff", com.nadim.bikepart.sync.ShopRole.Staff,
            com.nadim.bikepart.sync.ShopPermission.entries.toSet())
        assertTrue(runCatching { shop.restoreCategory(category, staff) }.isFailure)
        shop.restoreCategory(category, admin)
        assertFalse(shop.snapshot().categories.single { it.id == category }.deleted)
        assertEquals(listOf("delete", "restore"), intents(name).map { it.getString("kind") })
        assertEquals(3L, shop.snapshot().products.single().quantity)
    } }

    @Test fun explicitlyEnrolledStandaloneCategoryIsPendingWithoutAProductBaseline() = runBlocking { withShop { shop, name ->
        val session = com.nadim.bikepart.sync.LiveSyncSession(shop.snapshot().datasetId, UUID.randomUUID().toString(),
            com.nadim.bikepart.sync.ShopMembership("synthetic-admin", com.nadim.bikepart.sync.ShopRole.Admin, emptySet()))
        assertTrue(shop.enrollLiveProductEdits("shops/synthetic", session) { true })
        shop.writeCatalog(session.member.uid) { createCategory("Synthetic enrolled category") }
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT state,epoch FROM live_sync_outbox", null).use { row ->
                assertTrue("The category's durable intent must exist", row.moveToFirst())
                assertEquals("Explicitly approved standalone category must become uploadable", "pending", row.getString(0))
                assertEquals(session.epoch, row.getString(1))
            }
        }
        assertEquals("create", shop.liveProductOutbox(session).single().kind)
    } }

    @Test fun replacementCustomFieldUsesCurrentCategoryAfterProductMoves() = runBlocking { withShop { shop, name ->
        val originalCategory = shop.snapshot().categories.first().id
        val product = shop.createProduct("Synthetic moved custom product", originalCategory, "", "0", "20")
        val definition = shop.writeCatalog("synthetic-admin") { createCustomAttribute(product, "Synthetic old text", AttributeType.Text) }
        shop.writeCatalog("synthetic-admin") { editProduct(product, "Synthetic moved custom product", originalCategory, "",
            attributes = mapOf(definition to AttributeValue.Text("Synthetic retained old value"))) }
        val destination = shop.writeCatalog("synthetic-admin") { createCategory("Synthetic replacement destination") }
        shop.writeCatalog("synthetic-admin") { editProduct(product, "Synthetic moved custom product", destination, "") }
        val replacement = shop.writeCatalog("synthetic-admin") { replaceAttribute(definition, "Synthetic replacement decimal", AttributeType.Decimal) }
        Shop.open(context, name).use { reopened ->
            val snapshot = reopened.snapshot()
            assertEquals("A replacement establishes a new custom scope in the current product category", destination,
                snapshot.attributes.single { it.id == replacement }.categoryId)
            val retained = snapshot.attributes.single { it.id == definition }
            assertEquals(originalCategory, retained.categoryId)
            assertTrue(retained.retired)
            assertEquals(AttributeValue.Text("Synthetic retained old value"), snapshot.products.single().attributes[definition])
            val changes = intents(name).last().getJSONArray("changes")
            val change = (0 until changes.length()).map { changes.getJSONObject(it) }.single { it.getString("recordKey") == "attributes-$replacement" }
            assertEquals(destination, change.getJSONObject("fields").getJSONObject("owner").getString("categoryId"))
        }
    } }

    @Test fun categoryBeforeAnyProductOrPublicationHasDurableIntentAfterReopen() = runBlocking { withShop { shop, name ->
        val id = shop.writeCatalog("synthetic-admin") { createCategory("Synthetic standalone category") }
        Shop.open(context, name).use { reopened ->
            assertEquals("Synthetic standalone category", reopened.snapshot().categories.single { it.id == id }.name)
            val queued = intents(name)
            assertEquals("Standalone category must commit its own durable intent without a product or checkpoint", 1, queued.size)
            val change = queued.single().getJSONArray("changes").getJSONObject(0)
            assertEquals("categories-$id", change.getString("recordKey"))
            assertEquals("Synthetic standalone category", change.getJSONObject("fields").getString("name"))
            assertTrue(change.getJSONObject("fields").get("position") is String)
        }
    } }
}
