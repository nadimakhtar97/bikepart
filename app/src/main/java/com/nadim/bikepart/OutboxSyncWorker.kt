package com.nadim.bikepart

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.nadim.bikepart.shop.ShopReplaced
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

internal class OutboxSyncScheduler @Inject constructor(
    private val workManager: Provider<WorkManager>,
    private val repository: ShopRepository,
    private val session: ShopSession,
) {
    private val connected = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun enqueue() {
        workManager.get().enqueueUniqueWork(IMMEDIATE, ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<OutboxSyncWorker>().setConstraints(connected)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build())
    }

    suspend fun observe(): Unit = coroutineScope {
        workManager.get().enqueueUniquePeriodicWork(RECONCILE, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<OutboxSyncWorker>(15, TimeUnit.MINUTES).setConstraints(connected)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build())
        enqueue()
        launch {
            session.outboxActorChanges.distinctUntilChanged().filterNotNull().collect { enqueue() }
        }
        repository.currentShop()
        repository.activeShop.collectLatest { shop ->
            if (shop == null) return@collectLatest
            // Room emits committed changes. A new generation emits an initial snapshot, even if empty.
            coroutineScope {
                launch { shop.observeStockSyncOutbox().distinctUntilChanged().collect { enqueue() } }
                if (session.primaryCheckoutEnabled) launch {
                    shop.observePrimaryDrainWork().distinctUntilChanged().filter { (journal, requests) ->
                        journal.isNotEmpty() || requests.isNotEmpty()
                    }.collect { enqueue() }
                }
                launch { shop.observeLiveProductOutbox().filter { it.isNotEmpty() }.collect { enqueue() } }
                launch { shop.observeCustomerContactOutbox().filter { it.isNotEmpty() }.collect { enqueue() } }
                launch { shop.observePendingPhotoManifests().filter { it.isNotEmpty() }.collect { enqueue() } }
                if (session.managedPhotosEnabled) launch { shop.observeManagedPhotoPending().filter { it.isNotEmpty() }.collect { enqueue() } }
            }
        }
    }

    companion object {
        const val IMMEDIATE = "shop-outbox-sync"
        const val RECONCILE = "shop-outbox-sync-reconcile"
    }
}

@HiltWorker
internal class OutboxSyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted parameters: WorkerParameters,
    private val repository: ShopRepository,
    private val coordinator: OutboxSyncCoordinator,
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            if (coordinator.drain(repository.currentShop())) Result.retry() else Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: ShopReplaced) {
            Timber.d("step=drain outcome=retry reason=shop_changed")
            Result.retry()
        } catch (_: IOException) {
            Timber.d("step=drain outcome=retry reason=io")
            Result.retry()
        } catch (_: SQLiteException) {
            Timber.d("step=drain outcome=retry reason=database")
            Result.retry()
        } catch (failure: Exception) {
            Timber.w("step=drain outcome=failed reason=unknown")
            Result.failure()
        }
    }
}
