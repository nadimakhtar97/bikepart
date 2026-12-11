package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.ConfirmedCatalog
import com.nadim.bikepart.shop.CorrectionKind
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.OfflineCheckoutDevice
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.util.UUID

class StockSyncOutboxTest {
    private val checkoutDevice = OfflineCheckoutDevice("a".repeat(64))
    private val phoneBDevice = OfflineCheckoutDevice("b".repeat(64))
    @Test fun schemaSixUpgradePreservesStockAndOfflineAllocation() = runBlocking {
        verifyStockUpgrade(6)
    }

    @Test fun schemaSeventeenUpgradePreservesStockAndOpenCarts() = runBlocking {
        verifyStockUpgrade(17)
    }

    private suspend fun verifyStockUpgrade(version: Int) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "stock-upgrade-${UUID.randomUUID()}.db"
        try {
            val assets = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context.assets
            // Schema 17 had the baseline tables before offline stock allocation was added.
            val fixtureVersion = if (version == 17) 1 else version
            val schema = assets.open("com.nadim.bikepart.shop.ShopDatabase/$fixtureVersion.json").bufferedReader().use {
                JSONObject(it.readText()).getJSONObject("database")
            }
            context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { database ->
                val entities = schema.getJSONArray("entities")
                for (index in 0 until entities.length()) {
                    val entity = entities.getJSONObject(index)
                    val table = entity.getString("tableName")
                    if (version == 17 && table in setOf("offline_allocations", "offline_sale_queue")) continue
                    database.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                    val indices = entity.optJSONArray("indices")
                    for (i in 0 until (indices?.length() ?: 0)) {
                        database.execSQL(requireNotNull(indices).getJSONObject(i)
                            .getString("createSql").replace("\${TABLE_NAME}", table))
                    }
                }
                val setup = schema.getJSONArray("setupQueries")
                for (index in 0 until setup.length()) database.execSQL(setup.getString(index))
                if (version == 17) {
                    database.execSQL("UPDATE room_master_table SET identity_hash = '9a6093e83d762459c416cf37dba648b6' WHERE id = 42")
                }
                database.execSQL("INSERT INTO shop_state (id, datasetId, revision, appearance) VALUES (1, 'shop', 1, 'System')")
                database.execSQL("INSERT INTO categories VALUES ('category', 'Nuts', 'nuts', 0)")
                database.execSQL("""
                    INSERT INTO products (id, sku, title, categoryId, description, priceRupees)
                    VALUES ('product', 'N-1', 'Nut', 'category', '', 5)
                """.trimIndent())
                database.execSQL("INSERT INTO balances VALUES ('product', 2)")
                database.execSQL("INSERT INTO opening_stock (productId, quantity, recordedAt) VALUES ('product', 2, 0)")
                database.execSQL("INSERT INTO carts (id, number, customer, editVersion) VALUES ('cart', 1, 'Customer', 1)")
                database.execSQL("INSERT INTO cart_lines VALUES ('cart', 'product', 1, 5)")
                if (version == 6) {
                    database.execSQL("INSERT INTO offline_allocations VALUES ('product', 'phone', 1)")
                }
                database.version = version
            }
            Shop.open(context, name).use { shop ->
                val snapshot = shop.snapshot()
                assertEquals("shop", snapshot.datasetId)
                assertEquals(2L, snapshot.products.single().quantity)
                assertEquals("cart", snapshot.carts.single().id)
                assertEquals(1L, snapshot.carts.single().lines.single().quantity)
                assertEquals(if (version == 6) 1L else null, snapshot.offlineStockAllocations["product"]?.remaining)
                assertEquals(emptyList<Any>(), shop.stockSyncOutbox())
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test fun anUnconfirmedOnlineCheckoutSurvivesRestartWithoutCompletingTheSale() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "online-attempt-${UUID.randomUUID()}.db"
        try {
            val attempt = Shop.open(context, name).use { shop ->
                val category = shop.snapshot().categories.first().id
                val product = shop.createProduct("Last unit", category, "", "1", "80")
                val cart = shop.createCart()
                shop.saveCart(cart, 0, "", mapOf(product to "1"))
                shop.prepareOnlineCheckout(cart, 1, "80", "owner")
            }
            Shop.open(context, name).use { shop ->
                val before = shop.snapshot()
                val cart = before.carts.single()
                val product = before.products.single()
                assertEquals(1L, product.quantity)
                assertEquals(0, shop.salesForTest().size)
                assertEquals(attempt, shop.prepareOnlineCheckout(cart.id, 1, "80", "owner"))
                shop.setSellingPrice(product.id, "90")
                val repriced = shop.snapshot().carts.single()
                val retry = shop.prepareOnlineCheckout(cart.id, repriced.editVersion, "90", "owner")
                assertEquals(attempt.operationId, retry.operationId)
                assertEquals(90L, JSONObject(retry.payload).getLong("totalRupees"))
                shop.installOfflineAllocation(checkoutDevice.designationId, mapOf(product.id to 1L))
                val offline = runCatching { shop.checkoutOffline(cart.id, repriced.editVersion, "90", checkoutDevice, "owner") }
                assertFalse(offline.isSuccess)
                assertEquals(retry, shop.stockSyncOutbox().single())
                shop.installOfflineAllocation(checkoutDevice.designationId, emptyMap())

                val lines = mapOf(product.id to mapOf(
                    "beforeBalance" to 1L, "resultBalance" to 0L, "resultRevision" to 1L,
                ))
                assertFalse(shop.applyConfirmedSale(before.datasetId, retry.payload, lines,
                    settleStock = true, confirmedActorUid = "different-cashier"))
                assertEquals(retry, shop.stockSyncOutbox().single())
                repeat(2) {
                    assertEquals(true, shop.applyConfirmedSale(before.datasetId, retry.payload, lines,
                        settleStock = true, confirmedActorUid = "owner"))
                }
                val confirmed = shop.snapshot()
                assertEquals(0L, confirmed.products.single().quantity)
                assertEquals(attempt.operationId, shop.receipt(cart.id)?.id)
                assertEquals(0, confirmed.carts.size)
                assertEquals(0, shop.stockSyncOutbox().size)
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test fun checkoutWaitsForAnEarlierMovementOnTheSameProduct() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "checkout-order-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, name).use { shop ->
                val category = shop.snapshot().categories.first().id
                val first = shop.createProduct("Awaiting stock", category, "", "2", "80")
                val second = shop.createProduct("Ready stock", category, "", "2", "80")
                shop.receiveStock("pending-arrival", first, "1", "40", actorUid = "admin")
                val firstCart = shop.createCart()
                shop.saveCart(firstCart, 0, "", mapOf(first to "1"))
                val secondCart = shop.createCart()
                shop.saveCart(secondCart, 0, "", mapOf(second to "1"))

                val waiting = runCatching {
                    shop.prepareOnlineCheckout(firstCart, 1, "80", "owner")
                }
                assertFalse(waiting.isSuccess)
                assertEquals(secondCart, shop.prepareOnlineCheckout(secondCart, 1, "80", "owner").operationId)

                shop.acknowledgeStockSync("pending-arrival")
                assertEquals(firstCart, shop.prepareOnlineCheckout(firstCart, 1, "80", "owner").operationId)
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test fun rejectedLocalCorrectionDoesNotBlockAConfirmedReceipt() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sourceName = "confirmed-sale-${UUID.randomUUID()}.db"
        val receiverName = "conflicting-stock-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, sourceName).use { source ->
                Shop.open(context, receiverName).use { receiver ->
                    val product = source.createProduct("Last piece", source.snapshot().categories.first().id, "", "1", "80")
                    val catalog = ConfirmedCatalog.fromSnapshot(source.snapshot(), 1)
                    receiver.applyConfirmedCatalog(catalog, adoptPristineDataset = true)
                    receiver.correctStock("counted-loss", product, CorrectionKind.Loss, "1", "Missing", "admin")
                    receiver.markStockSyncConflict("counted-loss", "insufficient-stock", 0)

                    val cart = source.createCart()
                    source.saveCart(cart, 0, "", mapOf(product to "1"))
                    val sale = source.prepareOnlineCheckout(cart, 1, "80", "owner")
                    val lines = mapOf(product to mapOf(
                        "beforeBalance" to 1L, "resultBalance" to 0L, "resultRevision" to 1L,
                    ))
                    assertEquals(true, receiver.applyConfirmedSale(catalog.datasetId, sale.payload, lines, settleStock = true))

                    val snapshot = receiver.snapshot()
                    assertEquals(0L, snapshot.products.single().quantity)
                    assertEquals(sale.operationId, receiver.salesForTest().single().id)
                    assertEquals("insufficient-stock", receiver.stockSyncOutbox().single().conflict)
                }
            }
        } finally {
            context.deleteDatabase(sourceName)
            context.deleteDatabase(receiverName)
        }
    }

    @Test fun remoteStockReceiptKeepsLocalOfflineSalesAppliedToRoom() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "stock-overlay-${UUID.randomUUID()}.db"
        Shop.open(context, name).use { shop ->
            val category = shop.snapshot().categories.first().id
            val product = shop.createProduct("Offline allocation overlay", category, "", "5", "80")
            val datasetId = shop.snapshot().datasetId
            shop.installOfflineAllocation(phoneBDevice.designationId, mapOf(product to 2L))
            val cart = shop.createCart()
            shop.saveCart(cart, 0, "", mapOf(product to "1"))
            shop.checkoutOffline(cart, 1, "80", phoneBDevice, "owner")

            assertEquals(true, shop.applyConfirmedStock(datasetId, product, 5, 0, "initial-head",
                phoneBDevice.designationId, 2))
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
