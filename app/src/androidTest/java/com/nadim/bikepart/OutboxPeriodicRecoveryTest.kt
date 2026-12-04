package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.nadim.bikepart.shop.ConfirmedCatalog
import com.nadim.bikepart.shop.StockSyncOutboxRow
import com.nadim.bikepart.sync.MovementUploadResult
import com.nadim.bikepart.sync.StockOutboxRemote
import dagger.hilt.android.testing.HiltAndroidTest
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

@HiltAndroidTest
class OutboxPeriodicRecoveryTest : HiltShopTest() {
    @Inject internal lateinit var scheduler: OutboxSyncScheduler

    @Test fun periodicWorkRecoversAnUnscheduledCommitWhileImmediateTriggersCoalesce() = runBlocking {
        shopSession.databaseName = "outbox-periodic-${UUID.randomUUID()}.db"
        val shop = repository.currentShop()
        val category = shop.snapshot().categories.first()
        val product = shop.createProduct("Brake pads", category.id, "", "2", "10")
        shop.applyConfirmedCatalog(
            ConfirmedCatalog.fromSnapshot(shop.snapshot(), 1),
            adoptPristineDataset = false,
        )

        val actor = TestShopSession.admin
        val uploaded = CompletableDeferred<String>()
        shopSession.outboxAccount.value = actor
        shopSession.stockOutboxRemote = object : StockOutboxRemote {
            override suspend fun readConfirmedOnlineSale(row: StockSyncOutboxRow) = error("Unexpected online checkout")
            override suspend fun uploadOfflineSale(row: StockSyncOutboxRow) = error("Unexpected offline sale")
            override suspend fun submitOfflineSaleForReview(row: StockSyncOutboxRow) = error("Unexpected review")

            override suspend fun uploadStockMovement(row: StockSyncOutboxRow): MovementUploadResult {
                uploaded.complete(row.operationId)
                return MovementUploadResult.Confirmed(3, 1)
            }
        }

        val manager = WorkManager.getInstance(ApplicationProvider.getApplicationContext<Context>())
        manager.cancelUniqueWork(OutboxSyncScheduler.IMMEDIATE).result.get()
        manager.cancelUniqueWork(OutboxSyncScheduler.RECONCILE).result.get()
        // A pending immediate request occupies the unique name but cannot run during this test.
        val delayed = OneTimeWorkRequestBuilder<OutboxSyncWorker>()
            .setInitialDelay(1, TimeUnit.DAYS)
            .build()
        manager.enqueueUniqueWork(OutboxSyncScheduler.IMMEDIATE, ExistingWorkPolicy.KEEP, delayed).result.get()

        // Persist the movement before the scheduler can observe its commit.
        shop.receiveStock("missed-delivery", product, "1", "4", actorUid = actor.uid)
        val observing = launch { scheduler.observe() }
        try {
            assertEquals("missed-delivery", withTimeout(30_000) { uploaded.await() })
            withTimeout(30_000) {
                while (shop.stockSyncOutbox().isNotEmpty()) delay(25)
            }
            val pendingImmediate = manager.getWorkInfosForUniqueWork(OutboxSyncScheduler.IMMEDIATE)
                .get().single { !it.state.isFinished }
            assertEquals(delayed.id, pendingImmediate.id)
            assertEquals(WorkInfo.State.ENQUEUED, pendingImmediate.state)
            assertEquals(3L, shop.snapshot().products.single().quantity)
        } finally {
            observing.cancelAndJoin()
            manager.cancelUniqueWork(OutboxSyncScheduler.IMMEDIATE).result.get()
            manager.cancelUniqueWork(OutboxSyncScheduler.RECONCILE).result.get()
        }
    }
}
