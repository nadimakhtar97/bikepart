package com.nadim.bikepart

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.LocalBackup
import com.nadim.bikepart.shop.Product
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

class LiveSyncApplyTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private suspend fun withShop(test: suspend (Shop, String, LiveSyncSession) -> Unit) {
        val name = "live-apply-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, name).use { shop ->
                shop.createProduct("Synthetic pad", shop.snapshot().categories.first().id, "", "3", "80")
                test(shop, name, LiveSyncSession(shop.snapshot().datasetId, UUID.randomUUID().toString(),
                    ShopMembership("synthetic-admin", ShopRole.Admin, emptySet())))
            }
        } finally { context.deleteDatabase(name) }
    }

    private fun productChange(product: Product, title: String, description: String = product.description, time: Long = 100): JSONObject {
        val operation = UUID.randomUUID().toString()
        val fields = JSONObject().put("sku", product.sku).put("title", title).put("description", description)
            .put("priceRupees", product.priceRupees.toString()).put("threshold", JSONObject.NULL).put("archived", false)
            .put("categoryAttributes", JSONObject().put("categoryId", product.categoryId).put("attributes", JSONObject()))
        val stamps = JSONObject()
        fields.keys().forEach { key -> stamps.put(key, JSONObject().put("editedAtMillis", time.toString())
            .put("counter", "0").put("actorId", "console").put("operationId", operation)) }
        return JSONObject().put("recordKey", "products-${product.id}").put("fields", fields).put("stamps", stamps)
            .put("deleted", false).put("dependencies", JSONArray(listOf("categories-${product.categoryId}")))
    }

    private fun commit(session: LiveSyncSession, revision: Long, vararg changes: JSONObject): String {
        val payload = JSONObject().put("schemaVersion", 2).put("datasetId", session.datasetId).put("epoch", session.epoch)
            .put("revision", revision).put("operationId", UUID.randomUUID().toString()).put("audience", "public")
            .put("complete", true).put("chunks", JSONArray(listOf(JSONObject().put("id", "0").put("changes", JSONArray(changes.toList())))))
            .put("dependencies", JSONArray(changes.flatMap { c -> c.getJSONArray("dependencies").let { a -> (0 until a.length()).map { a.getString(it) } } }.distinct().sorted()))
        val digest = LocalBackup.hash(canonicalLiveJson(payload).toByteArray(Charsets.UTF_8))
        return payload.put("digest", digest).toString()
    }

    @Test fun incompleteCommitIsNotVisible() = runBlocking { withShop { shop, name, session ->
        val product = shop.snapshot().products.single()
        shop.stageLiveCommit(commit(session, 1, productChange(product, "Accepted first", time = 100)), session) { true }
        val before = shop.snapshot()
        val goodSecond = commit(session, 2, productChange(product, "Accepted second", time = 200))
        val variants: List<(JSONObject) -> Unit> = listOf(
            { it.put("complete", false) },
            { it.put("chunks", JSONArray()) },
            { it.getJSONArray("chunks").getJSONObject(0).put("id", "1") },
            { it.getJSONArray("chunks").getJSONObject(0).put("changes", JSONArray()) },
            { it.getJSONArray("chunks").getJSONObject(0).remove("changes") },
            { it.getJSONArray("chunks").put(it.getJSONArray("chunks").getJSONObject(0)) },
            { it.put("dependencies", JSONArray()) },
        )
        for ((index, mutate) in variants.withIndex()) {
            val payload = JSONObject(goodSecond).apply { remove("digest"); mutate(this) }
            // Correctly re-sign malformed fixtures: completeness cannot rely only on the hash.
            payload.put("digest", LocalBackup.hash(canonicalLiveJson(payload).toByteArray(Charsets.UTF_8)))
            try {
                shop.stageLiveCommit(payload.toString(), session) { true }
                fail("Incomplete manifest $index must not be admitted")
            } catch (_: IllegalArgumentException) { } catch (_: org.json.JSONException) { }
            assertEquals("Manifest $index changed visible business rows", before, shop.snapshot())
            SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT appliedRevision FROM live_sync_checkpoints", null).use { it.moveToFirst(); assertEquals(1L, it.getLong(0)) }
                db.rawQuery("SELECT COUNT(*) FROM live_sync_inbox", null).use { it.moveToFirst(); assertEquals(1L, it.getLong(0)) }
            }
        }
        Shop.open(context, name).use { reopened ->
            assertEquals(before, reopened.snapshot())
            val third = commit(session, 3, productChange(product, "Accepted third", time = 300))
            assertFalse(reopened.stageLiveCommit(third, session) { true })
            assertEquals(before, reopened.snapshot())
            assertTrue(reopened.stageLiveCommit(goodSecond, session) { true })
            assertEquals("Accepted third", reopened.snapshot().products.single().title)
            SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT appliedRevision FROM live_sync_checkpoints", null).use { it.moveToFirst(); assertEquals(3L, it.getLong(0)) }
                db.rawQuery("SELECT COUNT(*) FROM live_sync_inbox", null).use { it.moveToFirst(); assertEquals(3L, it.getLong(0)) }
            }
        }
    } }

    @Test fun publicCommitUpdatesExistingRoomProduct() = runBlocking { withShop { shop, _, session ->
        val before = shop.snapshot()
        val incoming = commit(session, 1, productChange(before.products.single(), "Console title", "Remote description"))
        shop.stageLiveCommit(incoming, session) { true }
        val after = shop.snapshot()
        assertEquals("Console title", after.products.single().title)
        assertEquals("Remote description", after.products.single().description)
        assertEquals(3L, after.products.single().quantity)
        assertEquals(before.revision + 1, after.revision)
    } }

    @Test fun duplicateAndOutOfOrderCommitDoNotRollBackRoom() = runBlocking { withShop { shop, _, session ->
        val before = shop.snapshot()
        val product = before.products.single()
        val first = commit(session, 1, productChange(product, "First", time = 100))
        val second = commit(session, 2, productChange(product, "Second", time = 200))
        assertFalse(shop.stageLiveCommit(second, session) { true })
        assertEquals(before, shop.snapshot())
        shop.stageLiveCommit(first, session) { true }
        assertEquals("Second", shop.snapshot().products.single().title)
        val applied = shop.snapshot()
        assertFalse(shop.stageLiveCommit(second, session) { true })
        assertFalse(shop.stageLiveCommit(first, session) { true })
        assertEquals(applied, shop.snapshot())
    } }

    @Test fun newerPendingTitleSurvivesOlderRemoteDescriptionBatch() = runBlocking { withShop { shop, _, session ->
        val product = shop.snapshot().products.single()
        shop.writeCatalog(session.member.uid) {
            editProduct(product.id, "New offline title", product.categoryId, product.description)
        }
        shop.stageLiveCommit(commit(session, 1, productChange(product, "Old remote title", "Remote description")), session) { true }
        val visible = shop.snapshot().products.single()
        assertEquals("New offline title", visible.title)
        assertEquals("Remote description", visible.description)
    } }

    @Test fun acceptedNewerFieldCannotBeRolledBackByALaterRevision() = runBlocking { withShop { shop, _, session ->
        val product = shop.snapshot().products.single()
        shop.stageLiveCommit(commit(session, 1, productChange(product, "New accepted title", time = 200)), session) { true }
        val incoming = productChange(product, "Stale title", "New description", time = 300)
        incoming.getJSONObject("stamps").getJSONObject("title").put("editedAtMillis", "100")
        shop.stageLiveCommit(commit(session, 2, incoming), session) { true }
        val visible = shop.snapshot().products.single()
        assertEquals("New accepted title", visible.title)
        assertEquals("New description", visible.description)
    } }

    @Test fun parentAndProductBecomeVisibleTogether() = runBlocking { withShop { shop, _, session ->
        val before = shop.snapshot()
        val categoryId = UUID.randomUUID().toString()
        val categoryFields = JSONObject().put("name", "Synthetic replacement category").put("position", "9")
        val product = productChange(before.products.single(), "Moved product")
        val stamp = product.getJSONObject("stamps").getJSONObject("title")
        val category = JSONObject().put("recordKey", "categories-$categoryId").put("fields", categoryFields)
            .put("stamps", JSONObject().put("name", stamp).put("position", stamp)).put("deleted", false).put("dependencies", JSONArray())
        product.getJSONObject("fields").getJSONObject("categoryAttributes").put("categoryId", categoryId)
        product.put("dependencies", JSONArray(listOf("categories-$categoryId")))
        shop.stageLiveCommit(commit(session, 1, product, category), session) { true }
        val after = shop.snapshot()
        assertEquals(categoryId, after.products.single().categoryId)
        assertEquals("Synthetic replacement category", after.categories.single { it.id == categoryId }.name)
        assertEquals(before.revision + 1, after.revision)
    } }

    @Test fun missingParentRemainsDurableInboxWorkWithoutAPartialCategory() = runBlocking { withShop { shop, name, session ->
        val before = shop.snapshot()
        val missing = UUID.randomUUID().toString()
        val product = productChange(before.products.single(), "Waiting for parent")
        product.getJSONObject("fields").getJSONObject("categoryAttributes").put("categoryId", missing)
        product.put("dependencies", JSONArray(listOf("categories-$missing")))
        assertFalse(shop.stageLiveCommit(commit(session, 1, product), session) { true })
        assertEquals(before, shop.snapshot())
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT COUNT(*) FROM live_sync_inbox", null).use { it.moveToFirst(); assertEquals(1L, it.getLong(0)) }
            db.rawQuery("SELECT COUNT(*) FROM live_sync_checkpoints", null).use { it.moveToFirst(); assertEquals(0L, it.getLong(0)) }
        }
    } }

    @Test fun remotePriceRepricesUnfinishedCartWithoutRewritingReceiptOrEchoing() = runBlocking { withShop { shop, name, session ->
        val productId = shop.snapshot().products.single().id
        val sold = shop.createCart()
        shop.saveCart(sold, 0, "Synthetic sale", mapOf(productId to "1"))
        val receipt = shop.checkout(sold, 1, "80")
        val unfinished = shop.createCart()
        shop.saveCart(unfinished, 0, "Synthetic draft", mapOf(productId to "1"))
        val before = shop.snapshot()
        val legacyQueue = shop.pendingCatalogSync()
        val incoming = productChange(before.products.single(), "Synthetic pad")
        incoming.getJSONObject("fields").put("priceRupees", "90")
        shop.stageLiveCommit(commit(session, 1, incoming), session) { true }
        val after = shop.snapshot()
        assertEquals(90L, after.carts.single().lines.single().quotedPriceRupees)
        assertEquals(before.carts.single().editVersion + 1, after.carts.single().editVersion)
        assertEquals(receipt, shop.receipt(sold))
        assertEquals(legacyQueue, shop.pendingCatalogSync())
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT COUNT(*) FROM live_sync_outbox", null).use { it.moveToFirst(); assertEquals(0L, it.getLong(0)) }
        }
    } }

    @Test fun canonicalIntentDigestMatchesNodeForUnicodeAndSlashes() {
        // Expected hashes produced by the real Node 22 canonical encoder, not by Kotlin.
        val fixtures = listOf(
            "Synthetic </part>" to "2ba422bf7161231d8eb4277765a4470dbee9af54317d3271c63d5b58b8cb95bc",
            "A\u2028B\u2029C" to "382f8a54de4bbebf873dfc7c949f9bc722494b557e8d8a1f1d83a06ddb5ce70c",
            "Élodie 😀 தமிழ்" to "4016b0825c60dc109f4cca2939ce56fbc88336ae7cd21a32722e29004df65227",
            charArrayOf(0.toChar(), '\b', '\t', '\n', '\u000C', '\r', 31.toChar(), '"', '\\').concatToString() to
                "ac4393ad71ca6e208170cfa06e2eef5242594e37c320fd19f9ccc541ab1b46ab",
            "\uD800" to "2877983c3c59ebbdca74f1c8af79b56efaf173a7d5281b8765783e25d6e42dd8",
            "\uDC00" to "84fec43a95fede0aed47ccc89d4fc8991ba523894eb8306592a74cb1b431d5ba",
        )
        fixtures.forEach { (text, digest) ->
            assertEquals(digest, LocalBackup.hash(canonicalLiveJson(JSONObject().put("title", text)).toByteArray(Charsets.UTF_8)))
        }
    }

    @Test fun remoteApplyIsCancelledAtomicallyWhenSessionChangesDuringCommit() = runBlocking { withShop { shop, name, session ->
        val before = shop.snapshot()
        val incoming = commit(session, 1, productChange(before.products.single(), "Wrong session"))
        var checks = 0
        try {
            shop.stageLiveCommit(incoming, session) { ++checks <= 2 }
            fail("Expected cancellation when the verified session changed")
        } catch (_: kotlinx.coroutines.CancellationException) {
            assertEquals(before, shop.snapshot())
            SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT COUNT(*) FROM live_sync_inbox", null).use { it.moveToFirst(); assertEquals(0L, it.getLong(0)) }
                db.rawQuery("SELECT COUNT(*) FROM live_record_versions", null).use { it.moveToFirst(); assertEquals(0L, it.getLong(0)) }
            }
        }
    } }
}
