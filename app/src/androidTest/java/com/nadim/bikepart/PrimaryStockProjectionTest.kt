package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.PrimaryCheckoutScope
import com.nadim.bikepart.sync.PrimaryProjectionPage
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Synthetic local-only ledger fixtures deliberately seed state before binding authority.
// Keep fixture mode explicit; real shared activation is verified in PrimaryCheckoutCallableEmulatorTest.
class PrimaryStockProjectionTest {
    private fun page(scope: PrimaryCheckoutScope, after: Long, last: Long, op: String, product: String,
        headSequence: Long, stock: Long, headOp: String = op): PrimaryProjectionPage {
        val body = JSONObject().put("authorityEpoch", 1L).put("afterSequence", after)
            .put("nextSequence", after + 1).put("lastConfirmedSequence", last)
            .put("entries", JSONArray().put(JSONObject().put("sequence", after + 1).put("operationId", op)
                .put("productIds", JSONArray().put(product))))
            .put("stockHeads", JSONArray().put(JSONObject().put("schemaVersion", 1).put("datasetId", scope.datasetId)
                .put("liveEpoch", scope.liveEpoch).put("authorityEpoch", 1L).put("productId", product)
                .put("operationId", headOp).put("revision", headSequence).put("onHand", stock.toString())))
        return PrimaryProjectionPage.read(body, scope, 1L, after, 20)
    }

    @Test fun delayedPagesNeverRegressHeadAndCursorRollsBackWithMissingMetadataOrSession() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "primary-projection-" + UUID.randomUUID() + ".db"
        try {
            Shop.open(context, name, primarySharedRuntime = false).use { shop ->
                val category = shop.snapshot().categories.first().id
                val product = shop.createProduct("Synthetic part", category, "", "10", "25")
                val scope = PrimaryCheckoutScope("demo-bikepart-permissions", "synthetic-shop", shop.datasetId(),
                    UUID.randomUUID().toString(), 0L)
                val first = UUID.randomUUID().toString()
                val second = UUID.randomUUID().toString()
                val third = UUID.randomUUID().toString()
                val latest = page(scope, 0L, 3L, first, product, 3L, 7L, third)
                assertEquals(1L, shop.applyPrimaryProjectionPage(latest) { true })
                assertEquals(7L, shop.snapshot().products.single().quantity)
                val delayed = page(scope, 1L, 2L, second, product, 2L, 8L)
                assertEquals(2L, shop.applyPrimaryProjectionPage(delayed) { true })
                assertEquals(7L, shop.snapshot().products.single().quantity)
                assertEquals(3L, shop.applyPrimaryProjectionPage(page(scope, 2L, 3L, third, product, 3L, 7L)) { true })
                assertEquals(3L, shop.applyPrimaryProjectionPage(latest) { true })
                assertEquals(3L, shop.primaryProjectionSequence(scope, 1L))
                val unknown = UUID.randomUUID().toString()
                val fourth = UUID.randomUUID().toString()
                assertTrue(runCatching { shop.applyPrimaryProjectionPage(page(scope, 3L, 4L, fourth, unknown, 4L, 1L)) { true } }.isFailure)
                assertEquals(3L, shop.primaryProjectionSequence(scope, 1L))
                assertTrue(runCatching { shop.applyPrimaryProjectionPage(page(scope, 4L, 5L, fourth, product, 5L, 4L)) { true } }.isFailure)
                var checks = 0
                assertTrue(runCatching { shop.applyPrimaryProjectionPage(page(scope, 3L, 4L, fourth, product, 4L, 4L)) { ++checks == 1 } }.isFailure)
                assertEquals(3L, shop.primaryProjectionSequence(scope, 1L))
                assertEquals(7L, shop.snapshot().products.single().quantity)
                assertTrue(runCatching { shop.primaryProjectionSequence(scope.copy(checkoutFence = 1L), 1L) }.isFailure)
                // Deleted is a catalog state, not destruction of physical stock.
                val db = Shop.openDatabase(context, name)
                try { val dao = db.dao(); dao.updateProduct(requireNotNull(dao.product(product)).copy(deleted = true)) }
                finally { db.close() }
                assertEquals(4L, shop.applyPrimaryProjectionPage(page(scope, 3L, 4L, fourth, product, 4L, 4L)) { true })
                Shop.open(context, name, primarySharedRuntime = false).use { reopened ->
                    assertEquals(4L, reopened.primaryProjectionSequence(scope, 1L))
                    assertEquals(4L, reopened.applyPrimaryProjectionPage(latest) { true })
                    val read = Shop.openDatabase(context, name)
                    try { assertEquals(4L, read.dao().checkoutBalances(listOf(product)).single().quantity) }
                    finally { read.close() }
                    assertTrue(reopened.salesForTest().isEmpty())
                }
            }
        } finally { context.deleteDatabase(name) }
    }
}
