package com.nadim.bikepart

import android.accounts.Account
import android.app.Application
import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.BackoffPolicy
import androidx.work.Configuration
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.nadim.bikepart.shop.ActivePhoneState
import com.nadim.bikepart.shop.DriveTransportFactory
import com.nadim.bikepart.shop.Shop
import com.nadim.bikepart.shop.ShopReplaced
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import timber.log.Timber
import timber.log.Timber.DebugTree
import timber.log.Timber.Forest.plant
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Provider
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Durable attempts are hints: the business revision is always the source of truth. */
internal class AutomaticBackup @Inject constructor(private val workManager: Provider<WorkManager>) {
    companion object {
        const val WORK = "shop-automatic-backup"
    }

    fun workInfos() = workManager.get().getWorkInfosByTagFlow(BackupWorker::class.java.name)
    fun request(allowMobileData: Boolean) = OneTimeWorkRequestBuilder<BackupWorker>()
        .setInitialDelay(20, TimeUnit.SECONDS)
        .setConstraints(constraints(allowMobileData))
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()

    private fun constraints(mobile: Boolean) = Constraints.Builder()
        .setRequiredNetworkType(if (mobile) NetworkType.CONNECTED else NetworkType.UNMETERED).build()

    suspend fun reconcile(shop: Shop, policyChanged: Boolean = false) {
        val status = shop.driveBackup.status()
        if (status.target == null) return
        if (status.phoneState == ActivePhoneState.Retired || status.phoneState == ActivePhoneState.Mismatch || status.takeoverPending) return
        val manager = workManager.get()
        // Periodic reconciliation closes the commit/enqueue and worker-completion races.
        manager.enqueueUniquePeriodicWork("$WORK-reconcile", ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<BackupWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints(status.allowMobileData)).build())
        if (status.pending || status.coveredRevision != shop.snapshot().revision) {
            manager.enqueueUniqueWork(WORK, if (policyChanged) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                request(status.allowMobileData))
        }
    }
}

@HiltAndroidApp
class ShopApplication : Application(), Configuration.Provider {
    @Inject lateinit var workerFactory: HiltWorkerFactory
    @Inject internal lateinit var shopRepository: ShopRepository
    @Inject internal lateinit var automaticBackup: AutomaticBackup
    @Inject internal lateinit var outboxSync: OutboxSyncScheduler

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(workerFactory).build()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) {
            plant(object : DebugTree() {
                override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                    super.log(priority, "${TAG}${tag}", message, t)
                }

                override fun createStackElementTag(element: StackTraceElement): String? {
                    return String.format(
                        "%s:%s:%s",
                        element.methodName,
                        element.lineNumber,
                        super.createStackElementTag(element)
                    )
                }
            })
        }
        scope.launch {
            while (isActive) {
                try {
                    outboxSync.observe()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: ShopReplaced) {
                    // The next iteration observes the replacement generation.
                } catch (failure: Exception) {
                    Timber.w("Outbox scheduling failed (%s)", failure.javaClass.simpleName)
                    delay(30_000)
                }
            }
        }
        scope.launch {
            // A scheduling/storage failure must never prevent opening the sales UI.
            while (isActive) {
                try {
                    shopRepository.currentShop()
                    shopRepository.activeShop.collectLatest { shop ->
                        if (shop == null) return@collectLatest
                        try {
                            shop.snapshots.map { it.revision }.distinctUntilChanged().collect {
                                try { automaticBackup.reconcile(shop) }
                                catch (cancelled: CancellationException) { throw cancelled }
                                catch (failure: Exception) {
                                    if (BuildConfig.BUILD_TYPE == "debug") Timber.tag("BikePartBackup").w("at=ShopApplication.onCreate step=backup_schedule outcome=failed reason=unknown")
                                }
                            }
                        } catch (_: ShopReplaced) { /* Await the new generation. */ }
                    }
                } catch (_: ShopReplaced) { /* Reopen the newly activated root immediately. */ }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) {
                    if (BuildConfig.BUILD_TYPE == "debug") Timber.tag("BikePartBackup").d("at=ShopApplication.onCreate step=backup_observer outcome=retry reason=unknown")
                    delay(30_000)
                }
            }
        }
    }

    companion object {
        const val TAG = "BP - "
    }
}

