package com.nadim.bikepart

import android.content.Context
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.shop.SaleListEntry
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.DraftNumberRow
import com.nadim.bikepart.shop.SaleRow
import com.nadim.bikepart.shop.SalesFilter
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.ShopDatabase
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.ui.LocalShopMembership
import com.nadim.bikepart.ui.home.HomeScreen
import com.nadim.bikepart.ui.sales.SaleReceipt
import com.nadim.bikepart.ui.sales.SalesHistory
import com.nadim.bikepart.ui.theme.BikepartTheme
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class SalesHistoryQueryTest {
    @get:Rule val compose = createComposeRule()
    private val reader = ShopMembership("reader", ShopRole.Staff, setOf(ShopPermission.ReadSales))
    private val cashier = ShopMembership("cashier", ShopRole.Owner, emptySet())

    @Test fun windowsKeepExactFilteredDayTotalsAndPreviouslyLoadedReceipts() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, ShopDatabase::class.java).build()
        Shop.staged(context, database, context.cacheDir).use { shop ->
            val dao = database.dao()
            val midnight = Instant.parse("2026-11-13T18:30:00Z").toEpochMilli()
            repeat(55) { number ->
                dao.insertSale(SaleRow("receipt-" + number.toString().padStart(2, '0'), "cart-$number", number.toLong() + 1,
                    "Élodie %_[*?]", midnight, number.toLong() + 1, Long.MAX_VALUE, Long.MAX_VALUE, 0))
            }
            dao.insertSale(SaleRow("before", "cart-before", 80, "Élodie %_[*?]", midnight - 1, 80, 1, 1, 0))
            dao.insertSale(SaleRow("next-day", "cart-next-day", 83, "Élodie %_[*?]", midnight + 86_400_000, 83, 1, 1, 0))
            dao.insertSale(SaleRow("unmatched", "cart-unmatched", 81, "Élodie ABC", midnight, 81, 1, 1, 0))

            val day = LocalDate.parse("2026-11-14")
            val filter = SalesFilter(ZoneId.of("Asia/Kolkata"), day, day, " éLODIE %_[*?] ", "Panier ", " clos")
            val first = shop.observeSalesHistory(reader, filter).first()
            assertTrue(first.hasOlder)
            assertEquals("receipt-00", first.days.single().receipts.first().id)
            assertEquals(55L, first.matchCount)
            assertEquals(55L, first.days.single().count)
            assertEquals("507285462027012669385", first.days.single().totalRupees.toString())

            val full = shop.observeSalesHistory(reader, filter, first.lastReceipt).first()
            assertFalse(full.hasOlder)
            assertEquals("receipt-54", full.lastReceipt?.id)
            assertEquals(first.days.single().totalRupees, full.days.single().totalRupees)
            assertEquals(listOf("receipt-08"), shop.observeSalesHistory(reader,
                filter.copy(query = "PANIER 9 clos")).first().days.single().receipts.map { it.id })
            assertEquals(listOf("receipt-08"), shop.observeSalesHistory(reader,
                filter.copy(query = " ReCeIpT-08 ")).first().days.single().receipts.map { it.id })

            dao.insertSale(SaleRow("newer", "cart-newer", 82, "Élodie %_[*?]", midnight + 1, 82, 1, 1, 0))
            val afterSync = shop.observeSalesHistory(reader, filter, first.lastReceipt).first()
            assertEquals("newer", afterSync.days.single().receipts.first().id)
            assertEquals(full.days.single().receipts.map { it.id }, afterSync.days.single().receipts.drop(1).map { it.id })

            assertNull(shop.observeHistoricalReceipt(cashier, "cart-8").first())
            assertEquals("receipt-08", shop.observeHistoricalReceipt(reader, "cart-8").first()?.id)
            assertTrue(shop.observeSalesHistory(cashier, filter).first().days.isEmpty())
        }
    }

    @Test fun completedRowsAndDetailsShowDisplayOrdinalWithoutReceiptIds() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, ShopDatabase::class.java).build()
        Shop.staged(context, database, context.cacheDir).use { shop ->
            val id = "38b49144-70de-47f9-8405-31a2c73d4940"
            val cartId = "synthetic-cart"
            val time = Instant.parse("2026-11-14T10:00:00Z").toEpochMilli()
            val receipt = runBlocking {
                database.dao().insertSale(SaleRow(id, cartId, 99, "", time, 1, 80, 80, 0))
                database.dao().insertDraftNumber(DraftNumberRow(cartId, "origin", "2026-11-14", 2))
                requireNotNull(shop.receipt(cartId))
            }
            assertEquals(99L, receipt.cartNumber)
            assertEquals(2L, receipt.displayNumber)
            val selected = mutableStateOf<String?>(null)
            val session = SalesReadSession(shop, reader)
            compose.setContent {
                BikepartTheme {
                    if (selected.value == cartId) SaleReceipt(receipt) {}
                    else SalesHistory(session) { selected.value = it }
                }
            }
            val row = compose.onNodeWithContentDescription("Open receipt · Sale 2")
            fun awaitRow() = compose.waitUntil(10_000) {
                compose.onAllNodesWithContentDescription("Open receipt · Sale 2").fetchSemanticsNodes().isNotEmpty()
            }
            awaitRow()
            compose.onNodeWithText("Sale 2").assertExists()
            compose.onNodeWithText(id, substring = true, useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithText("Draft 2").assertDoesNotExist()
            val search = compose.onNodeWithContentDescription("Search receipts or customer")
            for (query in listOf("Sale 2", "Draft 2", id, "")) {
                search.performTextReplacement(query)
                awaitRow()
                row.assertExists()
            }
            row.performClick()
            compose.onNodeWithText("Cash sale · Sale 2").assertIsDisplayed()
            compose.onNodeWithText(id, substring = true, useUnmergedTree = true).assertDoesNotExist()
            assertEquals(cartId, selected.value)
        }
    }

    @Test fun homeRecentSalesShowOrdinalItemsAmountAndReceiptActionWithoutPaidBadge() {
        val selected = mutableStateOf<String?>(null)
        val sales = listOf(
            SaleListEntry("internal-receipt-2", "cart-2", 2, "", 2L, 150L, 2),
            SaleListEntry("internal-receipt-1", "cart-1", 1, "", 1L, 80L, 1),
        )
        compose.setContent {
            BikepartTheme {
                CompositionLocalProvider(LocalShopMembership provides reader) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        HomeScreen(
                            shop = ShopSnapshot(emptyList(), emptyList(), 0, Appearance.System),
                            recentSales = sales, onAdd = {}, onStock = {}, onNewSale = {},
                            onCarts = {}, onReceive = {}, onSales = {},
                            onSale = { selected.value = it }, busy = false,
                        )
                    }
                }
            }
        }
        compose.onNodeWithText("Recent sales").assertExists()
        compose.onNodeWithText("Sale 2", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Sale 1", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("2 items", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("1 item", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("₹150", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("₹80", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Paid", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Open receipt · Sale 2").performScrollTo().performClick()
        assertEquals("cart-2", selected.value)
    }

    @Test fun syncingANewerReceiptKeepsTheVisibleRowAtTheSameScrollPosition() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, ShopDatabase::class.java).build()
        Shop.staged(context, database, context.cacheDir).use { shop ->
            val dao = database.dao()
            val recordedAt = Instant.parse("2026-11-14T10:00:00Z").toEpochMilli()
            runBlocking {
                repeat(35) { number ->
                    dao.insertSale(SaleRow("receipt-" + number.toString().padStart(2, '0'), "cart-$number", number.toLong() + 1,
                        "", recordedAt, number.toLong() + 1, 1, 1, 0))
                }
            }
            val session = SalesReadSession(shop, reader)
            compose.setContent { BikepartTheme { SalesHistory(session) {} } }
            val list = compose.onNode(hasScrollToIndexAction())
            compose.waitUntil(10_000) {
                compose.onAllNodes(androidx.compose.ui.test.hasText("35 completed receipts"))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            list.performScrollToKey("sale:receipt-25")
            val anchor = compose.onNodeWithText("Sale 26")
            val before = anchor.getUnclippedBoundsInRoot().top
            fun position() = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
            val initialPosition = position()

            runBlocking {
                dao.insertSale(SaleRow("newer", "cart-newer", 36, "", recordedAt + 1, 36, 1, 1, 0))
            }

            compose.waitUntil(10_000) { position() > initialPosition }
            anchor.assertIsDisplayed()
            assertEquals(before, anchor.getUnclippedBoundsInRoot().top)
        }
    }
}
