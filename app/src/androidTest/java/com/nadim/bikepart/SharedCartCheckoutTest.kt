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
import com.nadim.bikepart.sync.OfflineCheckoutDevice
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
        "This cart was created on another phone. Only that phone can take payment for it. You can still edit and save it."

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

                val onlineError = runCatching {
                    shop.prepareOnlineCheckout(cartId, version, "25", "synthetic-member")
                }.exceptionOrNull()
                assertForeignCartCheckout(requireNotNull(onlineError) { "Foreign online checkout was allowed" })
                assertTrue(shop.stockSyncOutbox().isEmpty())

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
                    removeUnavailable = {},
                    pause = {},
                    addProduct = {},
                    retry = {},
                    reload = {},
                    checkout = {},
                    discard = {},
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

    @Test
    fun offlineSaleStillRequiresOriginAndAllocationProof() = runBlocking {
        val name = "shared-cart-offline-proof-${UUID.randomUUID()}.db"
        try {
            Shop.open(context, name).use { shop ->
                val category = shop.snapshot().categories.first().id
                val product = shop.createProduct("Synthetic allocation pad", category, "", "3", "40")
                val designated = OfflineCheckoutDevice("a".repeat(64))
                val foreign = OfflineCheckoutDevice("b".repeat(64))
                shop.installOfflineAllocation(designated.designationId, mapOf(product to 2L))
                val cart = shop.createCart()
                val version = shop.saveCart(cart, 0, "", mapOf(product to "1"))

                // A caller that only knows the public designation hash must not spend the secret owner's allocation.
                assertRejected("hash-only caller must not sell") {
                    shop.checkoutOffline(cart, version, "40", OfflineCheckoutDevice(designated.designationId), "actor")
                }
                assertTrue("A hash-only rejection must not write a sale", shop.salesForTest().isEmpty())
                assertTrue("A hash-only rejection must not queue stock sync", shop.stockSyncOutbox().isEmpty())
                assertTrue("A hash-only rejection must not queue an offline sale", shop.queuedOfflineSales().isEmpty())
                assertEquals(3L, shop.snapshot().products.single { it.id == product }.quantity)
                assertEquals(2L, shop.snapshot().offlineStockAllocations.getValue(product).remaining)
                assertTrue("The cart must stay open after a hash-only rejection", shop.snapshot().carts.any { it.id == cart })

                // A cart owned by another installation still cannot be sold offline, even with the allocation secret.
                val localOrigin = shop.snapshot().localOriginDeviceId
                val foreignOrigin = foreign.designationId
                SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, 0).use { db ->
                    db.execSQL("UPDATE carts SET originDeviceId = ? WHERE id = ?", arrayOf(foreignOrigin, cart))
                }
                assertEquals(foreignOrigin, shop.snapshot().carts.single { it.id == cart }.originDeviceId)
                val foreignError = runCatching {
                    shop.checkoutOffline(cart, version, "40", designated, "actor")
                }.exceptionOrNull()
                assertForeignCartCheckout(requireNotNull(foreignError) { "Foreign cart offline checkout was allowed" })
                assertTrue("A foreign-origin rejection must not write a sale", shop.salesForTest().isEmpty())
                assertTrue("A foreign-origin rejection must not queue work", shop.stockSyncOutbox().isEmpty())
                assertTrue("A foreign-origin rejection must not queue an offline sale", shop.queuedOfflineSales().isEmpty())
                assertEquals(3L, shop.snapshot().products.single { it.id == product }.quantity)
                assertEquals(2L, shop.snapshot().offlineStockAllocations.getValue(product).remaining)
                assertTrue("The cart must stay open after a foreign-origin rejection", shop.snapshot().carts.any { it.id == cart })
                SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, 0).use { db ->
                    db.execSQL("UPDATE carts SET originDeviceId = ? WHERE id = ?", arrayOf(localOrigin, cart))
                }

                // The designated origin succeeds exactly once and a retry returns the same receipt.
                val sale = shop.checkoutOffline(cart, version, "40", designated, "actor")
                assertEquals(sale, shop.checkoutOffline(cart, version, "40", designated, "actor"))
                assertRejected("a different actor must not recover another cashier's offline sale") {
                    shop.checkoutOffline(cart, version, "40", designated, "other-actor")
                }
                assertEquals(1, shop.salesForTest().size)
                val queuedOffline = shop.queuedOfflineSales()
                assertEquals(1, queuedOffline.size)
                assertEquals(sale.id, queuedOffline.single().saleId)
                assertEquals(1, shop.stockSyncOutbox().count { it.operationId == sale.id })
                assertEquals(2L, shop.snapshot().products.single { it.id == product }.quantity)
                assertEquals(1L, shop.snapshot().offlineStockAllocations.getValue(product).remaining)
                assertTrue("The sold cart must close", shop.snapshot().carts.none { it.id == cart })
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    private suspend fun assertRejected(message: String, action: suspend () -> Unit) {
        val error = runCatching { action() }.exceptionOrNull()
        assertTrue("$message: expected rejection but the sale committed", error != null)
        assertFalse("$message: rejection must not be an assertion failure", error is AssertionError)
    }
}


