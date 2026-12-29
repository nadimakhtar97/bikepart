package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.google.firebase.firestore.FirebaseFirestoreException
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopRole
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
    @Inject internal lateinit var coordinator: OutboxSyncCoordinator
    @Inject internal lateinit var scheduler: OutboxSyncScheduler

    @Test fun primaryModeDrainsOnlyVerifiedActorAndKeepsJournalUntilAcknowledged() = runBlocking {
        val initial = fixture()
        val product = product(initial, "Synthetic primary")
        ready(initial)
        val actor = TestShopSession.admin
        val (scope, device) = bindSyntheticPrimary(initial, ApplicationProvider.getApplicationContext(), shopSession.databaseName)
        shopSession.outboxAccount.value = actor
        shopSession.primaryCheckoutEnabled = true
        val shop = repository.currentShop()
        shopSession.liveMarkerOverride = com.nadim.bikepart.sync.LiveMarker(scope.liveEpoch, 0L)
        shop.receiveStockAsPrimary(scope, device, actor, UUID.randomUUID().toString(), product, "1", "4") { true }
        val exact = shop.pendingPrimaryLedger().single()
        var passes = 0
        shopSession.primaryCheckoutRunner = com.nadim.bikepart.sync.PrimaryCheckoutDrainRunner { actual, current ->
            assertEquals(shop, actual)
            assertTrue(current())
            passes++
            assertEquals(exact, actual.pendingPrimaryLedger().single())
            assertTrue(actual.acknowledgePrimaryLedger(scope, exact.authorityEpoch, exact.sequence, exact.operationId, exact.payloadSha256))
            com.nadim.bikepart.sync.PrimaryCheckoutDrain("primary", retry = false)
        }
        shopSession.serverMembership = { throw FirebaseFirestoreException("Offline", FirebaseFirestoreException.Code.UNAVAILABLE) }
        assertTrue(coordinator.drain(shop))
        assertEquals(0, passes)
        assertEquals(exact, shop.pendingPrimaryLedger().single())
        shopSession.serverMembership = { null }
        assertFalse(coordinator.drain(shop))
        assertEquals(0, passes)
        assertEquals(exact, shop.pendingPrimaryLedger().single())
        shopSession.serverMembership = { actor }
        assertFalse(coordinator.drain(shop))
        assertEquals(1, passes)
        assertTrue(shop.pendingPrimaryLedger().isEmpty())
        assertEquals(3L, shop.snapshot().products.single().quantity)
        assertEquals("primary", coordinator.primaryCheckoutStatus.value?.state)
    }

    @Test fun workerSchedulesDurableManagedPhotoAndSettlesWithoutViewModel(): Unit = runBlocking {
        val shop = fixture()
        val actor = TestShopSession.admin
        ready(shop)
        val scope = com.nadim.bikepart.sync.ManagedPhotoScope("demo-bikepart-permissions", "synthetic-shop", shop.datasetId(), UUID.randomUUID().toString())
        assertTrue(shop.enableManagedPhotoMode(scope, actor) { true })
        val bitmap = android.graphics.Bitmap.createBitmap(32, 16, android.graphics.Bitmap.Config.ARGB_8888)
        val source = try {
            bitmap.eraseColor(android.graphics.Color.BLUE)
            java.io.ByteArrayOutputStream().use { out -> bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out); out.toByteArray() }
        } finally { bitmap.recycle() }
        val product = shop.createProduct("Queued photo", shop.snapshot().categories.first().id, "", "0", "10",
            photo = com.nadim.bikepart.shop.PhotoChange.Import { source.inputStream() }, photoActorUid = actor.uid)
        val operation = shop.managedPendingPhotos(scope, actor).single()
        val published = CompletableDeferred<Unit>()
        var head: JSONObject? = null
        val submissions = mutableListOf<String>()
        val transport = com.nadim.bikepart.sync.ManagedPhotoTransport { method, data ->
            when (method) {
                "Mode" -> JSONObject().put("mode", "managed")
                "ReadChanges" -> {
                    val after = data.getLong("afterRevision")
                    val revision = if (head == null) 0L else 1L
                    JSONObject().put("targetRevision", revision).put("throughRevision", revision)
                        .put("changes", org.json.JSONArray().apply {
                            if (after < revision) put(JSONObject().put("revision", 1).put("productId", product).put("head", head))
                        })
                }
                "Upload" -> { submissions += data.getString("operationId"); JSONObject().put("reference", data.getJSONObject("reference")) }
                "Publish" -> {
                    head = JSONObject().put("productId", product).put("operationId", data.getString("operationId"))
                        .put("revision", 1).put("photos", data.getJSONArray("photos"))
                    published.complete(Unit)
                    JSONObject().put("status", "applied").put("revision", 1)
                }
                "ReadHead" -> head
                else -> error("Unexpected managed photo request: $method")
            }
        }
        shopSession.managedPhotosEnabled = true
        shopSession.managedPhotoFactory = { dataset, member, current ->
            if (dataset == scope.datasetId && member == actor && current()) com.nadim.bikepart.sync.ManagedPhotoSync(scope,
                com.nadim.bikepart.sync.ManagedPhotoClient(scope, transport)) else null
        }
        val manager = WorkManager.getInstance(ApplicationProvider.getApplicationContext<Context>())
        manager.cancelUniqueWork(OutboxSyncScheduler.IMMEDIATE).result.get()
        manager.cancelUniqueWork(OutboxSyncScheduler.RECONCILE).result.get()
        val observing = launch { scheduler.observe() }
        try {
            // Membership is verified by the worker; no ViewModel or photo UI needed.
            shopSession.outboxAccount.value = actor
            withTimeout(30_000) { published.await(); while (shop.managedPendingPhotos(scope, actor).isNotEmpty()) delay(25) }
            assertEquals(listOf(operation.uploadId(operation.references.single())), submissions)
            assertEquals(operation.references, shop.managedAcceptedPhotos(scope).single().photos)
            assertTrue(shop.photoSyncRows(scope.datasetId).isEmpty())
        } finally {
            observing.cancelAndJoin()
            manager.cancelUniqueWork(OutboxSyncScheduler.IMMEDIATE).result.get()
            manager.cancelUniqueWork(OutboxSyncScheduler.RECONCILE).result.get()
        }
    }

    private suspend fun fixture(): Shop {
        shopSession.databaseName = "outbox-worker-${UUID.randomUUID()}.db"
        return repository.currentShop()
    }

    private suspend fun product(shop: Shop, title: String) =
        shop.createProduct(title, shop.snapshot().categories.first().id, "", "2", "10")

    private suspend fun ready(shop: Shop) {
        seedLiveBaseline(ApplicationProvider.getApplicationContext(), shopSession.databaseName, shop.snapshot().datasetId)
    }

}
