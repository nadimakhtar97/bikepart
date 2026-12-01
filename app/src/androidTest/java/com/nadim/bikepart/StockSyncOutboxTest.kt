package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.CorrectionKind
import com.nadim.bikepart.shop.Shop
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.util.UUID

class StockSyncOutboxTest {
    @Test fun remoteStockReceiptKeepsLocalOfflineSalesAppliedToRoom() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "stock-overlay-${UUID.randomUUID()}.db"
        Shop.open(context, name).use { shop ->
            val category = shop.snapshot().categories.first().id
            val product = shop.createProduct("Offline allocation overlay", category, "", "5", "80")
            val datasetId = shop.snapshot().datasetId
            shop.installOfflineAllocation("phone-b", mapOf(product to 2L))
            val cart = shop.createCart()
            shop.saveCart(cart, 0, "", mapOf(product to "1"))
            shop.checkoutOffline(cart, 1, "80", "phone-b", "owner")

            assertEquals(true, shop.applyConfirmedStock(datasetId, product, 5, 0, "initial-head",
                "phone-b", 2))
            assertEquals(4L, shop.snapshot().products.single { it.id == product }.quantity)
            assertEquals(1L, shop.snapshot().offlineStockAllocations.getValue(product).remaining)
        }
        context.deleteDatabase(name)
        Unit
    }

    @Test fun stockOperationsAndMultiProductSaleStayQueuedAcrossRoomReopen() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "stock-sync-${UUID.randomUUID()}.db"
        var shop = Shop.open(context, name)
        try {
            val category = shop.snapshot().categories.first().id
            val first = shop.createProduct("Stock sync first", category, "", "4", "80")
            val second = shop.createProduct("Stock sync second", category, "", "3", "60")
            shop.receiveStock("arrival-1", first, "2", "9", actorUid = "admin")
            shop.correctStock("correction-1", second, CorrectionKind.Loss, "1", "Damaged", "admin")
            val cart = shop.createCart()
            shop.saveCart(cart, 0, "Sync customer", mapOf(first to "1", second to "1"))
            val sale = shop.checkoutNew(cart, 1, "200", "admin")

            val pending = shop.stockSyncOutbox()
            assertEquals(listOf("arrival", "correction", "sale"), pending.map { it.kind })
            assertEquals(setOf(first, second), JSONObject(pending.last().payload).getJSONArray("lines")
                .let { lines -> (0 until lines.length()).map { lines.getJSONObject(it).getString("productId") }.toSet() })
            assertFalse(pending.any { it.payload.contains("unitCostRupees") })
            assertEquals(sale.id, pending.last().operationId)

            shop.close()
            shop = Shop.open(context, name)
            assertEquals(pending, shop.stockSyncOutbox())
            assertEquals(5L, shop.snapshot().products.single { it.id == first }.quantity)
            assertEquals(1L, shop.snapshot().products.single { it.id == second }.quantity)
        } finally {
            shop.close()
            context.deleteDatabase(name)
        }
    }
}
