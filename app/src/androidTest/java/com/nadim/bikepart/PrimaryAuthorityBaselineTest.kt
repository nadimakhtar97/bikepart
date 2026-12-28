package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.CheckoutShortage
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.OfflineCheckoutDevice
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Characterizes legacy allocation before replacing it with a sole primary authority. */
class PrimaryAuthorityBaselineTest {
    @Test
    fun fullLegacyAllocationBlocksOnlineEvenForTheSameCashier() = runBlocking {
        withShop { shop ->
            val product = shop.createProduct("Synthetic brake pad", shop.snapshot().categories.first().id, "", "10", "80")
            val primary = OfflineCheckoutDevice("a".repeat(64))
            val secondary = OfflineCheckoutDevice("b".repeat(64))
            val cashier = "same-google-user"
            shop.installOfflineAllocation(primary.designationId, mapOf(product to 10L))
            val cart = shop.createCart()
            val version = shop.saveCart(cart, 0, "", mapOf(product to "2"))
            val online = runCatching { shop.prepareOnlineCheckout(cart, version, "160", cashier) }.exceptionOrNull()
            assertTrue("All ten pieces reserved; even this cashier cannot start an online sale", online is CheckoutShortage)
            assertNull(shop.receipt(cart))
            assertTrue(shop.stockSyncOutbox().isEmpty())
            val foreign = runCatching { shop.checkoutOffline(cart, version, "160", secondary, cashier) }.exceptionOrNull()
            assertTrue("Same user on a different installation has no allocation", foreign is CheckoutShortage)
            assertEquals(10L, shop.snapshot().products.single { it.id == product }.quantity)
            val sale = shop.checkoutOffline(cart, version, "160", primary, cashier)
            assertEquals(sale.id, shop.checkoutOffline(cart, version, "160", primary, cashier).id)
            assertEquals(8L, shop.snapshot().products.single { it.id == product }.quantity)
            assertEquals(8L, shop.snapshot().offlineStockAllocations.getValue(product).remaining)
            assertEquals(1, shop.salesForTest().size)
            assertEquals(1, shop.queuedOfflineSales().size)
        }
    }

    @Test
    fun newerAllocationSnapshotDoesNotForgetPendingOfflineConsumption() = runBlocking {
        withShop { shop ->
            val product = shop.createProduct("Synthetic quota refresh", shop.snapshot().categories.first().id, "", "10", "80")
            val primary = OfflineCheckoutDevice("a".repeat(64))
            val dataset = shop.snapshot().datasetId
            shop.installOfflineAllocation(primary.designationId, mapOf(product to 3L))
            val cart = shop.createCart()
            val version = shop.saveCart(cart, 0, "", mapOf(product to "2"))
            val sale = shop.checkoutOffline(cart, version, "160", primary, "owner")
            assertEquals(1L, shop.snapshot().offlineStockAllocations.getValue(product).remaining)
            // The server increases the grant to five while the offline sale has not reached it.
            assertTrue(shop.applyConfirmedStock(dataset, product, 10L, 0L, "grant-update", primary.designationId, 5L))
            assertEquals(8L, shop.snapshot().products.single { it.id == product }.quantity)
            assertEquals(3L, shop.snapshot().offlineStockAllocations.getValue(product).remaining)
            assertEquals(sale.id, shop.queuedOfflineSales().single().saleId)
            assertEquals(1, shop.salesForTest().size)
        }
    }

    private suspend fun withShop(block: suspend (Shop) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "primary-authority-baseline-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, name).use { block(it) }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
