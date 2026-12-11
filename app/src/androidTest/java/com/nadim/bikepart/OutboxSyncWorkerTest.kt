package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.google.firebase.firestore.FirebaseFirestoreException
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.StockSyncOutboxRow
import com.nadim.bikepart.shop.ConfirmedCatalog
import com.nadim.bikepart.sync.MovementUploadResult
import com.nadim.bikepart.sync.OfflineCheckoutDevice
import com.nadim.bikepart.sync.SaleUploadResult
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.sync.StockOutboxRemote
import com.nadim.bikepart.sync.canResumeAfterStockGrant
import dagger.hilt.android.testing.HiltAndroidTest
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@HiltAndroidTest
class OutboxSyncWorkerTest : HiltShopTest() {
    private val checkoutDevice = OfflineCheckoutDevice("e".repeat(64))
    @Inject internal lateinit var coordinator: OutboxSyncCoordinator
    @Inject internal lateinit var scheduler: OutboxSyncScheduler

    @Test fun unavailableMembershipLeavesTheCommittedMovementReadyForRetry() = runBlocking {
        val shop = fixture()
        val product = product(shop, "Brake pads")
        ready(shop)
        shop.receiveStock("delivery", product, "1", "4", actorUid = TestShopSession.admin.uid)
        shopSession.outboxAccount.value = TestShopSession.admin
        shopSession.serverMembership = { throw FirebaseFirestoreException("Offline", FirebaseFirestoreException.Code.UNAVAILABLE) }
        val uploaded = mutableListOf<String>()
        shopSession.stockOutboxRemote = movementRemote { uploaded += it.operationId; MovementUploadResult.Confirmed(3, 1) }

        assertTrue(coordinator.drain(shop))
        assertEquals(emptyList<String>(), uploaded)
        assertEquals(listOf("delivery"), shop.stockSyncOutbox().map { it.operationId })

        shopSession.serverMembership = { TestShopSession.admin }
        assertFalse(coordinator.drain(shop))
        assertEquals(listOf("delivery"), uploaded)
        assertTrue(shop.stockSyncOutbox().isEmpty())
        assertEquals(3L, shop.snapshot().products.single().quantity)
    }

    @Test fun catalogMembershipFailureRetriesAndOnlyConfirmedRevocationRecordsConflict() = runBlocking {
        val shop = fixture()
        ready(shop)
        val actor = TestShopSession.admin
        shop.writeCatalog(actor.uid) { createLocation("Counter") }
        shop.writeCatalog("another-admin") { createLocation("Back room") }
        val queued = shop.catalogMutations()
        shopSession.outboxAccount.value = actor
        shopSession.serverMembership = {
            throw FirebaseFirestoreException("Offline", FirebaseFirestoreException.Code.UNAVAILABLE)
        }

        assertTrue(coordinator.drain(shop))
        assertEquals(queued, shop.catalogMutations())

        shopSession.serverMembership = { null }
        assertFalse(coordinator.drain(shop))
        assertEquals(listOf("permission-revoked", null), shop.catalogMutations().map { it.conflict })
        assertEquals(queued.map { it.operationId }, shop.catalogMutations().map { it.operationId })
    }

