package com.nadim.bikepart

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.*
import com.nadim.bikepart.sync.*
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LiveProductLifecycleApplyTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private suspend fun withShop(action: suspend (Shop, String, LiveSyncSession) -> Unit) {
        val name = "live-lifecycle-${UUID.randomUUID()}.db"
        try { Shop.open(context, name).use { shop ->
            action(shop, name, LiveSyncSession(shop.snapshot().datasetId, UUID.randomUUID().toString(),
                ShopMembership("synthetic-admin", ShopRole.Admin, emptySet())))
        } } finally { context.deleteDatabase(name) }
    }
    private fun stamp(time: Long) = JSONObject().put("editedAtMillis", time.toString()).put("counter", "0")
        .put("actorId", "console").put("operationId", UUID.randomUUID().toString())
    private fun record(product: Product, time: Long, deleted: Boolean, lifecycle: Boolean = true): JSONObject {
        val fields = JSONObject().put("sku", product.sku).put("title", product.title).put("description", product.description)
            .put("priceRupees", product.priceRupees.toString()).put("threshold", product.lowStockThreshold?.toString() ?: JSONObject.NULL)
            .put("archived", product.archived).put("categoryAttributes", JSONObject().put("categoryId", product.categoryId).put("attributes", JSONObject()))
        val version = stamp(time)
        return JSONObject().put("recordKey", "products-${product.id}").put("fields", fields)
            .put("stamps", JSONObject().apply { fields.keys().forEach { put(it, version) }; if (lifecycle) put("\$deleted", version) })
            .put("deleted", deleted).put("dependencies", JSONArray(listOf("categories-${product.categoryId}")))
    }
    private fun commit(session: LiveSyncSession, revision: Long, change: JSONObject): String {
        val payload = JSONObject().put("schemaVersion", 2).put("datasetId", session.datasetId).put("epoch", session.epoch)
            .put("revision", revision).put("operationId", UUID.randomUUID().toString()).put("audience", "public")
            .put("complete", true).put("chunks", JSONArray(listOf(JSONObject().put("id", "0").put("changes", JSONArray(listOf(change))))))
            .put("dependencies", change.getJSONArray("dependencies"))
        return payload.put("digest", LocalBackup.hash(canonicalLiveJson(payload).toByteArray(Charsets.UTF_8))).toString()
    }

    @Test fun enrolledDeleteAndRestoreBecomePendingWithoutRestampingAfterReopen() = runBlocking { withShop { shop, name, session ->
        val id = shop.createProduct("Synthetic lifecycle intent", shop.snapshot().categories.first().id, "", "3", "80")
        val product = shop.snapshot().products.single()
        shop.stageLiveCommit(commit(session, 1, record(product, 100, false)), session) { true }
        assertTrue(shop.enrollLiveProductEdits("shops/synthetic", session) { true })
        shop.deleteProduct(id, session.member)
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT state FROM live_sync_outbox WHERE kind='delete'", null).use {
                assertTrue("Deletion must retain durable evidence", it.moveToFirst())
                assertEquals("Enrolled deletion must be uploadable despite the local tombstone", "pending", it.getString(0))
            }
        }
        val deletion = shop.liveProductOutbox(session).single()
        assertEquals("Enrolled deletion must be uploadable despite the local tombstone", "pending", deletion.state)
        assertEquals("delete", deletion.kind)
        assertEquals(session.epoch, deletion.epoch)
        shop.stageLiveCommit(commit(session, 2, record(product, 200, true)), session) { true }
        shop.restoreProduct(id, session.member)
        val restoration = shop.liveProductOutbox(session).single { it.kind == "restore" }
        assertEquals("Admin restoration must be uploadable against a tombstoned accepted identity", "pending", restoration.state)
        val before = shop.liveProductOutbox(session)
        Shop.open(context, name).use { reopened ->
            assertEquals(before, reopened.liveProductOutbox(session))
            assertFalse(reopened.snapshot().products.single().deleted)
        }
    } }

    @Test fun remoteTombstonePreservesBusinessReferencesWithoutEcho() = runBlocking { withShop { shop, name, session ->
        val id = shop.createProduct("Synthetic remote pad", shop.snapshot().categories.first().id, "", "3", "80")
        val sold = shop.createCart()
        shop.saveCart(sold, 0, "Synthetic sale", mapOf(id to "1"))
        val receipt = shop.checkoutNew(sold, 1, "80")
        val cart = shop.createCart()
        shop.saveCart(cart, 0, "Synthetic draft", mapOf(id to "1"))
        val before = shop.snapshot()
        assertTrue(shop.stageLiveCommit(commit(session, 1, record(before.products.single(), 100, true)), session) { true })
        val after = shop.snapshot()
        assertEquals(before.products.single().copy(deleted = true), after.products.single())
        assertEquals(before.carts, after.carts)
        assertEquals(receipt, shop.receipt(sold))
        assertEquals(1L, shop.liveSyncAppliedRevision(session))
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT COUNT(*) FROM live_sync_outbox", null).use { it.moveToFirst(); assertEquals(0, it.getInt(0)) }
        }
    } }

    @Test fun olderLifecycleAndOrdinaryEditsCannotResurrectButNewerExplicitRestoreCan() = runBlocking { withShop { shop, _, session ->
        val id = shop.createProduct("Synthetic retained pad", shop.snapshot().categories.first().id, "", "3", "80")
        val original = shop.snapshot().products.single()
        shop.stageLiveCommit(commit(session, 1, record(original, 200, true)), session) { true }
        shop.stageLiveCommit(commit(session, 2, record(original.copy(description = "New description"), 300, false, lifecycle = false)), session) { true }
        assertTrue(shop.snapshot().products.single().deleted)
        assertEquals("New description", shop.snapshot().products.single().description)
        shop.stageLiveCommit(commit(session, 3, record(original, 100, false)), session) { true }
        assertTrue(shop.snapshot().products.single().deleted)
        shop.stageLiveCommit(commit(session, 4, record(original, 400, false)), session) { true }
        assertFalse(shop.snapshot().products.single().deleted)
        assertEquals(id, shop.snapshot().products.single().id)
        assertEquals(3L, shop.snapshot().products.single().quantity)
    } }

    @Test fun pendingLocalDeleteSurvivesOlderRemoteMetadataButNewerRemoteRestoreWins() = runBlocking { withShop { shop, _, session ->
        val id = shop.createProduct("Synthetic pending pad", shop.snapshot().categories.first().id, "", "3", "80")
        val product = shop.snapshot().products.single()
        shop.deleteProduct(id, session.member)
        shop.stageLiveCommit(commit(session, 1, record(product.copy(description = "Remote descriptive field"), 100, false)), session) { true }
        assertTrue(shop.snapshot().products.single().deleted)
        assertEquals("Remote descriptive field", shop.snapshot().products.single().description)
        shop.stageLiveCommit(commit(session, 2, record(product, System.currentTimeMillis() + 60_000, false)), session) { true }
        assertFalse(shop.snapshot().products.single().deleted)
    } }

    @Test fun unknownIdentityTombstoneIsDurableWithoutInventingStockOrBlockingCursor() = runBlocking { withShop { shop, name, session ->
        val key = "products-${UUID.randomUUID()}"
        val change = JSONObject().put("recordKey", key).put("fields", JSONObject()).put("stamps", JSONObject().put("\$deleted", stamp(100)))
            .put("deleted", true).put("dependencies", JSONArray())
        shop.stageLiveCommit(commit(session, 1, change), session) { true }
        assertTrue(shop.snapshot().products.isEmpty())
        assertEquals(1L, shop.liveSyncAppliedRevision(session))
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT tombstone FROM live_record_versions WHERE recordKey=?", arrayOf(key)).use { assertTrue(it.moveToFirst()); assertEquals(1, it.getInt(0)) }
            db.rawQuery("SELECT COUNT(*) FROM balances", null).use { it.moveToFirst(); assertEquals(0, it.getInt(0)) }
        }
    } }
}
