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
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Local application contract; exported-trigger round trips are tested separately. */
class LiveProductCreationApplyTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Test fun acceptedProductCategoryAndOpeningBecomeVisibleAtomicallyAndDuplicateDoesNotAddStock() = runBlocking {
        val name = "live-created-apply-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, name).use { shop ->
                val session = LiveSyncSession(shop.snapshot().datasetId, UUID.randomUUID().toString(), ShopMembership("synthetic-admin", ShopRole.Admin, emptySet()))
                val product = UUID.randomUUID().toString()
                val category = UUID.randomUUID().toString()
                val payload = creation(session, product, category)
                assertTrue("A validated opening commit must create the product and stock together", shop.stageLiveCommit(payload, session) { true })
                assertEquals(3L, shop.snapshot().products.single().quantity)
                assertEquals(product, shop.snapshot().products.single().id)
                assertEquals("BP-${product.uppercase(java.util.Locale.ROOT)}", shop.snapshot().products.single().sku)
                assertEquals(category, shop.snapshot().products.single().categoryId)
                assertEquals("Synthetic new category", shop.snapshot().categories.single { it.id == category }.name)
                assertEquals(3L, shop.openingHistory(product).single().quantity)
                assertEquals(100L, shop.openingHistory(product).single().recordedAt)
                val after = shop.snapshot()
                assertFalse(shop.stageLiveCommit(payload, session) { true })
                assertEquals(after, shop.snapshot())
                assertEquals(1, shop.openingHistory(product).size)
                assertEquals(1L, shop.liveSyncAppliedRevision(session))
                SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                    db.rawQuery("PRAGMA foreign_key_check", null).use { assertFalse(it.moveToFirst()) }
                    db.rawQuery("SELECT COUNT(*) FROM live_sync_outbox", null).use { it.moveToFirst(); assertEquals(0L, it.getLong(0)) }
                }
            }
        } finally { context.deleteDatabase(name) }
    }

    // Supplemental application-boundary verification of the shared initializer path.
    @Test fun zeroAndSignedLongMaximumOpeningsRemainExactWithoutInventingZeroHistory() = runBlocking {
        for (quantity in listOf(0L, Long.MAX_VALUE)) {
            val name = "live-created-bound-${UUID.randomUUID()}.db"
            try { Shop.open(context, name).use { shop ->
                val session = LiveSyncSession(shop.snapshot().datasetId, UUID.randomUUID().toString(), ShopMembership("synthetic-admin", ShopRole.Admin, emptySet()))
                val id = UUID.randomUUID().toString()
                val beforeRevision = shop.snapshot().revision
                assertTrue(shop.stageLiveCommit(creation(session, id, UUID.randomUUID().toString(), quantity), session) { true })
                assertEquals(quantity, shop.snapshot().products.single().quantity)
                assertEquals(Math.addExact(beforeRevision, 1L), shop.snapshot().revision)
                if (quantity == 0L) assertTrue(shop.openingHistory(id).isEmpty())
                else assertEquals(quantity, shop.openingHistory(id).single().quantity)
            } } finally { context.deleteDatabase(name) }
        }
    }

    @Test fun initializationUsesPendingStockProjectionInsteadOfReplacingLaterLocalArrival() = runBlocking {
        val name = "live-created-pending-${UUID.randomUUID()}.db"
        try { Shop.open(context, name).use { shop ->
            val category = shop.createCategory("Synthetic new category")
            val id = shop.createProduct("Synthetic new pad", category, "", "3", "80")
            val recorded = shop.openingHistory(id).single().recordedAt
            shop.receiveStock(UUID.randomUUID().toString(), id, "2", "20", actorUid = "synthetic-admin")
            val outbox = shop.stockSyncOutbox()
            val session = LiveSyncSession(shop.snapshot().datasetId, UUID.randomUUID().toString(), ShopMembership("synthetic-admin", ShopRole.Admin, emptySet()))
            shop.stageLiveCommit(creation(session, id, category, recordedAt = recorded), session) { true }
            assertEquals(5L, shop.snapshot().products.single().quantity)
            assertEquals(outbox, shop.stockSyncOutbox())
            assertEquals(3L, shop.openingHistory(id).single().quantity)
            assertEquals(1L, shop.liveSyncAppliedRevision(session))
        } } finally { context.deleteDatabase(name) }
    }

    @Test fun untrackedLocalMovementDefersOpeningRatherThanDiscardingUnconfirmedBusiness() = runBlocking {
        val name = "live-created-reconcile-${UUID.randomUUID()}.db"
        try { Shop.open(context, name).use { shop ->
            val category = shop.createCategory("Synthetic new category")
            val id = shop.createProduct("Synthetic new pad", category, "", "3", "80")
            val recorded = shop.openingHistory(id).single().recordedAt
            shop.receiveStock(UUID.randomUUID().toString(), id, "2", "20")
            val before = shop.snapshot()
            val session = LiveSyncSession(before.datasetId, UUID.randomUUID().toString(), ShopMembership("synthetic-admin", ShopRole.Admin, emptySet()))
            assertFalse(shop.stageLiveCommit(creation(session, id, category, recordedAt = recorded), session) { true })
            assertEquals(before, shop.snapshot())
            assertEquals(0L, shop.liveSyncAppliedRevision(session))
            assertEquals(3L, shop.openingHistory(id).single().quantity)
        } } finally { context.deleteDatabase(name) }
    }

    private fun creation(session: LiveSyncSession, product: String, category: String, quantity: Long = 3L, recordedAt: Long = 100L): String {
        val operation = UUID.randomUUID().toString()
        val stamp = JSONObject().put("editedAtMillis", "100").put("counter", "0").put("actorId", "synthetic-admin").put("operationId", operation)
        fun record(key: String, fields: JSONObject, dependencies: List<String>) = JSONObject().put("recordKey", key).put("fields", fields)
            .put("stamps", JSONObject().apply { fields.keys().forEach { put(it, stamp) } }).put("deleted", false).put("dependencies", JSONArray(dependencies))
        val records = listOf(
            record("categories-$category", JSONObject().put("name", "Synthetic new category").put("position", "9"), emptyList()),
            record("products-$product", JSONObject().put("sku", "BP-${product.uppercase(java.util.Locale.ROOT)}").put("title", "Synthetic new pad")
                .put("description", "").put("priceRupees", "80").put("threshold", JSONObject.NULL).put("archived", false)
                .put("categoryAttributes", JSONObject().put("categoryId", category).put("attributes", JSONObject())), listOf("categories-$category")),
        )
        val body = JSONObject().put("schemaVersion", 2).put("datasetId", session.datasetId).put("epoch", session.epoch).put("revision", 1)
            .put("operationId", operation).put("audience", "public").put("complete", true)
            .put("chunks", JSONArray(listOf(JSONObject().put("id", "0").put("changes", JSONArray(records)))))
            .put("dependencies", JSONArray(listOf("categories-$category")))
            .put("stockInitializations", JSONArray(listOf(JSONObject().put("productId", product).put("operationId", operation)
                .put("quantity", quantity.toString()).put("recordedAtMillis", recordedAt.toString()))))
        body.put("digest", LocalBackup.hash(canonicalLiveJson(body).toByteArray(Charsets.UTF_8)))
        return canonicalLiveJson(body)
    }
}