    @Test fun restoredGrantsResumeOnlyTheOriginalActorsRevokedWrites() = runBlocking {
        val shop = fixture()
        val actor = TestShopSession.admin
        val other = "another-admin"
        val product = product(shop, "Brake pads")
        val otherProduct = product(shop, "Cable")
        val terminalProduct = product(shop, "Lever")
        val allocatedProduct = product(shop, "Chain")
        ready(shop)
        shop.receiveStock("actor-delivery", product, "1", "4", actorUid = actor.uid)
        shop.receiveStock("other-delivery", otherProduct, "1", "4", actorUid = other)
        shop.receiveStock("terminal-delivery", terminalProduct, "1", "4", actorUid = actor.uid)
        shop.installOfflineAllocation(checkoutDevice.designationId, mapOf(allocatedProduct to 1L))
        val cart = shop.createCart()
        shop.saveCart(cart, 0, "", mapOf(allocatedProduct to "1"))
        val reviewed = shop.checkoutOffline(cart, 1, "10", checkoutDevice, actor.uid)
        shop.markStockSyncConflict("actor-delivery", "permission-revoked", -1)
        shop.markStockSyncConflict("other-delivery", "permission-revoked", -1)
        shop.markStockSyncConflict("terminal-delivery", "stock-conflict", -1)
        shop.markStockSyncConflict(reviewed.id, "awaiting-admin-review", -1)
        shop.writeCatalog(actor.uid) { createLocation("Counter") }
        shop.writeCatalog(other) { createLocation("Back room") }
        shop.writeCatalog(actor.uid) { createLocation("Display case") }
        val (ownEdit, otherEdit, terminalEdit) = shop.catalogMutations()
        shop.markCatalogMutationConflicts(mapOf(
            ownEdit.operationId to "permission-revoked",
            otherEdit.operationId to "permission-revoked",
            terminalEdit.operationId to "permission-denied",
        )) { true }

        val uploaded = mutableListOf<String>()
        shopSession.outboxAccount.value = actor
        shopSession.stockOutboxRemote = movementRemote { row ->
            uploaded += row.operationId
            MovementUploadResult.Confirmed(3, 1)
        }
        shopSession.serverMembership = { null }
        assertFalse(coordinator.drain(shop))
        assertTrue(uploaded.isEmpty())

        shopSession.serverMembership = { actor }
        assertFalse(coordinator.drain(shop))
        assertEquals(listOf("actor-delivery"), uploaded)
        assertEquals(mapOf(
            "other-delivery" to "permission-revoked",
            "terminal-delivery" to "stock-conflict",
            reviewed.id to "awaiting-admin-review",
        ), shop.stockSyncOutbox().associate { it.operationId to it.conflict })
        assertEquals(mapOf(
            ownEdit.operationId to null,
            otherEdit.operationId to "permission-revoked",
            terminalEdit.operationId to "permission-denied",
        ), shop.catalogMutations().associate { it.operationId to it.conflict })
    }

    @Test fun workerSchedulesCommittedStockAndSettlesItWithoutAViewModel() = runBlocking {
        val shop = fixture()
        val product = product(shop, "Brake pads")
        ready(shop)
        val manager = WorkManager.getInstance(ApplicationProvider.getApplicationContext<Context>())
        val uploaded = CompletableDeferred<String>()
        shopSession.stockOutboxRemote = movementRemote {
            uploaded.complete(it.operationId)
            MovementUploadResult.Confirmed(3, 1)
        }
        manager.cancelUniqueWork(OutboxSyncScheduler.IMMEDIATE).result.get()
        manager.cancelUniqueWork(OutboxSyncScheduler.RECONCILE).result.get()
        val observing = launch { scheduler.observe() }
        try {
            shop.receiveStock("worker-delivery", product, "1", "4", actorUid = TestShopSession.admin.uid)
            shopSession.outboxAccount.value = TestShopSession.admin
            assertEquals("worker-delivery", withTimeout(30_000) { uploaded.await() })
            withTimeout(30_000) {
                while (shop.stockSyncOutbox().isNotEmpty()) delay(25)
            }
            val reconciliation = manager.getWorkInfosForUniqueWork(OutboxSyncScheduler.RECONCILE).get()
                .single { !it.state.isFinished }
            assertEquals(NetworkType.CONNECTED, reconciliation.constraints.requiredNetworkType)
            assertTrue(manager.getWorkInfosForUniqueWork(OutboxSyncScheduler.IMMEDIATE).get().any {
                it.constraints.requiredNetworkType == NetworkType.CONNECTED &&
                    it.state in setOf(WorkInfo.State.RUNNING, WorkInfo.State.SUCCEEDED, WorkInfo.State.ENQUEUED)
            })
        } finally {
            observing.cancelAndJoin()
            manager.cancelUniqueWork(OutboxSyncScheduler.IMMEDIATE).result.get()
            manager.cancelUniqueWork(OutboxSyncScheduler.RECONCILE).result.get()
        }
    }

