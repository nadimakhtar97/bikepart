package com.nadim.bikepart

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class LiveFindingLocalWriteTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private suspend fun withShop(action: suspend (Shop, String) -> Unit) {
        val name = "finding-local-${UUID.randomUUID()}.db"
        try { Shop.open(context, name).use { action(it, name) } } finally { context.deleteDatabase(name) }
    }
    private fun intents(name: String): List<JSONObject> = SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null,
        SQLiteDatabase.OPEN_READONLY).use { db -> db.rawQuery("SELECT payloadJson FROM live_sync_outbox ORDER BY editedAtMillis,counter", null).use { rows ->
            buildList { while (rows.moveToNext()) add(JSONObject(rows.getString(0))) }
        } }

    @Test fun lookupAndFindingMutationsRollbackWithTheirDurableIntent() = runBlocking { withShop { shop, name ->
        val make = shop.createMake("Synthetic rollback make")
        val model = shop.createModel(make, "Synthetic rollback model")
        val location = shop.createLocation("Synthetic rollback shelf")
        val category = shop.snapshot().categories.first().id
        val product = shop.createProduct("Synthetic rollback pad", category, "", "3", "80", modelIds = setOf(model), locationIds = setOf(location))
        val before = shop.snapshot()
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, 0).use { db ->
            db.execSQL("CREATE TRIGGER finding_queue_failure BEFORE INSERT ON live_sync_outbox BEGIN SELECT RAISE(ABORT, 'synthetic queue failure'); END")
        }
        val actions: List<suspend Shop.() -> Unit> = listOf(
            { createMake("Synthetic failed make") }, { createModel(make, "Synthetic failed model") }, { createLocation("Synthetic failed shelf") },
            { retireMake(make) }, { retireModel(model) }, { retireLocation(location) },
            { editProduct(product, "Synthetic rollback pad", category, "", modelIds = emptySet(), locationIds = emptySet()) })
        for (action in actions) {
            assertTrue("Durable-intent failure must fail the whole mutation", runCatching { shop.writeCatalog("synthetic-admin", action) }.isFailure)
            assertEquals(before, shop.snapshot())
            assertTrue(intents(name).isEmpty())
        }
    } }

    @Test fun productFindingSetsCaptureExactReplacementAndExplicitClears() = runBlocking { withShop { shop, name ->
        val make = shop.createMake("Synthetic make")
        val model = shop.createModel(make, "Synthetic model")
        val location = shop.createLocation("Synthetic shelf")
        val category = shop.snapshot().categories.first().id
        val product = shop.createProduct("Synthetic pad", category, "", "2", "80")
        shop.writeCatalog("synthetic-admin") { editProduct(product, "Synthetic pad", category, "", modelIds = setOf(model), locationIds = setOf(location)) }
        assertEquals(setOf(model), shop.snapshot().products.single().modelIds)
        val captured = intents(name)
        assertEquals("A finding-only edit must have one durable intent", 1, captured.size)
        val fields = captured.single().getJSONArray("changes").getJSONObject(0).getJSONObject("fields")
        assertEquals(model, fields.getJSONArray("fitments").getString(0))
        assertEquals(location, fields.getJSONArray("locations").getString(0))
        shop.writeCatalog("synthetic-admin") { editProduct(product, "Synthetic pad", category, "", modelIds = emptySet(), locationIds = emptySet()) }
        val cleared = intents(name).last().getJSONArray("changes").getJSONObject(0).getJSONObject("fields")
        assertEquals(0, cleared.getJSONArray("fitments").length())
        assertEquals(0, cleared.getJSONArray("locations").length())
    } }

    @Test fun enrolledLookupCreationIsPendingWithoutAProductBaseline() = runBlocking { withShop { shop, name ->
        val session = com.nadim.bikepart.sync.LiveSyncSession(shop.snapshot().datasetId, UUID.randomUUID().toString(),
            com.nadim.bikepart.sync.ShopMembership("synthetic-admin", com.nadim.bikepart.sync.ShopRole.Admin, emptySet()))
        assertTrue(shop.enrollLiveProductEdits("shops/synthetic", session) { true })
        shop.writeCatalog(session.member.uid) { createMake("Synthetic bound make") }
        assertEquals(1, intents(name).size)
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT state FROM live_sync_outbox", null).use { rows ->
                assertTrue(rows.moveToFirst())
                assertEquals("An approved lookup must become uploadable", "pending", rows.getString(0))
            }
        }
    } }

    @Test fun lookupCreationAndRetirementBeforePublicationCaptureDurableIdentities() = runBlocking { withShop { shop, name ->
        val make = shop.writeCatalog("synthetic-admin") { createMake("Synthetic motorcycle") }
        val model = shop.writeCatalog("synthetic-admin") { createModel(make, "Synthetic model") }
        val location = shop.writeCatalog("synthetic-admin") { createLocation("Synthetic bin") }
        Shop.open(context, name).use { reopened ->
            assertEquals(make, reopened.snapshot().makes.single().id)
            assertEquals(model, reopened.snapshot().models.single().id)
            assertEquals(location, reopened.snapshot().locations.single().id)
        }
        assertEquals("Each lookup row must have its durable intent before publication", 3, intents(name).size)
        val keys = intents(name).map { it.getJSONArray("changes").getJSONObject(0).getString("recordKey") }
        assertEquals(listOf("makes-$make", "models-$model", "locations-$location"), keys)
        shop.writeCatalog("synthetic-admin") { retireMake(make) }
        shop.writeCatalog("synthetic-admin") { retireModel(model) }
        shop.writeCatalog("synthetic-admin") { retireLocation(location) }
        assertEquals(6, intents(name).size)
        intents(name).takeLast(3).forEach {
            assertTrue(it.getJSONArray("changes").getJSONObject(0).getJSONObject("fields").getBoolean("retired"))
        }
    } }
}
