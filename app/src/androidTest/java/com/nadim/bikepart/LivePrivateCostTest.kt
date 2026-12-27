package com.nadim.bikepart

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.canonicalLiveJson
import com.nadim.bikepart.sync.LiveSyncSession
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LivePrivateCostTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun intents(name: String): List<JSONObject> = SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, 0).use { db ->
        db.rawQuery("SELECT payloadJson FROM live_sync_outbox ORDER BY editedAtMillis,counter,operationId", null).use { rows ->
            buildList { while (rows.moveToNext()) add(JSONObject(rows.getString(0))) }
        }
    }

    @Test fun initialAdminBuyingPriceMustHaveSeparatePrivateIntent() = runBlocking {
        val name = "live-initial-private-cost-${UUID.randomUUID()}.db"
        try {
            val productId = Shop.open(context, name).use { shop ->
                val categoryId = shop.snapshot().categories.first().id
                shop.writeCatalog(ShopMembership("synthetic-admin", ShopRole.Admin, emptySet())) {
                    createProduct("Synthetic initial cost", categoryId, "", "3", "150", buyingPriceRupees = "100")
                }
            }
            // The public opening is one operation; cost must be a separate private edit.
            val queued = intents(name)
            assertEquals(2, queued.size)
            val creation = queued.single { it.getString("kind") == "create-product" }
            assertEquals(1, creation.getJSONArray("changes").length())
            assertFalse(creation.toString().contains("buyingPrice"))
            val cost = queued.single { it.getString("kind") == "edit" }
            assertTrue(creation.getString("operationId") != cost.getString("operationId"))
            val changes = cost.getJSONArray("changes")
            assertEquals(2, changes.length())
            val change = changes.getJSONObject(0)
            assertEquals("private", change.getString("audience"))
            assertEquals("productCosts-$productId", change.getString("recordKey"))
            assertEquals("100", change.getJSONObject("fields").getString("buyingPrice"))
            assertEquals("products-$productId", change.getJSONArray("dependencies").getString(0))
            val opening = changes.getJSONObject(1)
            assertEquals("private", opening.getString("audience"))
            assertEquals("openingCosts-$productId", opening.getString("recordKey"))
            assertEquals("100", opening.getJSONObject("fields").getString("buyingPrice"))
            assertEquals(creation.getString("operationId"), opening.getJSONObject("fields").getString("openingOperationId"))
            Shop.open(context, name).use { shop ->
                assertEquals(100L, shop.snapshot().products.single { it.id == productId }.buyingPriceRupees)
                assertEquals(3L, shop.snapshot().products.single { it.id == productId }.quantity)
                assertEquals(1, shop.openingHistory(productId).size)
                assertEquals(queued.map { it.toString() }, intents(name).map { it.toString() })
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun adminBuyingCostEditPersistsOnlyPrivateIntentWithTheProductChange() = runBlocking {
        val name = "live-private-cost-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, name).use { shop ->
                val categoryId = shop.snapshot().categories.first().id
                val productId = shop.writeCatalog(ShopMembership("synthetic-admin", ShopRole.Admin, emptySet())) {
                    createProduct("Synthetic private cost", categoryId, "", "0", "80")
                }
                shop.writeCatalog(ShopMembership("synthetic-admin", ShopRole.Admin, emptySet())) {
                    editProduct(productId, "Synthetic private cost", categoryId, "", buyingPriceRupees = "73")
                }
                val intents = intents(name)
                assertEquals("the public creation, private initial price and later edit must persist", 3, intents.size)
                val costChanges = intents.flatMap { intent -> intent.getJSONArray("changes").let { changes ->
                    (0 until changes.length()).map { index -> changes.getJSONObject(index) }
                } }.filter { it.optString("recordKey") == "productCosts-$productId" }
                assertEquals(listOf("0", "73"), costChanges.map { it.getJSONObject("fields").getString("buyingPrice") })
                val costChange = costChanges.last()
                assertFalse(intents.any { it.toString().contains("openingCosts-") })
                assertEquals("private", costChange.getString("audience"))
                assertEquals("73", costChange.getJSONObject("fields").getString("buyingPrice"))
                assertEquals(listOf("products-$productId"), (0 until costChange.getJSONArray("dependencies").length())
                    .map { costChange.getJSONArray("dependencies").getString(it) })
                assertFalse(intents.any { it.toString().contains("buyingPriceRupees") })
                assertEquals(73L, shop.snapshot().products.single { it.id == productId }.buyingPriceRupees)
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test fun staffCreationQueuesOnlyPublicOpeningWithoutPrivateCost() = runBlocking {
        val name = "live-staff-create-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, name).use { shop ->
                val categoryId = shop.snapshot().categories.first().id
                shop.writeCatalog(ShopMembership("synthetic-staff", ShopRole.Staff, emptySet())) {
                    createProduct("Synthetic staff opening", categoryId, "", "3", "80")
                }
                val only = intents(name).single()
                assertEquals("create-product", only.getString("kind"))
                assertFalse(only.toString().contains("buyingPrice"))
                assertFalse(only.toString().contains("openingCosts-"))
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun adminAppliesPrivateCostCommitWithoutAnOutgoingEcho() = runBlocking {
        val name = "live-private-apply-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, name).use { shop ->
                val categoryId = shop.snapshot().categories.first().id
                val productId = shop.writeCatalog("synthetic-admin") {
                    createProduct("Synthetic inbound private cost", categoryId, "", "2", "80")
                }
                val datasetId = shop.snapshot().datasetId
                val epoch = UUID.randomUUID().toString()
                val operationId = UUID.randomUUID().toString()
                val recordKey = "productCosts-$productId"
                val stamp = JSONObject().put("editedAtMillis", "100").put("counter", "0")
                    .put("actorId", "synthetic-admin").put("operationId", operationId)
                val changes = org.json.JSONArray().put(JSONObject().put("recordKey", recordKey)
                    .put("fields", JSONObject().put("buyingPrice", "73"))
                    .put("stamps", JSONObject().put("buyingPrice", stamp)).put("deleted", false)
                    .put("dependencies", org.json.JSONArray().put("products-$productId")))
                val unsigned = JSONObject().put("schemaVersion", 2).put("datasetId", datasetId).put("epoch", epoch)
                    .put("revision", 1).put("operationId", operationId).put("audience", "private")
                    .put("complete", true).put("chunks", org.json.JSONArray().put(JSONObject().put("id", "0").put("changes", changes)))
                    .put("dependencies", org.json.JSONArray().put("products-$productId"))
                val digest = LocalBackup.hash(canonicalLiveJson(unsigned).toByteArray(Charsets.UTF_8))
                val payload = canonicalLiveJson(JSONObject(unsigned.toString()).put("digest", digest))
                val beforeIntentCount = intents(name).size
                val session = LiveSyncSession(datasetId, epoch, ShopMembership("synthetic-admin", ShopRole.Admin, emptySet()))
                assertTrue(shop.stageLiveCommit(payload, session) { true })
                assertEquals(73L, shop.snapshot().products.single { it.id == productId }.buyingPriceRupees)
                assertEquals(beforeIntentCount, intents(name).size)
                assertEquals(2L, shop.snapshot().products.single { it.id == productId }.quantity)
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test fun oldHistoryWithoutAcceptedPrivateCostRetainsExistingFallback() = runBlocking {
        val name = "legacy-arrival-cost-fallback-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, name).use { shop ->
                val category = shop.snapshot().categories.first().id
                val id = shop.createProduct("Synthetic legacy cost", category, "", "3", "150", buyingPriceRupees = "100")
                val dataset = shop.snapshot().datasetId
                val arrival = UUID.randomUUID().toString()
                val payload = JSONObject().put("quantity", 2).put("before", 3).put("after", 5)
                    .put("unitCostRupees", 120).put("recordedAt", 1_000).toString()
                repeat(2) {
                    assertTrue(shop.applyConfirmedStockOperation(dataset, arrival, "synthetic-admin",
                        "arrival", id, payload, 3, 5))
                }
                assertEquals(120L, shop.snapshot().products.single { it.id == id }.buyingPriceRupees)
                assertEquals(3L, shop.snapshot().products.single { it.id == id }.quantity)
                assertEquals(100L, shop.openingHistory(id).single().buyingPriceRupees)
                assertEquals(120L, shop.observeArrivalHistory(id).first().rows.single().unitCostRupees)
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun ownerCannotApplyPrivateAudienceCommitToRoom() = runBlocking {
        val name = "live-private-denied-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, name).use { shop ->
                val categoryId = shop.snapshot().categories.first().id
                val productId = shop.writeCatalog("synthetic-owner") {
                    createProduct("Synthetic unauthorized private cost", categoryId, "", "0", "80")
                }
                val datasetId = shop.snapshot().datasetId
                val epoch = UUID.randomUUID().toString()
                val operationId = UUID.randomUUID().toString()
                val stamp = JSONObject().put("editedAtMillis", "100").put("counter", "0")
                    .put("actorId", "synthetic-admin").put("operationId", operationId)
                val change = JSONObject().put("recordKey", "productCosts-$productId")
                    .put("fields", JSONObject().put("buyingPrice", "999"))
                    .put("stamps", JSONObject().put("buyingPrice", stamp)).put("deleted", false)
                    .put("dependencies", org.json.JSONArray().put("products-$productId"))
                val unsigned = JSONObject().put("schemaVersion", 2).put("datasetId", datasetId).put("epoch", epoch)
                    .put("revision", 1).put("operationId", operationId).put("audience", "private").put("complete", true)
                    .put("chunks", org.json.JSONArray().put(JSONObject().put("id", "0").put("changes", org.json.JSONArray().put(change))))
                    .put("dependencies", org.json.JSONArray().put("products-$productId"))
                val payload = canonicalLiveJson(JSONObject(unsigned.toString()).put("digest",
                    LocalBackup.hash(canonicalLiveJson(unsigned).toByteArray(Charsets.UTF_8))))
                val session = LiveSyncSession(datasetId, epoch, ShopMembership("synthetic-owner", ShopRole.Owner, setOf()))
                assertFalse(shop.stageLiveCommit(payload, session) { true })
                assertEquals(0L, shop.snapshot().products.single { it.id == productId }.buyingPriceRupees)
                assertEquals(0L, shop.liveSyncAppliedRevision(session, "private"))
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
