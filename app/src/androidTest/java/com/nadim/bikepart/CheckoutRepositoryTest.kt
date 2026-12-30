package com.nadim.bikepart

import com.nadim.bikepart.shop.ForeignCartCheckout
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.ShopReplaced
import com.nadim.bikepart.sync.OfflineCheckoutDevice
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
    @Inject internal lateinit var offlineDevice: OfflineCheckoutDevice

    @Test fun inactiveSharedRuntimeDoesNotFallBackToOldCheckoutOrStockWrites() = runBlocking {
        val local = openFixture()
        val cart = cartFor(local)
        val product = local.snapshot().products.single()
        shopSession.sharedCheckoutShop = true
        val shared = repository.currentShop()
        assertTrue(shared.primarySharedRuntime)
        assertNotSame(local, shared)
        var oldSubmissions = 0
        shopSession.checkout = OnlineCheckout { _, _, _, _, _, _ ->
            oldSubmissions++
            error("Legacy checkout must never be called")
        }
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
        assertEquals(0, oldSubmissions)
        assertEquals(product.quantity, shared.snapshot().products.single().quantity)
        assertNull(shared.receipt(cart.id))
        assertEquals(cart.id, shared.snapshot().carts.single().id)
    }

    @Test fun validatedCheckoutKeepsOnlineRecoveryAfterConnectivityLoss() = runBlocking {
        val shop = openFixture()
        val cart = cartFor(shop)
        shopSession.validated.value = true
        var submissions = 0
        shopSession.checkout = OnlineCheckout { active, id, version, cash, actor, _ ->
            submissions++
            if (submissions == 1) {
                active.prepareOnlineCheckout(id, version, cash, actor)
                shopSession.validated.value = false
                throw IOException("Connection lost during checkout")
            }
            active.acknowledgeStockSync(id)
            CheckoutCompletion(active.checkoutNew(id, version, cash), freshlyCommitted = true)
        }

        val failed = runCatching { repository.checkout(shop, cart.id, cart.editVersion, "10", actor) { true } }
        assertTrue(failed.exceptionOrNull() is IOException)
        assertEquals(1, submissions)
        assertNull(shop.receipt(cart.id))
        assertEquals(cart.id, shop.stockSyncOutbox().single().operationId)

        val offlineAttempt = runCatching { repository.checkout(shop, cart.id, cart.editVersion, "10", actor) { true } }
        assertTrue(offlineAttempt.isFailure)
        assertEquals(1, submissions)
        assertNull(shop.receipt(cart.id))

        shopSession.validated.value = true
        val completion = repository.checkoutCompletion(shop, cart.id, cart.editVersion, "10", actor) { true }
        assertEquals(2, submissions)
        assertEquals(completion.sale, shop.receipt(cart.id))
        assertFalse("An existing submitted attempt is not eligible for automatic WhatsApp", completion.freshlyCommitted)
        assertTrue(shop.stockSyncOutbox().isEmpty())
    }

    @Test fun backgroundConfirmationRecoversOnlyTheLocallyAttemptedReceiptForItsCashier() = runBlocking {
        val shop = openFixture()
        val historical = cartFor(shop, productTitle = "Oil filter")
        shop.checkoutNew(historical.id, historical.editVersion, "10")
        val cart = cartFor(shop)
        val attempt = shop.prepareOnlineCheckout(cart.id, cart.editVersion, "10", actor)
        val productId = cart.lines.single().productId
        val settledLines = mapOf(productId to mapOf("beforeBalance" to 2L, "resultBalance" to 1L, "resultRevision" to 1L))
        val cashier = ShopMembership(actor, ShopRole.Owner, setOf(ShopPermission.Checkout))
        assertNull(shop.observeCheckoutReceipt(cart.id, actor, offlineDevice.designationId).first())
        assertFalse(shop.applyConfirmedSale(attempt.datasetId, attempt.payload, settledLines,
            settleStock = true, acknowledgeQueuedSale = true, confirmedActorUid = "another-account"))
        assertEquals(cart.id, shop.snapshot().carts.single().id)
        assertTrue(shop.applyConfirmedSale(attempt.datasetId, attempt.payload, settledLines,
            settleStock = true, acknowledgeQueuedSale = true, confirmedActorUid = actor))
        assertEquals(0, shop.snapshot().carts.size)
        assertTrue(shop.stockSyncOutbox().isEmpty())
        val receipt = shop.observeCheckoutReceipt(cart.id, actor, offlineDevice.designationId).first()
        assertEquals(cart.id, receipt?.cartId)
        assertNull(shop.observeCheckoutReceipt(cart.id, "another-account", offlineDevice.designationId).first())
        assertNull(shop.observeCheckoutReceipt(historical.id, actor, offlineDevice.designationId).first())
        assertNull(shop.observeHistoricalReceipt(cashier, cart.id).first())
        val capture = shop.captureLocalBackup()
        shop.validateLocalRestore(capture.file).use { staged -> shop.activateRestore(staged, confirmed = true) }
        val restored = withTimeout(10_000) { repository.activeShop.first { it != null && it !== shop } }!!
        assertEquals(receipt, restored.receipt(cart.id))
        assertNull(restored.observeCheckoutReceipt(cart.id, actor, offlineDevice.designationId).first())
    }

    @Test fun unvalidatedCheckoutUsesThePhonesOfflineStockAllocation() = runBlocking {
        val shop = openFixture()
        val cart = cartFor(shop)
        val productId = cart.lines.single().productId
        val designation = offlineDevice.designationId
        shop.applyConfirmedStock(shop.snapshot().datasetId, productId, 2, 1, "allocation",
            allocationDesignationId = designation, allocatedQuantity = 1)

        shopSession.checkout = OnlineCheckout { _, _, _, _, _, _ -> error("Unvalidated checkout contacted the server") }
        shopSession.validated.value = false

        val completed = repository.checkoutCompletion(shop, cart.id, cart.editVersion, "10", actor) { true }
        val receipt = completed.sale
        assertTrue("Fresh offline checkout can offer a consented receipt", completed.freshlyCommitted)
        assertEquals(cart.id, receipt.cartId)
        assertEquals(1L, shop.snapshot().products.single { it.id == productId }.quantity)
        assertEquals(0L, shop.snapshot().offlineStockAllocations.getValue(productId).remaining)
        assertEquals(actor, shop.stockSyncOutbox().single().actorUid)
        val cashier = ShopMembership(actor, ShopRole.Owner, emptySet())
        assertNull(shop.observeHistoricalReceipt(cashier, cart.id).first())
        assertEquals(receipt, shop.observeCheckoutReceipt(cart.id, actor, designation).first())
        assertNull(shop.observeCheckoutReceipt(cart.id, "another-account", designation).first())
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
