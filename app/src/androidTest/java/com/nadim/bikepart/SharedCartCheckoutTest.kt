package com.nadim.bikepart

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import com.nadim.bikepart.shop.Appearance
import com.nadim.bikepart.shop.Cart
import com.nadim.bikepart.shop.CartLine
import com.nadim.bikepart.shop.Product
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.ShopSnapshot
import com.nadim.bikepart.shop.isForeignOrigin
import com.nadim.bikepart.ui.carts.CartRoute
import com.nadim.bikepart.ui.theme.BikepartTheme
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** A shared cart can be read and edited everywhere, but only its origin installation may take payment. */
class SharedCartCheckoutTest {
    @get:Rule val compose = createComposeRule()

    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    private val foreignCheckoutMessage =
        "This draft was created on another phone. Only that phone can take payment for it. You can still edit and save it."

    private fun assertForeignCartCheckout(error: Throwable) {
        assertTrue(
            "Expected ForeignCartCheckout, got ${error::class.simpleName}: ${error.message}",
            error is IllegalStateException && error::class.simpleName == "ForeignCartCheckout",
        )
        assertEquals(foreignCheckoutMessage, error.message)
    }

    @Test
    fun remotePhoneCannotCheckoutOriginOwnedCart() = runBlocking {
        val name = "shared-cart-checkout-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, name).use { shop ->
                val category = shop.snapshot().categories.first().id
                val productId = shop.createProduct("Synthetic origin-owned pad", category, "", "5", "25")
                val cartId = shop.createCart()
                val version = shop.saveCart(cartId, 0, "", mapOf(productId to "1"))
                val localOrigin = shop.snapshot().localOriginDeviceId
                val foreignOrigin = UUID.randomUUID().toString()

                SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, 0).use { db ->
                    db.execSQL(
                        "UPDATE carts SET originDeviceId = ?, originLabel = ? WHERE id = ?",
                        arrayOf(foreignOrigin, "Phone A", cartId),
                    )
                }
                val shared = shop.snapshot().carts.single { it.id == cartId }
                assertEquals(foreignOrigin, shared.originDeviceId)
                assertTrue(shared.isForeignOrigin(localOrigin))

                val checkoutError = runCatching { shop.checkoutNew(cartId, version, "25") }.exceptionOrNull()
                assertForeignCartCheckout(requireNotNull(checkoutError) { "Foreign cart checkout was allowed" })
                assertTrue(shop.snapshot().carts.any { it.id == cartId })
                assertNull(shop.receipt(cartId))
                assertTrue("No sale may be written for a rejected foreign cart", shop.salesForTest().isEmpty())

                val editedVersion = shop.saveCart(cartId, version, "Edited elsewhere", mapOf(productId to "1"))
                assertEquals(version + 1, editedVersion)
                val edited = shop.snapshot().carts.single { it.id == cartId }
                assertEquals("Edited elsewhere", edited.customer)
                assertEquals(foreignOrigin, edited.originDeviceId)

                val localCartId = shop.createCart()
                val localVersion = shop.saveCart(localCartId, 0, "", mapOf(productId to "1"))
                val localCart = shop.snapshot().carts.single { it.id == localCartId }
                assertEquals(localOrigin, localCart.originDeviceId)
                val sale = shop.checkoutNew(localCartId, localVersion, "25")
                assertEquals(localCartId, sale.cartId)
                assertEquals(1, shop.salesForTest().size)
                assertTrue(shop.snapshot().carts.none { it.id == localCartId })
                assertTrue(shop.snapshot().carts.any { it.id == cartId })
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun cartRouteBlocksCheckoutOnForeignCart() {
        val product = Product(
            id = "product-local",
            sku = "BP-LOCAL",
            title = "Synthetic block pad",
            categoryId = "category-local",
            description = "",
            priceRupees = 25,
            quantity = 5,
        )
        fun snapshot(origin: String) = ShopSnapshot(
            categories = emptyList(),
            products = listOf(product),
            revision = 0,
            appearance = Appearance.System,
            carts = listOf(Cart(
                id = "cart-local",
                number = 1,
                customer = "",
                editVersion = 0,
                lines = listOf(CartLine(product.id, 1, 25)),
                originDeviceId = origin,
            )),
            localOriginDeviceId = "device-local",
        )

        var state by mutableStateOf(snapshot("device-remote"))
        compose.setContent {
            BikepartTheme {
                val shop = state
                CartRoute(
                    shop = shop,
                    draft = CartDraft(shop.carts.single()),
                    busy = false,
                    error = null,
                    edit = {}, editPhone = {}, step = { _, _ -> },
                    addProduct = {},
                    retry = {},
                    reload = {},
                    checkout = {},
                    removeProduct = {},
                )
            }
        }
        val checkoutButton = hasText(context.getString(R.string.cart_checkout)) and hasClickAction()
        compose.onNodeWithTag("cart-origin-checkout-blocked").assertIsDisplayed()
        compose.onNode(checkoutButton).assertIsNotEnabled()

        state = snapshot("device-local")
        compose.waitForIdle()
        compose.onNodeWithTag("cart-origin-checkout-blocked").assertDoesNotExist()
        compose.onNode(checkoutButton).assertIsEnabled()
    }

    private suspend fun assertRejected(message: String, action: suspend () -> Unit) {
        val error = runCatching { action() }.exceptionOrNull()
        assertTrue("$message: expected rejection but the sale committed", error != null)
        assertFalse("$message: rejection must not be an assertion failure", error is AssertionError)
    }
}


