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

    @Test fun adminBuyingCostEditPersistsOnlyPrivateIntentWithTheProductChange() = runBlocking {
        val name = "live-private-cost-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, name).use { shop ->
                val categoryId = shop.snapshot().categories.first().id
                val productId = shop.writeCatalog("synthetic-admin") {
                    createProduct("Synthetic private cost", categoryId, "", "0", "80")
                }
                shop.writeCatalog("synthetic-admin") {
                    editProduct(productId, "Synthetic private cost", categoryId, "", buyingPriceRupees = "73")
                }
                val intents = intents(name)
                assertEquals("the product creation and cost edit should each have a durable intent", 2, intents.size)
                val costChanges = intents.flatMap { intent -> intent.getJSONArray("changes").let { changes ->
                    (0 until changes.length()).map { index -> changes.getJSONObject(index) }
                } }.filter { it.optString("recordKey") == "productCosts-$productId" }
                assertEquals("buying-cost edit must be durably represented", 1, costChanges.size)
                val costChange = costChanges.single()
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