    @Test fun foregroundAndWorkerSerializeAgainstTheSameCommittedOperation() = runBlocking {
        val shop = fixture()
        val product = product(shop, "Brake pads")
        ready(shop)
        shop.receiveStock("once", product, "1", "4", actorUid = TestShopSession.admin.uid)
        shopSession.outboxAccount.value = TestShopSession.admin
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val submitted = mutableListOf<String>()
        shopSession.stockOutboxRemote = movementRemote {
            submitted += it.operationId
            started.complete(Unit)
            release.await()
            MovementUploadResult.Confirmed(3, 1)
        }

        val foreground = async { coordinator.drain(shop) }
        started.await()
        val worker = async(start = CoroutineStart.UNDISPATCHED) { coordinator.drain(repository.currentShop()) }
        release.complete(Unit)
        assertFalse(foreground.await())
        assertFalse(worker.await())
        assertEquals(listOf("once"), submitted)
        assertTrue(shop.stockSyncOutbox().isEmpty())
    }

    @Test fun aChangedAccountCannotApplyAnInFlightReplyOrDrainThePreviousActorsRows() = runBlocking {
        val shop = fixture()
        val product = product(shop, "Brake pads")
        val unrelated = product(shop, "Cable")
        ready(shop)
        val admin = TestShopSession.admin
        val other = ShopMembership("other-admin", ShopRole.Admin, emptySet())
        shop.receiveStock("old", product, "1", "4", actorUid = admin.uid)
        shop.receiveStock("blocked", product, "1", "4", actorUid = other.uid)
        shop.receiveStock("independent", unrelated, "1", "4", actorUid = other.uid)
        shopSession.outboxAccount.value = admin
        val uploaded = mutableListOf<String>()
        shopSession.stockOutboxRemote = movementRemote {
            uploaded += it.operationId
            if (it.operationId == "old") shopSession.outboxAccount.value = null
            MovementUploadResult.Confirmed(3, 1)
        }

        assertFalse(coordinator.drain(shop))
        assertFalse(coordinator.drain(shop))
        assertEquals(listOf("old"), uploaded)
        assertEquals(3, shop.stockSyncOutbox().size)

        shopSession.outboxAccount.value = other
        assertFalse(coordinator.drain(shop))
        assertEquals(listOf("old", "independent"), uploaded)
        assertEquals(listOf("old", "blocked"), shop.stockSyncOutbox().map { it.operationId })
    }

    @Test fun revokedOfflineSaleRetriesReviewWhileOtherRevokedChangesBecomeConflicts() = runBlocking {
        val shop = fixture()
        val product = product(shop, "Brake pads")
        val unrelated = product(shop, "Cable")
        ready(shop)
        val actor = TestShopSession.admin
        shop.installOfflineAllocation(checkoutDevice.designationId, mapOf(product to 1L))
        val cart = shop.createCart()
        shop.saveCart(cart, 0, "", mapOf(product to "1"))
        val sale = shop.checkoutOffline(cart, 1, "10", checkoutDevice, actor.uid)
        shop.markStockSyncConflict(sale.id, "permission-revoked", -1)
        shop.receiveStock("revoked-delivery", unrelated, "1", "4", actorUid = actor.uid)
        shopSession.outboxAccount.value = actor
        shopSession.serverMembership = { null }
        val reviews = mutableListOf<String>()
        shopSession.stockOutboxRemote = movementRemote(review = {
            reviews += it.operationId
            if (reviews.size == 1) throw FirebaseFirestoreException("Offline", FirebaseFirestoreException.Code.UNAVAILABLE)
            true
        }) { error("Revoked stock must not upload") }

        assertTrue(coordinator.drain(shop))
        assertEquals(setOf("permission-revoked"), shop.stockSyncOutbox().map { it.conflict }.toSet())
        assertFalse(coordinator.drain(shop))
        assertEquals(listOf(sale.id, sale.id), reviews)
        assertEquals("awaiting-admin-review", shop.stockSyncOutbox().first().conflict)
        assertEquals(sale, shop.receipt(sale.cartId))
    }

