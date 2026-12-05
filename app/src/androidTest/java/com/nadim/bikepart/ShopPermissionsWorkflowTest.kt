package com.nadim.bikepart

import dagger.hilt.android.testing.HiltAndroidTest
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.ShopAccess
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@HiltAndroidTest
class ShopPermissionsWorkflowTest : HiltShopTest() {
    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test fun staffSwitchClosesAdminReceiptAndAllowsOfflineRoomStockUntilRevoked() {
        val title = "Permissions brake pads ${System.nanoTime()}"
        val (productId, cartName) = runBlocking {
            Shop.open(app).use { shop ->
                val categoryId = shop.snapshot().categories.first().id
                val id = shop.createProduct(title, categoryId, "", "2", "100", buyingPriceRupees = "65")
                val cart = shop.createCart()
                shop.saveCart(cart, 0, "Restricted receipt customer", mapOf(id to "1"))
                val name = shop.snapshot().carts.single { it.id == cart }.name
                shop.checkout(cart, 1, "100")
                id to name
            }
        }
        val staff = ShopMembership("test-staff", ShopRole.Staff, emptySet())
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            try {
                await("More")
                click("More")
                click("Sales history", scroll = true)
                click("Open receipt · $cartName", scroll = true)
                await("Restricted receipt customer")
                scenario.onActivity {
                    shopSession.setTestAccess(ShopAccess(staff.uid, staff, ShopAccess.Status.Offline))
                    val model = androidx.lifecycle.ViewModelProvider(it)[ShopViewModel::class.java]
                    model.write(ShopPermission.EditProducts, { setSellingPrice(productId, "400") })
                }
                await("Stock")
                compose.onNodeWithText("Restricted receipt customer").assertDoesNotExist()
                compose.onNodeWithText("Carts").assertDoesNotExist()
                click("Stock")
                await(title)
                click(title, scroll = true)
                await("Product details")
                compose.onNodeWithText("Buying price", substring = true).assertDoesNotExist()
                assertEquals(100L, runBlocking { Shop.open(app).use { it.snapshot().products.single { p -> p.id == productId }.priceRupees } })
                scenario.onActivity { shopSession.setTestAccess(ShopAccess(staff.uid, null, ShopAccess.Status.Missing)) }
                await("Google account")
                compose.onNodeWithText(title).assertDoesNotExist()
                compose.onNodeWithText("Stock").assertDoesNotExist()
            } finally {
                scenario.onActivity { shopSession.setTestAccess() }
            }
        }
    }

    private fun await(text: String) {
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun click(text: String, scroll: Boolean = false) {
        val node = compose.onNode((hasText(text) or hasContentDescription(text)) and hasClickAction())
        if (scroll) node.performScrollTo()
        node.performClick()
    }
}
