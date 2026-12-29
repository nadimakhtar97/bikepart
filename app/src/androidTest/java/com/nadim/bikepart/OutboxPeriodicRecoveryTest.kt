package com.nadim.bikepart

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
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
        val initial = repository.currentShop()
        val category = initial.snapshot().categories.first()
        val product = initial.createProduct("Brake pads", category.id, "", "2", "10")
        seedLiveBaseline(ApplicationProvider.getApplicationContext(), shopSession.databaseName, initial.snapshot().datasetId)

        val actor = TestShopSession.admin
        val uploaded = CompletableDeferred<String>()
        shopSession.outboxAccount.value = actor
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (scope, signer) = bindSyntheticPrimary(initial, context, shopSession.databaseName)
        shopSession.primaryCheckoutEnabled = true
        val shop = repository.currentShop()
        shopSession.liveMarkerOverride = com.nadim.bikepart.sync.LiveMarker(scope.liveEpoch, 0L)
        shopSession.primaryCheckoutRunner = com.nadim.bikepart.sync.PrimaryCheckoutDrainRunner { actual, current ->
            assertEquals(true, current())
            actual.pendingPrimaryLedger().firstOrNull()?.let { row ->
                assertEquals(true, actual.acknowledgePrimaryLedger(scope, row.authorityEpoch, row.sequence, row.operationId, row.payloadSha256))
                uploaded.complete(row.operationId)
            }
            com.nadim.bikepart.sync.PrimaryCheckoutDrain("primary")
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
        val operation = UUID.randomUUID().toString()
        shop.receiveStockAsPrimary(scope, signer, actor, operation, product, "1", "4") { true }
        val observing = launch { scheduler.observe() }
        try {
            assertEquals(operation, withTimeout(30_000) { uploaded.await() })
            withTimeout(30_000) {
                while (shop.pendingPrimaryLedger().isNotEmpty()) delay(25)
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
