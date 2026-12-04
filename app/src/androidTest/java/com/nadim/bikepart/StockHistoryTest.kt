package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.CorrectionKind
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import java.util.UUID
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class StockHistoryTest {
    @Test fun adminPagesOnlyTheSelectedProductsArrivalsAndCorrections() = runBlocking {
        withShop { shop, _, _ ->
            val category = shop.snapshot().categories.first().id
            val product = shop.createProduct("Pad", category, "", "1", "80")
            val other = shop.createProduct("Bolt", category, "", "1", "80")
            for (index in 1..22) {
                shop.receiveStock("arrival-$index", product, "1", index.toString())
                shop.correctStock("correction-$index", product, CorrectionKind.Loss, "1", "Count $index")
            }
            shop.receiveStock("other-arrival", other, "1", "100")
            shop.correctStock("other-correction", other, CorrectionKind.Loss, "1", "Other product")

            val reader = StockHistoryReader(MutableStateFlow(shop), MutableStateFlow(admin))
            val arrivals = requireNotNull(reader.arrivals(product).first { it != null })
            val corrections = requireNotNull(reader.corrections(product).first { it != null })
            assertEquals((22 downTo 3).map { "arrival-$it" }, arrivals.rows.map { it.operationId })
            assertEquals((22 downTo 3).map { "correction-$it" }, corrections.rows.map { it.operationId })
            assertEquals(22L, arrivals.rows.first().unitCostRupees)
            assertEquals("Count 22", corrections.rows.first().reason)

            shop.receiveStock("new-arrival", product, "2", "40")
            val olderArrivals = requireNotNull(reader.arrivals(product, requireNotNull(arrivals.next)).first { it != null })
            val olderCorrections = requireNotNull(reader.corrections(product, requireNotNull(corrections.next)).first { it != null })
            assertEquals(listOf("arrival-2", "arrival-1"), olderArrivals.rows.map { it.operationId })
            assertEquals(listOf("correction-2", "correction-1"), olderCorrections.rows.map { it.operationId })
            assertNull(olderArrivals.next)
            assertNull(olderCorrections.next)
        }
    }

    @Test fun revokingAdminClearsBothHistoriesDespiteStockWriteGrants() = runBlocking {
        withShop { shop, context, name ->
            val product = shop.createProduct("Pad", shop.snapshot().categories.first().id, "", "1", "80")
            shop.receiveStock("arrival", product, "1", "20")
            shop.correctStock("correction", product, CorrectionKind.Loss, "1", "Missing")
            val activeShop = MutableStateFlow<Shop?>(shop)
            val access = MutableStateFlow(admin)
            val reader = StockHistoryReader(activeShop, access)
            val arrivalCounts = Channel<Int?>(Channel.UNLIMITED)
            val correctionCounts = Channel<Int?>(Channel.UNLIMITED)
            val arrivals = launch { reader.arrivals(product).collect { arrivalCounts.send(it?.rows?.size) } }
            val corrections = launch { reader.corrections(product).collect { correctionCounts.send(it?.rows?.size) } }
            try {
                withTimeout(5_000) {
                    assertNull(arrivalCounts.receive())
                    assertNull(correctionCounts.receive())
                    assertEquals(1, arrivalCounts.receive())
                    assertEquals(1, correctionCounts.receive())
                    access.value = admin.copy(
                        membership = ShopMembership("admin", ShopRole.Staff, setOf(ShopPermission.ReceiveStock, ShopPermission.CorrectStock)),
                    )
                    assertNull(arrivalCounts.receive())
                    assertNull(correctionCounts.receive())
                    assertNull(reader.arrivals(product).first())
                    assertNull(reader.corrections(product).first())

                    access.value = admin
                    assertNull(arrivalCounts.receive())
                    assertNull(correctionCounts.receive())
                    assertEquals(1, arrivalCounts.receive())
                    assertEquals(1, correctionCounts.receive())
                    Shop.open(context, name).use { reopened ->
                        assertEquals(shop.snapshot().datasetId, reopened.snapshot().datasetId)
                        activeShop.value = reopened
                        assertNull(arrivalCounts.receive())
                        assertNull(correctionCounts.receive())
                        assertEquals(1, arrivalCounts.receive())
                        assertEquals(1, correctionCounts.receive())
                        access.value = admin.copy(uid = "another", membership = ShopMembership("another", ShopRole.Admin, emptySet()))
                        assertNull(arrivalCounts.receive())
                        assertNull(correctionCounts.receive())
                        assertEquals(1, arrivalCounts.receive())
                        assertEquals(1, correctionCounts.receive())
                    }
                }
            } finally {
                arrivals.cancelAndJoin()
                corrections.cancelAndJoin()
            }
        }
    }

    private val admin = ShopAccess("admin", ShopMembership("admin", ShopRole.Admin, emptySet()), ShopAccess.Status.Verified)

    private suspend fun withShop(action: suspend (Shop, Context, String) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "stock-history-${UUID.randomUUID()}.db"
        try { Shop.open(context, name).use { action(it, context, name) } }
        finally { context.deleteDatabase(name) }
    }
}