    @Test fun revokedWritePausesWithoutLosingLocalSaleOrPrivateData() = runBlocking {
        val shop = fixture()
        val saleProduct = product(shop, "Brake pads")
        val arrivalProduct = product(shop, "Cable")
        ready(shop)
        val actor = TestShopSession.admin
        shop.installOfflineAllocation(checkoutDevice.designationId, mapOf(saleProduct to 1L))
        val cart = shop.createCart()
        shop.saveCart(cart, 0, "", mapOf(saleProduct to "1"))
        val sale = shop.checkoutOffline(cart, 1, "10", checkoutDevice, actor.uid)
        shop.receiveStock("revoked-arrival", arrivalProduct, "1", "4", actorUid = actor.uid)
        val queuedSale = shop.stockSyncOutbox().single { it.operationId == sale.id }
        assertEquals(sale, shop.receipt(sale.cartId))

        shopSession.outboxAccount.value = actor
        shopSession.serverMembership = { null }
        var revoked = true
        val reviews = mutableListOf<String>()
        val movementUploads = mutableListOf<String>()
        shopSession.stockOutboxRemote = movementRemote(
            review = { row ->
                reviews += row.operationId
                true
            },
        ) { row ->
            check(!revoked) { "Revoked stock must not upload" }
            movementUploads += row.operationId
            MovementUploadResult.Confirmed(1, 1)
        }

        assertFalse(coordinator.drain(shop))
        assertEquals(listOf(sale.id), reviews)
        assertTrue(movementUploads.isEmpty())
        assertEquals(sale, shop.receipt(sale.cartId))
        val reviewed = shop.stockSyncOutbox().single { it.operationId == sale.id }
        assertEquals("awaiting-admin-review", reviewed.conflict)
        assertEquals(queuedSale.operationId, reviewed.operationId)
        assertEquals(queuedSale.productId, reviewed.productId)
        assertEquals(queuedSale.actorUid, reviewed.actorUid)
        assertEquals(queuedSale.datasetId, reviewed.datasetId)
        assertEquals(queuedSale.kind, reviewed.kind)
        assertEquals(queuedSale.payload, reviewed.payload)
        assertEquals(queuedSale.revision, reviewed.revision)
        val payload = JSONObject(reviewed.payload)
        assertEquals(sale.id, payload.getString("saleId"))
        assertEquals(sale.cartId, payload.getString("cartId"))
        assertEquals(sale.lines.size, payload.getJSONArray("lines").length())
        assertEquals("permission-revoked",
            shop.stockSyncOutbox().single { it.operationId == "revoked-arrival" }.conflict)

        assertFalse(coordinator.drain(shop))
        assertFalse(coordinator.drain(shop))
        assertEquals(listOf(sale.id), reviews)
        assertTrue(movementUploads.isEmpty())
        assertEquals(sale, shop.receipt(sale.cartId))

        shopSession.serverMembership = { actor }
        val resumable = shop.stockSyncOutbox().single { it.operationId == "revoked-arrival" }
        assertTrue(resumable.canResumeAfterStockGrant(actor))
        assertFalse(shop.stockSyncOutbox().single { it.operationId == sale.id }
            .canResumeAfterStockGrant(actor))
        revoked = false
        assertFalse(coordinator.drain(shop))
        assertEquals(listOf("revoked-arrival"), movementUploads)
        assertEquals(listOf(sale.id), reviews)
        val retainedSale = shop.stockSyncOutbox().single()
        assertEquals(sale.id, retainedSale.operationId)
        assertEquals("awaiting-admin-review", retainedSale.conflict)
        assertEquals(queuedSale.payload, retainedSale.payload)
        assertEquals(sale, shop.receipt(sale.cartId))
    }

