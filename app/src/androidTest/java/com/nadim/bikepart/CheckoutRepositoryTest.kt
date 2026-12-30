package com.nadim.bikepart

import com.nadim.bikepart.shop.ForeignCartCheckout
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.ShopReplaced
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@HiltAndroidTest
class CheckoutRepositoryTest : HiltShopTest() {

    @Test fun inactiveSharedRuntimeDoesNotFallBackToOldCheckoutOrStockWrites() = runBlocking {
        val local = openFixture()
        val cart = cartFor(local)
        val product = local.snapshot().products.single()
        shopSession.sharedCheckoutShop = true
        val shared = repository.currentShop()
        assertTrue(shared.primarySharedRuntime)
        assertNotSame(local, shared)
        for (online in listOf(false, true)) {
            shopSession.validated.value = online
            val rejected = runCatching { repository.routeCheckout(shared, cart.id, cart.editVersion,
                "10", TestShopSession.admin, com.nadim.bikepart.sync.ShopAccess.Status.Verified) { true } }
            assertEquals("authority-not-ready", (rejected.exceptionOrNull() as? com.nadim.bikepart.sync.PrimaryCheckoutFailure)?.reason)
        }
        assertTrue(runCatching { shared.receiveStock("arrival", product.id, "1", "1") }.isFailure)
        assertTrue(runCatching { shared.correctStock("count", product.id,
            com.nadim.bikepart.shop.CorrectionKind.PhysicalCount, "1", "Test count") }.isFailure)
        assertTrue(runCatching { shared.createProduct("Other", shared.snapshot().categories.first().id, "", "1", "10") }.isFailure)
        assertEquals(product.quantity, shared.snapshot().products.single().quantity)
        assertNull(shared.receipt(cart.id))
        assertEquals(cart.id, shared.snapshot().carts.single().id)
    }

    @Test fun restoreReopensTheActiveGenerationEvenForTheSameDataset() = runBlocking {
        val shop = openFixture()
        val cart = cartFor(shop)
        val initial = shop.snapshot()
        val capture = shop.captureLocalBackup()
        shop.checkoutNew(cart.id, cart.editVersion, "10")

        shop.validateLocalRestore(capture.file).use { staged -> shop.activateRestore(staged, confirmed = true) }

        val restored = withTimeout(10_000) { repository.activeShop.first { it != null && it !== shop } }!!
        assertNotSame(shop, restored)
        assertSame(restored, repository.currentShop())
        assertFalse(repository.isCurrent(shop))
        assertEquals(initial.datasetId, restored.snapshot().datasetId)
        assertEquals(cart.id, restored.snapshot().carts.single().id)
        assertNull(restored.receipt(cart.id))
        val stale = runCatching { repository.checkout(shop, cart.id, cart.editVersion, "10", actor) { true } }
        assertTrue(stale.exceptionOrNull() is ShopReplaced)
        // Portable archives preserve the old draft's origin, never the local
        // device identity that grants its checkout. A restored draft must not
        // silently become payable on a second phone.
        assertEquals(cart.originDeviceId, restored.snapshot().carts.single().originDeviceId)
        val foreign = runCatching { repository.checkout(restored, cart.id, cart.editVersion, "10", actor) { true } }
        assertTrue(foreign.exceptionOrNull() is ForeignCartCheckout)
        assertNull(restored.receipt(cart.id))
        assertEquals(initial.products.single().quantity, restored.snapshot().products.single().quantity)
        val newCartId = restored.createCart()
        restored.saveCart(newCartId, 0, "", mapOf(initial.products.single().id to "1"))
        val newCart = restored.snapshot().carts.single { it.id == newCartId }
        assertEquals(newCartId, repository.checkout(restored, newCartId, newCart.editVersion, "10", actor) { true }.cartId)
        assertEquals(initial.products.single().quantity - 1, restored.snapshot().products.single().quantity)
    }

    private suspend fun openFixture(): Shop {
        shopSession.databaseName = "checkout-${UUID.randomUUID()}.db"
        return repository.currentShop()
    }

    private suspend fun cartFor(shop: Shop, productTitle: String = "Brake pads"): com.nadim.bikepart.shop.Cart {
        val product = shop.createProduct(productTitle, shop.snapshot().categories.first().id, "", "2", "10")
        val cart = shop.createCart()
        shop.saveCart(cart, 0, "", mapOf(product to "1"))
        return shop.snapshot().carts.single { it.id == cart }
    }

    private companion object {
        const val actor = "test-admin"
    }
}
