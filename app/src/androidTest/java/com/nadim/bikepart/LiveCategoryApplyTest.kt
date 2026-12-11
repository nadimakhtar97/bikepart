package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.*
import com.nadim.bikepart.sync.*
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LiveCategoryApplyTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private suspend fun withShop(action: suspend (Shop, LiveSyncSession) -> Unit) {
        val name = "live-category-apply-${UUID.randomUUID()}.db"
        try { Shop.open(context, name).use { shop -> action(shop, LiveSyncSession(shop.snapshot().datasetId,
            UUID.randomUUID().toString(), ShopMembership("synthetic-admin", ShopRole.Admin, emptySet()))) } }
        finally { context.deleteDatabase(name) }
    }
    private fun commit(session: LiveSyncSession, category: Category, revision: Long, deleted: Boolean): String {
        val operation = UUID.randomUUID().toString()
        val stamp = JSONObject().put("editedAtMillis", revision.toString()).put("counter", "0")
            .put("actorId", "console").put("operationId", operation)
        val record = JSONObject().put("recordKey", "categories-${category.id}")
            .put("fields", JSONObject().put("name", category.name).put("position", "0"))
            .put("stamps", JSONObject().put("name", stamp).put("position", stamp).put("\$deleted", stamp))
            .put("deleted", deleted).put("dependencies", JSONArray())
        val body = JSONObject().put("schemaVersion", 2).put("datasetId", session.datasetId).put("epoch", session.epoch)
            .put("revision", revision).put("operationId", operation).put("audience", "public").put("complete", true)
            .put("chunks", JSONArray(listOf(JSONObject().put("id", "0").put("changes", JSONArray(listOf(record))))))
            .put("dependencies", JSONArray())
        return body.put("digest", LocalBackup.hash(canonicalLiveJson(body).toByteArray(Charsets.UTF_8))).toString()
    }

    @Test fun acceptedCategoryTombstoneRetainsProductsStockCartReceiptAndFieldHistory() = runBlocking { withShop { shop, session ->
        val category = shop.snapshot().categories.first()
        val product = shop.createProduct("Synthetic retained pad", category.id, "", "3", "80")
        val sold = shop.createCart()
        shop.saveCart(sold, 0, "Synthetic receipt", mapOf(product to "1"))
        val receipt = shop.checkoutNew(sold, 1, "80")
        val cart = shop.createCart()
        shop.saveCart(cart, 0, "Synthetic retained cart", mapOf(product to "1"))
        val before = shop.snapshot()
        shop.stageLiveCommit(commit(session, category, 1, true), session) { true }
        val after = shop.snapshot()
        assertTrue("Accepted category deletion needs an independent retained availability flag", after.categories.single { it.id == category.id }.deleted)
        assertEquals(before.products, after.products)
        assertEquals(before.carts, after.carts)
        assertEquals(before.attributes, after.attributes)
        assertEquals(before.options, after.options)
        assertEquals(receipt, shop.receipt(sold))
        assertEquals(1L, shop.liveSyncAppliedRevision(session))
        shop.stageLiveCommit(commit(session, category, 2, false), session) { true }
        assertFalse(shop.snapshot().categories.single { it.id == category.id }.deleted)
        assertEquals(before.products, shop.snapshot().products)
    } }
}