    @Test fun unresolvedOnlineAttemptBlocksRemovedAndCurrentCartProductsUntilAConfirmedReceipt() = runBlocking {
        val shop = fixture()
        val removed = product(shop, "Brake pads")
        val current = product(shop, "Cable")
        val independent = product(shop, "Lever")
        ready(shop)
        val actor = TestShopSession.admin
        val cart = shop.createCart()
        shop.saveCart(cart, 0, "", mapOf(removed to "1", current to "1"))
        shop.prepareOnlineCheckout(cart, 1, "20", actor.uid)
        shop.saveCart(cart, 1, "", mapOf(current to "1"))
        val attempt = shop.prepareOnlineCheckout(cart, 2, "10", actor.uid)
        shop.receiveStock("on-removed", removed, "1", "4", actorUid = actor.uid)
        shop.receiveStock("on-current", current, "1", "4", actorUid = actor.uid)
        shop.receiveStock("independent", independent, "1", "4", actorUid = actor.uid)
        shopSession.outboxAccount.value = actor
        val uploaded = mutableListOf<String>()
        var receipt: SaleUploadResult.Confirmed? = null
        shopSession.stockOutboxRemote = movementRemote(confirmedOnline = { receipt }) {
            uploaded += it.operationId
            MovementUploadResult.Confirmed(if (it.productId == current) 2 else 3, 2)
        }

        assertFalse(coordinator.drain(shop))
        assertNull(shop.receipt(cart))
        assertEquals(listOf("independent"), uploaded)
        receipt = SaleUploadResult.Confirmed(mapOf(current to mapOf(
            "quantity" to 1L, "beforeBalance" to 2L, "resultBalance" to 1L, "resultRevision" to 1L,
        )), attempt.payload)
        assertFalse(coordinator.drain(shop))
        assertEquals(attempt.operationId, shop.observeCheckoutReceipt(cart, actor.uid, checkoutDevice.designationId).first()?.id)
        assertEquals(listOf("independent", "on-removed", "on-current"), uploaded)
        assertTrue(shop.stockSyncOutbox().isEmpty())
    }

    private suspend fun fixture(): Shop {
        shopSession.databaseName = "outbox-worker-${UUID.randomUUID()}.db"
        return repository.currentShop()
    }

    private suspend fun product(shop: Shop, title: String) =
        shop.createProduct(title, shop.snapshot().categories.first().id, "", "2", "10")

    private suspend fun ready(shop: Shop) {
        shop.applyConfirmedCatalog(ConfirmedCatalog.fromSnapshot(shop.snapshot(), 1), adoptPristineDataset = false)
    }

    private fun movementRemote(
        confirmedOnline: suspend (StockSyncOutboxRow) -> SaleUploadResult.Confirmed? = { error("Unexpected online checkout") },
        review: suspend (StockSyncOutboxRow) -> Boolean = { error("Unexpected review") },
        submit: suspend (StockSyncOutboxRow) -> MovementUploadResult,
    ) = object : StockOutboxRemote {
            override suspend fun readConfirmedOnlineSale(row: StockSyncOutboxRow) = confirmedOnline(row)
            override suspend fun uploadOfflineSale(row: StockSyncOutboxRow) = error("Unexpected offline checkout")
            override suspend fun submitOfflineSaleForReview(row: StockSyncOutboxRow) = review(row)
            override suspend fun uploadStockMovement(row: StockSyncOutboxRow) = submit(row)
        }
}
