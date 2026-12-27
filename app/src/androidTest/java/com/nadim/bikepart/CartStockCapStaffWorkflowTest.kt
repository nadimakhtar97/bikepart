package com.nadim.bikepart

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.*
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import dagger.hilt.android.testing.HiltAndroidTest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@HiltAndroidTest
class CartStockCapStaffWorkflowTest : VerifiedActivityTest() {
    @get:Rule val compose = createEmptyComposeRule()
    override val fixtureDatabase = "cart-stock-cap-${UUID.randomUUID()}.db"
    internal override fun fixtureMembership(uid: String) =
        ShopMembership(uid, ShopRole.Staff, setOf(ShopPermission.Checkout))

    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun snapshot() = runBlocking { Shop.open(context, fixtureDatabase).use { it.snapshot() } }
    private fun await(text: String) = compose.waitUntil(15_000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }
    private fun openDraft(name: String) {
        await("Sales")
        compose.onNode(hasText("Sales") and SemanticsMatcher.expectValue(
            androidx.compose.ui.semantics.SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Tab
        )).performClick()
        await(name)
        compose.onNode(hasText(name) and hasClickAction()).performScrollTo().performClick()
        await("Saved on this phone")
    }

    @Test fun rapidBufferedTapsStopAtCurrentStockWithoutLosingDraft() {
        grantNotificationPermission()
        val title = "Synthetic limited pad"
        val (productId, cartId) = runBlocking {
            Shop.open(context, fixtureDatabase).use { shop ->
                val id = shop.createProduct(title, shop.snapshot().categories.first().id, "", "5", "80")
                val cart = shop.createCart()
                shop.saveCart(cart, 0, "Counter customer", mapOf(id to "3"))
                id to cart
            }
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var model: ShopViewModel
            scenario.onActivity { model = ViewModelProvider(it)[ShopViewModel::class.java] }
            openDraft("Draft ${snapshot().carts.single().displayNumber}")
            val plus = compose.onNodeWithContentDescription("Increase quantity of $title")
            plus.performScrollTo().assertIsEnabled()
            // Each event uses the same latest buffered quantity even before Compose or Room catches up.
            compose.runOnIdle {
                repeat(12) { model.stepCart(productId, 1) }
                assertEquals("5", model.cartDraft.value?.quantities?.get(productId))
            }
            compose.waitUntil(15_000) { snapshot().carts.single { it.id == cartId }.lines.single().quantity == 5L }
            await("Saved on this phone")
            plus.assertIsNotEnabled()
            compose.onNodeWithContentDescription("Decrease quantity of $title").performClick()
            compose.waitUntil(15_000) { snapshot().carts.single().lines.single().quantity == 4L }
            plus.assertIsEnabled()
            assertEquals(5L, snapshot().products.single { it.id == productId }.quantity)
        }
    }