@HiltWorker
internal class BackupWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted parameters: WorkerParameters,
    private val shopRepository: ShopRepository,
    private val driveTransport: DriveTransportFactory,
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        var opened: Shop? = null
        try {
            val shop = shopRepository.currentShop().also { opened = it }
            val status = shop.driveBackup.status()
            val target = status.target ?: return@withContext Result.success()
            if (status.phoneState == ActivePhoneState.Retired || status.phoneState == ActivePhoneState.Mismatch || status.takeoverPending) return@withContext Result.success()
            if (!status.pending && status.coveredRevision == shop.snapshot().revision) return@withContext Result.success()
            // Recheck saved policy even when an older request was eligible on mobile data.
            val network = applicationContext.getSystemService(android.net.ConnectivityManager::class.java)
            val capabilities = network.getNetworkCapabilities(network.activeNetwork)
            if (!status.allowMobileData && (network.isActiveNetworkMetered ||
                capabilities?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) != true)) return@withContext Result.retry()
            if (BuildConfig.BUILD_TYPE == "debug") Timber.tag("BikePartBackup").d("at=BackupWorker.doWork step=drive outcome=started")
            val request = AuthorizationRequest.builder().setAccount(Account(target.account, "com.google"))
                .setRequestedScopes(listOf(Scope("https://www.googleapis.com/auth/drive.file"))).build()
            val authorization = suspendCancellableCoroutine { continuation ->
                Identity.getAuthorizationClient(applicationContext).authorize(request)
                    .addOnSuccessListener { if (continuation.isActive) continuation.resume(it) }
                    .addOnFailureListener { if (continuation.isActive) continuation.resumeWithException(it) }
            }
            if (authorization.hasResolution() || authorization.accessToken == null) {
                if (BuildConfig.BUILD_TYPE == "debug") Timber.tag("BikePartBackup").w("at=BackupWorker.doWork step=drive outcome=failed reason=authorization")
                shop.driveBackup.recordFailure(applicationContext.getString(R.string.drive_access_needs_repair_use_connect))
                return@withContext Result.failure()
            }
            // Never open consent UI from background work or persist access tokens.
            val transport = driveTransport.forAutomaticBackup(requireNotNull(authorization.accessToken)) {
                if (!status.allowMobileData) {
                    val current = network.getNetworkCapabilities(network.activeNetwork)
                    if (network.isActiveNetworkMetered || current?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) != true)
                        throw java.io.IOException(applicationContext.getString(R.string.wi_fi_is_unavailable_automatic_backup))
                }
            }
            shop.driveBackup.publish(transport, target) { revision, time ->
                setProgressAsync(workDataOf("revision" to revision, "capturedAt" to time))
            }
            if (BuildConfig.BUILD_TYPE == "debug") Timber.tag("BikePartBackup").d("at=BackupWorker.doWork step=drive outcome=published")
            if (shop.driveBackup.status().coveredRevision != shop.snapshot().revision) Result.retry() else Result.success()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: ShopReplaced) { Result.retry() }
        catch (error: Exception) {
            if (BuildConfig.BUILD_TYPE == "debug") Timber.tag("BikePartBackup").d("at=BackupWorker.doWork step=drive outcome=retry reason=unknown")
            try {
                opened?.takeIf(shopRepository::isCurrent)?.driveBackup?.recordFailure(
                    applicationContext.getString(R.string.backup_failed_check_network_phone_and))
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Preserve the business database even if operational storage is full. */ }
            Result.retry()
        }
    }
}