    @Test fun staffRemovesWholeLinesKeepsOtherQuoteCustomerStockAndEmptyDraft() {
        grantNotificationPermission()
        val prefix = "Synthetic"
        lateinit var cartId: String
        lateinit var active: String
        lateinit var archived: String
        lateinit var deleted: String
        lateinit var other: String
        runBlocking {
            Shop.open(context, fixtureDatabase).use { shop ->
                val category = shop.snapshot().categories.first().id
                active = shop.createProduct("$prefix active pad", category, "", "5", "80")
                archived = shop.createProduct("$prefix archived cap", category, "", "4", "45")
                deleted = shop.createProduct("$prefix deleted bolt", category, "", "6", "20")
                other = shop.createProduct("$prefix retained washer", category, "", "7", "15")
                cartId = shop.createCart()
                shop.saveCart(cartId, 0, "Synthetic customer", mapOf(active to "3", archived to "2",
                    deleted to "3", other to "2"), customerPhone = "+1 202 555 0100",
                    customerAddress = "Synthetic lane")
                shop.deleteProduct(deleted, TestShopSession.admin)
            }
            // An archived cart line cannot normally be created locally; this represents
            // a retained unavailable line from an earlier/remote fixture, not a UI archive.
            val db = Room.databaseBuilder(context, ShopDatabase::class.java, fixtureDatabase).build()
            try {
                val dao = db.dao()
                dao.updateProduct(requireNotNull(dao.product(archived)).copy(archived = true))
            } finally {
                db.close()
            }
        }
        val before = snapshot()
        val beforeCart = before.carts.single { it.id == cartId }
        val stock = before.products.associate { it.id to it.quantity }
        val quotes = beforeCart.lines.associateBy { it.productId }
        ActivityScenario.launch(MainActivity::class.java).use {
            openDraft("Draft ${beforeCart.displayNumber}")
            fun remove(productId: String, productTitle: String) {
                compose.onNodeWithContentDescription("Actions for $productTitle").performScrollTo().performClick()
                compose.onNodeWithText("Remove product").assertIsEnabled().performClick()
                compose.waitUntil(15_000) { snapshot().carts.single { it.id == cartId }.lines.none { it.productId == productId } }
                await("Saved on this phone")
            }
            remove(active, "$prefix active pad")
            assertEquals(quotes.getValue(other), snapshot().carts.single().lines.single { it.productId == other })
            remove(archived, "$prefix archived cap")
            remove(deleted, "$prefix deleted bolt")
            val retained = snapshot().carts.single { it.id == cartId }
            assertEquals(listOf(quotes.getValue(other)), retained.lines)
            assertEquals(beforeCart.customer, retained.customer)
            assertEquals(beforeCart.customerPhone, retained.customerPhone)
            assertEquals(beforeCart.customerAddress, retained.customerAddress)
            assertEquals(stock, snapshot().products.associate { it.id to it.quantity })
            remove(other, "$prefix retained washer")
            val empty = snapshot().carts.single { it.id == cartId }
            assertTrue(empty.lines.isEmpty())
            assertEquals(beforeCart.customer, empty.customer)
            assertEquals(beforeCart.customerPhone, empty.customerPhone)
            assertEquals(beforeCart.customerAddress, empty.customerAddress)
            assertEquals(stock, snapshot().products.associate { it.id to it.quantity })
            compose.onNodeWithText("Checkout").assertIsNotEnabled()
            assertNull(runBlocking { Shop.open(context, fixtureDatabase).use { shop -> shop.receipt(cartId) } })
        }
    }
    @Test fun staleRemovalWaitsForExplicitRetryAndKeepsRemoteCustomer() {
        grantNotificationPermission()
        lateinit var removed: String
        lateinit var retained: String
        lateinit var cartId: String
        runBlocking {
            Shop.open(context, fixtureDatabase).use { shop ->
                val category = shop.snapshot().categories.first().id
                removed = shop.createProduct("Synthetic stale removal", category, "", "5", "80")
                retained = shop.createProduct("Synthetic retained line", category, "", "5", "20")
                cartId = shop.createCart()
                shop.saveCart(cartId, 0, "First customer", mapOf(removed to "3", retained to "2"))
            }
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var model: ShopViewModel
            scenario.onActivity { model = ViewModelProvider(it)[ShopViewModel::class.java] }
            openDraft("Draft ${snapshot().carts.single().displayNumber}")
            compose.runOnIdle { model.stepCart(retained, 1) }
            runBlocking { repository.currentShop().saveCart(cartId, 1, "Remote customer",
                mapOf(removed to "3", retained to "2")) }
            compose.waitUntil(15_000) {
                compose.onAllNodesWithTag("cart-draft-stale").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
            }
            compose.onNodeWithContentDescription("Actions for Synthetic stale removal").performScrollTo().performClick()
            compose.onNodeWithText("Remove product").performClick()
            assertEquals("Remote customer", snapshot().carts.single().customer)
            assertEquals(3L, snapshot().carts.single().lines.single { it.productId == removed }.quantity)
            compose.onNodeWithTag("cart-draft-retry").performScrollTo().performClick()
            compose.waitUntil(15_000) {
                snapshot().carts.single().let { it.customer == "Remote customer" &&
                    it.lines.singleOrNull() == CartLine(retained, 3, 20) }
            }
            await("Saved on this phone")
        }
    }

}
